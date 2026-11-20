package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.intake.api.IdempotencyBegin
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.intake.api.IdempotencyScope
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.FormDataWriteTrigger
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.OrgMembershipPort
import dev.yidafu.kortex.runtime.api.SlaDocumentClockPort
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.WoTypeApi
import dev.yidafu.kortex.runtime.formdata.core.event.RuntimeEvents
import dev.yidafu.kortex.runtime.formdata.core.takeover.WriteInvocation
import dev.yidafu.kortex.runtime.formdata.core.takeover.WriteTakeoverDispatcher
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitValidationOutcome
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitValidator
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitViewRequest
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState
import dev.yidafu.kortex.runtime.formdata.domain.repository.FormDataVersionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import dev.yidafu.kortex.runtime.formdata.infra.gateway.GatewayBusinessDataWritePort
import java.security.MessageDigest
import java.time.OffsetDateTime
import kotlinx.datetime.Instant
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/*
 * 提交编排（§4.12.1——创建/更新两时点，单事务）：幂等 → 校验管线 → 发号（创建）→ R11 CREATE
 * 命令特化（主表骨架 + R5 盖戳 + dept 固化 + deadline/坐标提取 + SLA onCreated + wo.created）→
 * 接管/默认级联 → 版本快照写（更新）→ diff 审计 → 发件箱。生命周期时点不经提交管线（§4.11.4）。
 */

/** 建单/更新命令（web 层装配——FormDataSubmitRequest 的域形态） */
data class DocumentSubmitCommand(
    val formKey: String,
    val payload: SubmitPackage,
    val title: String?,
    val description: String?,
    val priority: String?,
    val sourceChannel: String?,
    val sourceSystem: String?,
    val deadlineAt: OffsetDateTime?,
    val longitude: Double?,
    val latitude: Double?,
    val coordSystem: String?,
    val actor: ActorInfo,
    val idemKey: String? = null,
    val businessKey: String? = null, // 更新时点必填
)

@kotlinx.serialization.Serializable
data class DocumentMutationResult(
    val businessKey: String,
    val docVersion: Int,
    val status: String,
    val decisionId: Long? = null,
    val assigneeKey: String? = null,
    val poolKey: String? = null,
) {
    companion object {
        fun json(result: DocumentMutationResult): kotlinx.serialization.json.JsonElement =
            KJson.default.encodeToJsonElement(serializer(), result)

        fun ofJson(snapshot: kotlinx.serialization.json.JsonElement): DocumentMutationResult =
            KJson.default.decodeFromJsonElement(serializer(), snapshot)
    }
}

