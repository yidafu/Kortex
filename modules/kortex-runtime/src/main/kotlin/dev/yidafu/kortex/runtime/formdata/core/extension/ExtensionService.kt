package dev.yidafu.kortex.runtime.formdata.core.extension

import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.ExtensionApproverApi
import dev.yidafu.kortex.runtime.api.SlaDocumentClockPort
import dev.yidafu.kortex.runtime.formdata.core.RuntimeErrorCodes
import dev.yidafu.kortex.runtime.formdata.core.event.RuntimeEvents
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState
import dev.yidafu.kortex.runtime.formdata.domain.repository.ExtensionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.requireCas
import dev.yidafu.kortex.runtime.formdata.domain.table.ExtensionRow
import java.time.OffsetDateTime
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 普适延期状态机数据面（R4 工单基本能力，落 kortex-runtime；SLA 域转消费方）：
 * 每 businessKey 至多一条 PENDING（部分唯一索引唯一权威 + 前置友好防线 40991）；
 * 时间校验 42265（新截止 > 原截止；已超期须晚于当前——去扫描化直接比较）；
 * 审批人解析申请时固化（resolved_approvers）；批准 = deadline_at 第二写入口（同事务 CAS +
 * 状态机迁移 + diff 审计 + 事件 + onDeadlineExtended 重臂）。
 */

