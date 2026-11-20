package dev.yidafu.kortex.message.delivery.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.message.core.MessageErrorCodes.MSG_AUDIT_MESSAGE_NOT_FOUND
import dev.yidafu.kortex.message.delivery.domain.repository.AuditQuery
import dev.yidafu.kortex.message.delivery.domain.repository.OutboxMessageRepository
import dev.yidafu.kortex.message.delivery.domain.repository.SendLogRepository
import dev.yidafu.kortex.message.delivery.domain.table.OutboxMessageRow
import dev.yidafu.kortex.message.delivery.domain.table.SendLogRow
import dev.yidafu.kortex.message.notification.domain.repository.NotificationRepository
import dev.yidafu.kortex.message.notification.domain.table.NotificationRow
import dev.yidafu.kortex.message.outbox.domain.repository.OutboxEventRepository
import dev.yidafu.kortex.message.outbox.domain.table.OutboxEventRow
import java.time.OffsetDateTime
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 审计三段查询（消息通知域核心设计 §2.5.7 MessageAuditService 行 / §2.5.10⑨ participantScope
 * 三态——原仓同名服务行为基线）：outbox_event（触发与匹配）→ outbox_message（渲染与投递状态机）
 * → send_log（每次尝试），business_key/event_id/unique_id/trace_id 四键串联（§1.2-10）；
 * 详情带站内信已读回执反查（idempotent_id = unique_id 双形态覆盖——独立行与合并行）与事件段
 * 归因（事件行清理后归因 null，§5.1 N4 ①）。数据视角两档归栏随 D24——一期收件面自证 +
 * businessKey 缺省聚合视角占位（归栏后管理员全量/普通用户面收窄）。
 */

/** 审计参与关系三态（§2.5.10⑨） */
enum class ParticipantScope {
    /** 发起 / 经手（全量可见——发起集判定随 D24 归栏接线） */
    FULL,

    /** 仅收件面（按 businessKey 收件反查命中） */
    RECEIVED_ONLY,

    /** 无关系拒（越权访问他人单据审计链） */
    DENIED,
}

/** 审计消息行投影（消息段 + 冗余事件维度——事件行清理后归因列 null 同口径，§2.5.5） */
data class AuditMessageView(
    val message: OutboxMessageRow,
    val eventType: String?,
    val eventOccurredAt: OffsetDateTime?,
    val actorUsername: String?,
)

/** 审计详情聚合（§2.6.1 #17 MessageAuditDetail——message/body/event/attempts 升序/readStatus?/readAt?） */
data class AuditDetailView(
    val message: OutboxMessageRow,
    val event: OutboxEventRow?,
    val attempts: List<SendLogRow>,
    val receipt: NotificationRow?,
)

@Service
class MessageAuditService(
    private val messageRepository: OutboxMessageRepository,
    private val eventRepository: OutboxEventRepository,
    private val sendLogRepository: SendLogRepository,
    private val notificationRepository: NotificationRepository,
) {
    /** 全链路审计查询（businessKey 限定时参与关系自证；聚合视角一期恒全量占位——归栏随 D24） */
    @Transactional(rollbackFor = [Exception::class])
    fun page(query: AuditQuery): Pair<List<AuditMessageView>, Long> {
        query.businessKey?.let { assertParticipation(it) }
        val (rows, total) = messageRepository.pageByAuditQuery(query)
        val events = rows.associate { it.eventId to eventRepository.findByEventId(it.eventId) }
        return rows.map { row ->
            val event = events[row.eventId]
            AuditMessageView(
                message = row,
                eventType = event?.eventType,
                eventOccurredAt = event?.occurredAt,
                actorUsername = event?.actorSnapshot,
            )
        } to total
    }

    /** 审计详情（40408 不存在；六步排查口径逐段数据 = 消息段 + 事件段 + 尝试链升序 + 站内信回执） */
    @Transactional(rollbackFor = [Exception::class])
    fun detail(id: Long): AuditDetailView {
        val message = messageRepository.findById(id) ?: throw KortexException(MSG_AUDIT_MESSAGE_NOT_FOUND, "审计消息不存在：$id")
        return AuditDetailView(
            message = message,
            event = eventRepository.findByEventId(message.eventId),
            attempts = sendLogRepository.listByMessageId(message.id),
            receipt = notificationRepository.findByIdempotentId(message.uniqueId),
        )
    }

    // ------------------------------------------------------------------ internals

    /**
     * 参与关系自证（§2.5.10⑨——businessKey 限定查询按操作人收件反查；RECEIVED_ONLY 可见该单
     * 消息〔查询本身即收件域〕；DENIED 拒绝；发起集判定随 D24 归栏接线——一期发起臂恒 false）。
     */
    private fun assertParticipation(businessKey: String) {
        val scope =
            participantScope(
                businessKey = businessKey,
                initiator = false,
                received = notificationRepository.existsByRecipientAndBusinessKey(actor(), businessKey),
            )
        if (scope == ParticipantScope.DENIED) {
            throw KortexException(ErrorCodes.FORBIDDEN, "无该单据消息审计的参与关系（DENIED）：$businessKey")
        }
    }

    /** 三态判定纯函数（businessKey 缺省 = 聚合视角 FULL 占位——D24 归栏前不涉单据归属；发起 > 收件 > 拒绝） */
    internal fun participantScope(
        businessKey: String?,
        initiator: Boolean,
        received: Boolean,
    ): ParticipantScope =
        when {
            businessKey == null -> ParticipantScope.FULL
            initiator -> ParticipantScope.FULL
            received -> ParticipantScope.RECEIVED_ONLY
            else -> ParticipantScope.DENIED
        }

    private fun actor(): String = ActorContext.get()?.username ?: ActorContext.SYSTEM_ACTOR_KEY
}