@Service
@Suppress("LongParameterList") // 编排事务聚合面 = §4.12.1 依赖全集（快照/发号前置/仓二件/接管/校验/平台件四/组织/命令）
class DocumentSubmitService(
    private val snapshotApi: FormSnapshotApi,
    private val woTypeApi: WoTypeApi,
    private val orderRepo: WorkOrderRepository,
    private val dataVersionRepo: FormDataVersionRepository,
    private val portFactory: GatewayBusinessDataWritePort,
    private val takeover: WriteTakeoverDispatcher,
    private val validator: SubmitValidator,
    private val idempotency: IdempotencyPort,
    private val outbox: OutboxPublisher,
    private val audit: AuditRecorder,
    private val slaClock: SlaDocumentClockPort,
    private val orgPort: OrgMembershipPort,
    private val commandService: dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService,
    private val gateService: dev.yidafu.kortex.runtime.formdata.core.workorder.GateService,
) {
    /** 创建（原 START 时点——§4.12.1） */
    @Transactional(rollbackFor = [Exception::class])
    @Suppress("LongMethod", "SwallowedException") // 单事务编排 = §4.12.1 步序原文（拆段割裂事务叙事；分派异常吸收 = PRD 硬约束 3）
    fun create(cmd: DocumentSubmitCommand): DocumentMutationResult {
        val idemCreate = idemGuard(cmd.idemKey, cmd.actor.username, IdempotencyScope.DOCUMENT_CREATE, digestOf(cmd))
        idemCreate.replay?.let { return it }
        val snapshot = snapshotApi.publishedSnapshot(cmd.formKey)
        val prefix =
            woTypeApi.getPrefixByForm(cmd.formKey)
                ?: throw KortexException(ErrorCodes.VALIDATION_FAILED, "表单未绑定工单类型前缀，拒绝发起（${cmd.formKey}）")
        val outcome = validate(snapshot, cmd, FormDataWriteTrigger.CREATE)

        // R4/R5 定值链：deadline 显式入参 → 快照 semantic_role=deadline 字段值 → null；坐标同链
        val deadlineAt = cmd.deadlineAt ?: extractDeadline(snapshot, cmd.payload)
        val longitude = cmd.longitude
        val latitude = cmd.latitude
        checkCoord(longitude, latitude)
        if (deadlineAt != null && deadlineAt.isBefore(OffsetDateTime.now())) {
            throw KortexException(RuntimeErrorCodes.WO_DEADLINE_PAST, "截止时间早于当前时刻")
        }
        val now = OffsetDateTime.now()
        val businessKey = issueNo(prefix, now)
        val dept = orgPort.deptOf(cmd.actor.username)
        // R11-f 审批绑定判定（切片 D 真实化）：声明面单源 = publishConfig.approvalKey 非空
        // （流程域核心设计 §2.13——审批前置段引用面，值 = 流程定义键；缺省 null = 无审批直进待分派）
        val approvalBound = !snapshot.publishConfig.approvalKey.isNullOrBlank()
        val status = if (approvalBound) WoState.PENDING_APPROVAL.name else WoState.PENDING_DISPATCH.name
        orderRepo.insert(
            businessKey = businessKey,
            formKey = snapshot.formKey,
            formVersion = snapshot.version,
            woTypeCode = snapshot.woTypeCode ?: "000000",
            deptCode = dept?.code ?: "ROOT",
            deptName = dept?.name ?: "未解析部门",
            title = cmd.title,
            description = cmd.description,
            priority = cmd.priority ?: "NORMAL",
            startedBy = cmd.actor.username,
            startedByName = cmd.actor.displayName,
            sourceChannel = cmd.sourceChannel ?: "APP",
            sourceSystem = cmd.sourceSystem,
            deadlineAt = deadlineAt,
            longitude = longitude?.toBigDecimal(),
            latitude = latitude?.toBigDecimal(),
            status = status,
            actor = cmd.actor.username,
            now = now,
        )
        val order = orderRepo.requireByBusinessKey(businessKey)
        slaClock.onCreated(businessKey, deadlineAt?.toString(), now.toString(), snapshot.publishConfig.slaKey, status)
        // R11-e 首响钟武装（§4.11.5——创建（无审批）时点 arm；审批路径 arm 随 APPROVE 钩点；null =
        // SLA 域按绑定策略 TTO 自算，执行器不计算策略）
        if (!approvalBound) slaClock.arm(businessKey, null)
        // R11-f 审批前置段（切片 D）+ 闸位化归并（§4.11.13——PRE 闸位行建单即插行，结论路径全对齐）：
        // 审批绑定单据建审批流程实例（PRE 引擎键 = businessKey 直通——uk_flow_business_key 一单据一实例
        // 语义保持；引擎命令经 FlowApprovalAdapter 纯转发走 CommandDispatcher 单事务，I6 无旁路），
        // 自动派单随审批通过经 GateService 结论路由驱动（命令事务内同事务编排）
        if (approvalBound) {
            gateService.openPreGate(order, snapshot, cmd.actor, now)
        }

        // 表单数据行（Port 读写域不含 ORDER 根——§4.3-22）
        val port = portFactory.forSnapshot(snapshot, businessKey, now)
        takeover.dispatch(
            WriteInvocation(
                trigger = FormDataWriteTrigger.CREATE,
                businessKey = businessKey,
                orderRow = order.toSnapshot(),
                actor = cmd.actor,
                documentSource =
                    dev.yidafu.kortex.runtime.api
                        .DocumentSource(snapshot.formKey, snapshot.woTypeCode, snapshot.bizPrefix),
                normalized = outcome.normalized,
                publishConfig = snapshot.publishConfig,
                portImpl = port,
            ),
        )
        val tree = port.readTree(businessKey)
        dataVersionRepo.insert(businessKey, order.docVersion, tree, cmd.actor.username, now)
        val eventId = sha256("$businessKey|CREATE|${cmd.actor.username}|${cmd.idemKey.orEmpty()}")
        outbox.publish(
            KEvent(
                eventId = eventId,
                eventType = RuntimeEvents.FORM_DATA_CREATED,
                occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
                actor = ActorSnapshot(username = cmd.actor.username),
                scope = KEventScope(businessKey = businessKey, formKey = snapshot.formKey),
                payload = buildJsonObject { put("status", status) },
            ),
        )
        outbox.publish(
            KEvent(
                // 域事件 id 独立确定性构造（64 上限内——A4 期 "$eventId-wo" 64+3=67 溢出实证坑，A4 期
                // outbox 尚为 stub 未及爆，D 批全链 E2E 首踩；输入异源即异 id，与数据事件同族不同锚）
                eventId = sha256("$businessKey|CREATE-WO|${cmd.actor.username}|${cmd.idemKey.orEmpty()}"),
                eventType = RuntimeEvents.ofAction("CREATE"),
                occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
                actor = ActorSnapshot(username = cmd.actor.username),
                scope = KEventScope(businessKey = businessKey, formKey = snapshot.formKey),
                payload = buildJsonObject { put("status", status) },
            ),
        )
        audit
            .record(
                AuditEntry(
                    action = "FORM_DATA_CREATE",
                    businessKey = businessKey,
                    actor = cmd.actor.username,
                    detail =
                        buildJsonObject {
                            put("docVersion", order.docVersion)
                        },
                ),
            )
        // 自动派单触发（无审批面；§4.12.1 dispatchHook——分派异常/空结果不阻塞，PRD 硬约束；
        // stub 空结果 = 保持待分派）
        val dispatchOutcome: dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandResult? =
            if (approvalBound) {
                null
            } else {
                try {
                    commandService.dispatchForWorkOrder(
                        dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommand(
                            businessKey = businessKey,
                            action = dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.DISPATCH,
                            actor = cmd.actor,
                        ),
                    )
                } catch (ex: Exception) {
                    // 分派异常吸收：落池留痕已在命令侧 degraded 事件；不阻塞建单（PRD 硬约束 3）
                    null
                }
            }
        val result =
            DocumentMutationResult(
                businessKey = businessKey,
                docVersion = order.docVersion,
                status = orderRepo.requireByBusinessKey(businessKey).status,
                decisionId = dispatchOutcome?.decisionId,
                assigneeKey = dispatchOutcome?.assigneeKey,
                poolKey = dispatchOutcome?.poolKey,
            )
        completeIdem(idemCreate.recordId, result)
        return result
    }

    /** 更新（原 COMPLETE 时点——§4.12.1） */
    @Transactional(rollbackFor = [Exception::class])
    fun update(cmd: DocumentSubmitCommand): DocumentMutationResult {
        val businessKey =
            cmd.businessKey
                ?: throw KortexException(ErrorCodes.VALIDATION_FAILED, "更新须携带 businessKey")
        val idemUpdate = idemGuard(cmd.idemKey, cmd.actor.username, IdempotencyScope.DOCUMENT_UPDATE, digestOf(cmd))
        idemUpdate.replay?.let { return it }
        val order = orderRepo.requireByBusinessKey(businessKey)
        if (order.status == WoState.CLOSED.name || order.status == WoState.CANCELLED.name) {
            throw KortexException(ErrorCodes.STATE_CONFLICT, "终态单据拒改（${order.status}）")
        }
        val snapshot = snapshotApi.snapshotOf(businessKey)
        val outcome = validate(snapshot, cmd, FormDataWriteTrigger.UPDATE)

        val now = OffsetDateTime.now()
        val port = portFactory.forSnapshot(snapshot, businessKey, now)
        takeover.dispatch(
            WriteInvocation(
                trigger = FormDataWriteTrigger.UPDATE,
                businessKey = businessKey,
                orderRow = order.toSnapshot(),
                actor = cmd.actor,
                documentSource =
                    dev.yidafu.kortex.runtime.api
                        .DocumentSource(snapshot.formKey, snapshot.woTypeCode, snapshot.bizPrefix),
                normalized = outcome.normalized,
                publishConfig = snapshot.publishConfig,
                portImpl = port,
            ),
        )
        // 版本快照写 + docVersion++（固定时点壳件——接管不可达，§4.6）
        val tree = port.readTree(businessKey)
        val updated =
            dev.yidafu.kortex.runtime.formdata.domain.repository.requireCas(
                orderRepo.bumpDocVersion(businessKey, order.versionNo, order.docVersion, cmd.actor.username, now),
                "更新单据",
            )
        dataVersionRepo.insert(businessKey, updated.docVersion, tree, cmd.actor.username, now)
        outbox.publish(
            KEvent(
                eventId = sha256("$businessKey|UPDATE|${updated.docVersion}"),
                eventType = RuntimeEvents.FORM_DATA_UPDATED,
                occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
                actor = ActorSnapshot(username = cmd.actor.username),
                scope = KEventScope(businessKey = businessKey, formKey = updated.formKey),
            ),
        )
        audit
            .record(
                AuditEntry(
                    action = "FORM_DATA_UPDATE",
                    businessKey = businessKey,
                    actor = cmd.actor.username,
                    detail =
                        buildJsonObject {
                            put("docVersion", updated.docVersion)
                        },
                ),
            )
        val result = DocumentMutationResult(businessKey = businessKey, docVersion = updated.docVersion, status = updated.status)
        completeIdem(idemUpdate.recordId, result)
        return result
    }

    // ------------------------------------------------------------ 内部

    private fun validate(
        snapshot: dev.yidafu.kortex.runtime.api.PublishedSnapshot,
        cmd: DocumentSubmitCommand,
        trigger: FormDataWriteTrigger,
    ): SubmitValidationOutcome =
        validator.validate(
            snapshot,
            cmd.payload,
            SubmitViewRequest(
                trigger = trigger,
                businessKey = cmd.businessKey,
                actor = cmd.actor.username,
            ),
        )

    /** deadline 提取（快照 semantic_role='deadline' 字段值——extractDeadlineAt 同构） */
    private fun extractDeadline(
        snapshot: dev.yidafu.kortex.runtime.api.PublishedSnapshot,
        payload: SubmitPackage,
    ): OffsetDateTime? {
        val field = snapshot.fields.firstOrNull { it.semanticRole == "deadline" } ?: return null
        val value = payload.fields.main[field.fieldKey] ?: return null
        val text = (value as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return null
        return parseInstantOrNull(text)
    }

    @Suppress("SwallowedException") // 宽松提取面：非 ISO 形态 = 无值（extractDeadlineAt 同构语义）
    private fun parseInstantOrNull(text: String): OffsetDateTime? =
        try {
            OffsetDateTime.parse(text)
        } catch (ex: Exception) {
            null
        }

    private fun checkCoord(
        longitude: Double?,
        latitude: Double?,
    ) {
        if (longitude != null && (longitude < -180.0 || longitude > 180.0)) {
            throw KortexException(RuntimeErrorCodes.WO_COORD_INVALID, "经度越界（±180）：$longitude")
        }
        if (latitude != null && (latitude < -90.0 || latitude > 90.0)) {
            throw KortexException(RuntimeErrorCodes.WO_COORD_INVALID, "纬度越界（±90）：$latitude")
        }
    }

    /** 发号（编排内置壳件 §4.6——前缀 + 日期 + 随机尾；uk 兜底唯一性） */
    private fun issueNo(
        prefix: String,
        now: OffsetDateTime,
    ): String {
        val date = now.toLocalDate().toString().replace("-", "")
        val tail =
            java.util.UUID
                .randomUUID()
                .toString()
                .replace("-", "")
                .take(10)
                .uppercase()
        return "$prefix$date$tail"
    }

    /** 幂等首行判定结果：replay 非 null = 直接返回首响应；recordId = 首行标识（complete/abandon 锚） */
    private data class IdemGuardOutcome(
        val replay: DocumentMutationResult?,
        val recordId: String?,
    )

    /** intake.api 三结果型（旧 InFlight 40902 独立码随 Conflict 合并退役——impl 5s 轮询后同 40903） */
    private fun idemGuard(
        idemKey: String?,
        actor: String,
        scope: IdempotencyScope,
        digest: String,
    ): IdemGuardOutcome {
        if (idemKey == null) return IdemGuardOutcome(null, null)
        return when (val outcome = idempotency.begin(idemKey, actor, scope, digest)) {
            is IdempotencyBegin.Replay ->
                IdemGuardOutcome(
                    runCatching { DocumentMutationResult.ofJson(KJson.default.parseToJsonElement(outcome.responseSnapshot)) }
                        .getOrElse { throw KortexException(ErrorCodes.INTERNAL_ERROR, "幂等回放快照损坏") },
                    null,
                )

            IdempotencyBegin.Conflict ->
                throw KortexException(ErrorCodes.IDEMPOTENCY_DIGEST_MISMATCH, "幂等键冲突（同键异摘要或处理中超时）")

            is IdempotencyBegin.FirstTime -> {
                registerRollbackAbandon(outcome.recordId)
                IdemGuardOutcome(null, outcome.recordId)
            }
        }
    }

    /** 业务回滚放行同键重试（消费侧形态 B——abandon 经 afterCompletion 绑定；自身失败仅吞，清理 Job 兜底） */
    private fun registerRollbackAbandon(recordId: String) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCompletion(status: Int) {
                        if (status == TransactionSynchronization.STATUS_ROLLED_BACK) {
                            runCatching { idempotency.abandon(recordId) }
                        }
                    }
                },
            )
        }
    }

    private fun completeIdem(
        recordId: String?,
        result: DocumentMutationResult,
    ) {
        if (recordId != null) idempotency.complete(recordId, DocumentMutationResult.json(result).toString(), 200)
    }

    private fun digestOf(cmd: DocumentSubmitCommand): String = sha256("${cmd.formKey}|${cmd.businessKey}|${cmd.payload.fields.main}")

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") {
            (it.toInt() and 0xFF).toString(16).padStart(2, '0')
        }

    private fun WorkOrderRow.toSnapshot() =
        dev.yidafu.kortex.runtime.api.OrderRowSnapshot(
            id = id,
            businessKey = businessKey,
            formKey = formKey,
            formVersion = formVersion,
            woTypeCode = woTypeCode,
            woTypeSubCode = woTypeSubCode,
            deptCode = deptCode,
            deptName = deptName,
            status = status,
            title = title,
            startedBy = startedBy,
            startedByName = startedByName,
            priority = priority,
            docVersion = docVersion,
            versionNo = versionNo,
            longitude = longitude?.toDouble(),
            latitude = latitude?.toDouble(),
            coordSystem = coordSystem,
        )
}