@Service
class ExtensionService(
    private val orderRepo: WorkOrderRepository,
    private val extensionRepo: ExtensionRepository,
    private val approverApi: ExtensionApproverApi,
    private val slaClock: SlaDocumentClockPort,
    private val outbox: OutboxPublisher,
    private val audit: AuditRecorder,
) {
    /** 申请（普适性：凡有截止时间的在途工单均可申请——不按类型门控） */
    @Transactional(rollbackFor = [Exception::class])
    fun apply(
        businessKey: String,
        requestedDeadlineAt: OffsetDateTime,
        reason: String,
        dispatchRuleKey: String?,
        actor: ActorInfo,
    ): ExtensionRow {
        val order = orderRepo.requireByBusinessKey(businessKey)
        if (WoState.valueOf(order.status) == WoState.CLOSED || WoState.valueOf(order.status) == WoState.CANCELLED) {
            throw KortexException(ErrorCodes.STATE_CONFLICT, "终态单据不可延期（${order.status}）")
        }
        if (extensionRepo.findPendingByBusinessKey(businessKey) != null) {
            throw KortexException(RuntimeErrorCodes.WO_EXTENSION_STATE_CONFLICT, "在途延期申请已存在（每单至多一条 PENDING）")
        }
        // 时间校验（42265——原仓 R3 语义：无截止基准拒；新截止须晚于原截止；已超期须晚于当前）
        val orig =
            order.deadlineAt
                ?: throw KortexException(RuntimeErrorCodes.WO_EXTENSION_TIME_INVALID, "无截止基准（无延期基准——无截止时间单据的延期随落码前提案裁定，默认承原仓拒）")
        val now = OffsetDateTime.now()
        if (!requestedDeadlineAt.isAfter(orig)) {
            throw KortexException(RuntimeErrorCodes.WO_EXTENSION_TIME_INVALID, "新截止须晚于原截止（$orig）")
        }
        if (orig.isBefore(now) && !requestedDeadlineAt.isAfter(now)) {
            throw KortexException(RuntimeErrorCodes.WO_EXTENSION_TIME_INVALID, "原截止已超期：新截止须晚于当前时刻")
        }
        val approvers = approverApi.resolveApprovers(businessKey, dispatchRuleKey)
        val now2 = OffsetDateTime.now()
        val id =
            extensionRepo.insert(
                businessKey = businessKey,
                applicant = actor.username,
                origDeadlineAt = orig,
                requestedDeadlineAt = requestedDeadlineAt,
                reason = reason,
                dispatchRuleKey = dispatchRuleKey,
                approverSource = if (dispatchRuleKey == null) "DEFAULT_SUPERIOR" else "RULE",
                resolvedApprovers =
                    buildJsonObject {
                        put(
                            "approvers",
                            JsonArray(approvers.map { JsonPrimitive(it) }),
                        )
                    },
                actor = actor.username,
                now = now2,
            )
        outbox.publish(
            KEvent(
                eventId = "ext-$businessKey-$id",
                eventType = RuntimeEvents.EXTENSION_REQUEST,
                occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
                actor = ActorSnapshot(username = actor.username),
                scope = KEventScope(businessKey = businessKey),
                payload =
                    buildJsonObject {
                        put("extensionId", id)
                        put("requestedDeadlineAt", requestedDeadlineAt.toString())
                    },
            ),
        )
        audit
            .record(
                AuditEntry(
                    action = "WO_EXTENSION_REQUEST",
                    businessKey = businessKey,
                    actor = actor.username,
                    detail =
                        buildJsonObject {
                            put("extensionId", id)
                        },
                ),
            )
        return checkNotNull(extensionRepo.findById(businessKey, id)) { "延期条目写后读回失败：$id" }
    }

    /** 审批操作（APPROVE/REJECT/WITHDRAW——批准即 deadline_at 第二写入口 + SLA 重臂） */
    @Transactional(rollbackFor = [Exception::class])
    @Suppress("ThrowsCount") // 状态机守卫族逐条前置拒绝（40490/40991/42201/42265 各自语义面——聚合将抹平错误码）
    fun operate(
        businessKey: String,
        extensionId: Long,
        operation: String,
        comment: String?,
        actor: ActorInfo,
    ): ExtensionRow {
        val extension =
            extensionRepo.findById(businessKey, extensionId) ?: throw KortexException(ErrorCodes.NOT_FOUND, "延期条目不存在：$extensionId")
        val order = orderRepo.requireByBusinessKey(businessKey)
        // 审批人资格按申请时固化集复核（resolved_approvers——规则后续变更不影响在途申请）
        val approvers = parseApprovers(extension.resolvedApprovers)
        when (operation) {
            "APPROVE", "REJECT" -> {
                // 自批禁止：申请人即使出现在规则解析结果里也不得批准自己的延期（职责分离硬约束）
                if (actor.username == extension.applicant) {
                    throw KortexException(RuntimeErrorCodes.WO_EXTENSION_STATE_CONFLICT, "申请人不可自批延期")
                }
                if (actor.username !in approvers) {
                    throw KortexException(RuntimeErrorCodes.WO_EXTENSION_STATE_CONFLICT, "非固化审批人（${approvers.joinToString(",")}）不可操作")
                }
            }

            "WITHDRAW" -> {
                if (actor.username != extension.applicant) {
                    throw KortexException(RuntimeErrorCodes.WO_EXTENSION_STATE_CONFLICT, "非申请人不可撤回")
                }
            }

            else -> {
                throw KortexException(ErrorCodes.VALIDATION_FAILED, "未知操作：$operation（APPROVE|REJECT|WITHDRAW）")
            }
        }
        val toStatus =
            if (operation == "APPROVE") {
                "APPROVED"
            } else if (operation == "REJECT") {
                "REJECTED"
            } else {
                "WITHDRAWN"
            }
        val resolved =
            extensionRepo.casResolve(extensionId, toStatus, actor.username, comment, actor.username, OffsetDateTime.now())
                ?: throw KortexException(RuntimeErrorCodes.WO_EXTENSION_STATE_CONFLICT, "延期条目已非 PENDING（状态冲突）")
        if (operation == "APPROVE") {
            requireCas(
                orderRepo.casUpdateDeadline(
                    businessKey,
                    order.versionNo,
                    extension.requestedDeadlineAt,
                    actor.username,
                    OffsetDateTime.now(),
                ),
                "延期批准",
            )
            slaClock.onDeadlineExtended(businessKey, extension.requestedDeadlineAt.toString())
        }
        outbox.publish(
            KEvent(
                eventId = "ext-$businessKey-$extensionId-$toStatus",
                eventType = RuntimeEvents.EXTENSION_RESULT,
                occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
                actor = ActorSnapshot(username = actor.username),
                scope = KEventScope(businessKey = businessKey),
                payload =
                    buildJsonObject {
                        put("extensionId", extensionId)
                        put("status", toStatus)
                    },
            ),
        )
        audit
            .record(
                AuditEntry(
                    action = "WO_EXTENSION_$toStatus",
                    businessKey = businessKey,
                    actor = actor.username,
                    detail =
                        buildJsonObject {
                            put("extensionId", extensionId)
                        },
                ),
            )
        return resolved
    }

    @Transactional(readOnly = true)
    fun list(businessKey: String): List<ExtensionRow> {
        orderRepo.requireByBusinessKey(businessKey) // 40490 单据存在性
        return extensionRepo.listByBusinessKey(businessKey)
    }
}

/** 固化审批人集解析（resolved_approvers.approvers 字符串数组；形态异变 = 空集阻断——无静默放行） */
internal fun parseApprovers(resolvedApprovers: JsonElement?): List<String> =
    (
        (resolvedApprovers as? JsonObject)
            ?.get("approvers") as? JsonArray
    )?.mapNotNull { el -> (el as? JsonPrimitive)?.content }
        .orEmpty()
