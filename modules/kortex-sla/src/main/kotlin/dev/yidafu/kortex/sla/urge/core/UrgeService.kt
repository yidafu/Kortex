package dev.yidafu.kortex.sla.urge.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.intake.api.IdempotencyBegin
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.intake.api.IdempotencyScope
import dev.yidafu.kortex.sla.api.SlaDocumentReadPort
import dev.yidafu.kortex.sla.clock.domain.repository.WoDeadlineRepository
import dev.yidafu.kortex.sla.clock.domain.table.DeadlineStatus
import dev.yidafu.kortex.sla.core.SlaEvent
import dev.yidafu.kortex.sla.core.SlaEventPublisher
import dev.yidafu.kortex.sla.core.SlaEvents
import dev.yidafu.kortex.sla.infra.SlaProperties
import dev.yidafu.kortex.sla.policy.core.SlaErrorCodes
import dev.yidafu.kortex.sla.urge.domain.repository.UrgeRecordRepository
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 催办结果域载体（§2.5.6 UrgePass sealed interface——wire UrgeResult 同构） */
sealed interface UrgePass {
    /** 放行 > 0（部分命中 = throttled 计数回显） */
    data class Passed(
        val passed: Int,
        val throttled: Int,
    ) : UrgePass

    /** 全接收人频控命中——40975 显式拒绝不静默 */
    data object ThrottledAll : UrgePass
}

/** 幂等回放载体（UrgeResult 同构——快照反序列化面） */
@Serializable
data class UrgeResultSnapshot(
    val passed: Int,
    val throttled: Int,
)

/*
 * 人工催办服务（§2.5.2 人工通道 / §2.5.7-⑧）：身份守卫（发起人——管理员臂随平台 ADMIN 角色闸批，
 * C8 挂账同源）→ 接收人解析（UrgeRecipientResolver 并集）→ 逐接收人频控（条件 UPDATE 先行）→
 * 全命中 40975 显式拒绝；passed > 0 时 task.urged 事件 + M09 留痕同事务（afterCommit 出站）。
 * 幂等键复用平台幂等底座（§2.5.7-7——IdempotencyPort 缺位期跳过，域内不建幂等表）。
 * 催办不改变单据状态机（原仓同口径）。
 */
@Suppress("LongParameterList") // 服务装配面九参 = ObjectProvider 缺位降级谱 + 配置/钟/出站/审计（DeadlineScanScheduler 同款先例）
@Service
class UrgeService(
    private val deadlineRepository: WoDeadlineRepository,
    private val urgeRecordRepository: UrgeRecordRepository,
    private val recipientResolver: UrgeRecipientResolver,
    private val documentReadProvider: ObjectProvider<SlaDocumentReadPort>,
    private val idempotencyProvider: ObjectProvider<IdempotencyPort>,
    private val publisher: SlaEventPublisher,
    private val auditProvider: ObjectProvider<AuditRecorder>,
    private val properties: SlaProperties,
    private val clock: Clock,
) {
    /**
     * 人工催办（单据面）：[idempotencyKey] = Idempotency-Key 头（可省）；[comment] = 催办备注（可省）。
     * 40490 = 无投影行（单据缺席防枚举同码）；40950 = 终态无在途 / 守卫拒绝 / 无接收人 / 并发双插；
     * 40975 = 全部接收人频控命中。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun urge(
        businessKey: String,
        idempotencyKey: String?,
        comment: String?,
    ): UrgePass {
        val idem = idempotencyOf(idempotencyKey, businessKey, comment)
        if (idem is IdempotencyBegin.Replay) {
            return runCatching { KJson.default.decodeFromString(UrgeResultSnapshot.serializer(), idem.responseSnapshot) }
                .map { UrgePass.Passed(it.passed, it.throttled) as UrgePass }
                .getOrElse { throw KortexException(ErrorCodes.INTERNAL_ERROR, "催办幂等快照损坏：${idem.responseSnapshot}") }
        }
        val recordId = (idem as? IdempotencyBegin.FirstTime)?.recordId
        try {
            when (val pass = doUrge(businessKey, comment)) {
                is UrgePass.ThrottledAll -> {
                    // 全接收人频控命中——显式拒绝不静默（40975）；幂等 abandon 放行重试
                    throw KortexException(
                        SlaErrorCodes.URGE_THROTTLED,
                        "URGE_THROTTLED:催办频控窗口内，请稍后再试",
                    )
                }

                is UrgePass.Passed -> {
                    recordId?.let { recordIdNonNull ->
                        idempotencyProvider.ifAvailable?.complete(
                            recordIdNonNull,
                            KJson.default.encodeToString(UrgeResultSnapshot.serializer(), UrgeResultSnapshot(pass.passed, pass.throttled)),
                            200,
                        )
                    }
                    return pass
                }
            }
        } catch (ex: Exception) {
            recordId?.let { idempotencyProvider.ifAvailable?.abandon(it) }
            throw ex
        }
    }

    private fun doUrge(
        businessKey: String,
        comment: String?,
    ): UrgePass {
        requireInFlightRow(businessKey)
        val actor = ActorContext.get()?.username ?: ActorContext.SYSTEM_ACTOR_KEY
        requireIdentity(businessKey, actor)
        val recipients = recipientResolver.resolve(businessKey)
        if (recipients.isEmpty()) {
            throw KortexException(SlaErrorCodes.URGE_OPERATION_NOT_ALLOWED, "STATE:无接收人可催办（解析并集空）")
        }
        var passed = 0
        var throttled = 0
        val now = nowOf()
        for (recipient in recipients) {
            if (urgeRecordRepository.advanceWindow(businessKey, recipient, properties.urgeMinIntervalMinutes.toLong(), now, actor)) {
                passed++
            } else {
                throttled++
            }
        }
        if (passed == 0 && throttled > 0) {
            // 全部接收人频控命中——显式拒绝不静默（Q-TC04-10 语义保留——UrgeService.kt:125-130 行为锚）
            return UrgePass.ThrottledAll
        }
        if (passed > 0) {
            publishUrged(businessKey, comment, passed, throttled, now)
            audit(businessKey, actor, passed, throttled)
        }
        return UrgePass.Passed(passed, throttled)
    }

    /** 投影行存在 + 在途守卫（终态 = 无在途对象可催办 40950；行缺席 = 40490 同码防枚举） */
    private fun requireInFlightRow(businessKey: String) {
        val row =
            deadlineRepository.findByBusinessKey(businessKey)
                ?: throw KortexException(ErrorCodes.WO_NOT_FOUND, "单据不存在：$businessKey（无时限投影行）")
        if (!row.inFlight || row.status == DeadlineStatus.INVALID) {
            throw KortexException(SlaErrorCodes.URGE_OPERATION_NOT_ALLOWED, "STATE:无在途对象可催办（终态单据）")
        }
    }

    /**
     * 身份守卫（发起人 ∪ 管理员——管理员臂随平台 ADMIN 角色闸批挂账，本批 = 发起人臂）。
     * 单据维度读端口缺位 = 守卫不可用 fail-closed 40950（催办为单据面管理操作，读端口在生产装配恒在场）。
     */
    private fun requireIdentity(
        businessKey: String,
        actor: String,
    ) {
        val startedBy =
            documentReadProvider
                .ifAvailable
                ?.byBusinessKeys(listOf(businessKey))
                ?.get(businessKey)
                ?.startedBy
                ?: throw KortexException(SlaErrorCodes.URGE_OPERATION_NOT_ALLOWED, "IDENTITY:身份守卫不可用（单据维度读端口缺位）")
        if (actor != startedBy) {
            throw KortexException(SlaErrorCodes.URGE_OPERATION_NOT_ALLOWED, "IDENTITY:仅发起人可催办（startedBy=$startedBy）")
        }
    }

    /** task.urged 事件（passed > 0 事务内；payload 携 businessKey/title/urgeCount/计数） */
    private fun publishUrged(
        businessKey: String,
        comment: String?,
        passed: Int,
        throttled: Int,
        now: OffsetDateTime,
    ) {
        val dims = documentReadProvider.ifAvailable?.byBusinessKeys(listOf(businessKey)).orEmpty()
        val urgeCount = urgeRecordRepository.urgeCountOf(businessKey)
        publisher.publish(
            SlaEvent(
                eventType = SlaEvents.TASK_URGED,
                eventId = SlaEvents.breachEventId(businessKey, SlaEvents.TASK_URGED),
                businessKey = businessKey,
                occurredAt = now,
                payload =
                    buildJsonObject {
                        put("businessKey", businessKey)
                        dims[businessKey]?.title?.let { put("title", it) }
                        dims[businessKey]?.startedBy?.let { put("startedBy", it) }
                        dims[businessKey]?.handlerActor?.let { put("handler", it) }
                        put("urgeCount", urgeCount)
                        put("passed", passed)
                        put("throttled", throttled)
                        comment?.takeIf { it.isNotBlank() }?.let { put("comment", it.take(256)) }
                        put("occurredAt", now.toString())
                    },
            ),
        )
    }

    /** M09 TASK_OP 留痕（缺席降级 no-op——审计面 ObjectProvider 缺位期） */
    private fun audit(
        businessKey: String,
        actor: String,
        passed: Int,
        throttled: Int,
    ) {
        auditProvider.ifAvailable?.record(
            AuditEntry(
                action = "URGE",
                businessKey = businessKey,
                actor = actor,
                detail =
                    buildJsonObject {
                        put("passed", passed)
                        put("throttled", throttled)
                    },
            ),
        )
    }

    /** 幂等判定（Idempotency-Key 在场 ∧ 底座在场才判定——缺位期跳过不拦） */
    private fun idempotencyOf(
        idempotencyKey: String?,
        businessKey: String,
        comment: String?,
    ): IdempotencyBegin? {
        val key = idempotencyKey?.takeIf { it.isNotBlank() } ?: return null
        val port = idempotencyProvider.ifAvailable ?: return null
        val hash = IdempotencyPort.requestHash("POST", "/documents/$businessKey/urge", comment.orEmpty())
        return when (
            val outcome =
                port.begin(
                    key,
                    ActorContext.get()?.username ?: ActorContext.SYSTEM_ACTOR_KEY,
                    IdempotencyScope.GENERIC,
                    hash,
                )
        ) {
            IdempotencyBegin.Conflict -> {
                throw KortexException(ErrorCodes.IDEMPOTENCY_DIGEST_MISMATCH, "幂等键冲突（同键异摘要或处理中超时）")
            }

            else -> {
                outcome
            }
        }
    }

    private fun nowOf(): OffsetDateTime = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)
}
