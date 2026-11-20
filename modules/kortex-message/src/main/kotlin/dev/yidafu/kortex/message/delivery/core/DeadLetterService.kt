package dev.yidafu.kortex.message.delivery.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.message.core.MessageErrorCodes.MSG_DEAD_LETTER_ALREADY_HANDLED
import dev.yidafu.kortex.message.core.MessageErrorCodes.MSG_DEAD_LETTER_NOT_FOUND
import dev.yidafu.kortex.message.delivery.domain.repository.DeadLetterRepository
import dev.yidafu.kortex.message.delivery.domain.repository.OutboxMessageRepository
import dev.yidafu.kortex.message.delivery.domain.table.DeadLetterRow
import dev.yidafu.kortex.message.delivery.domain.table.HandleStatus
import dev.yidafu.kortex.message.delivery.domain.table.MessageStatus
import dev.yidafu.kortex.message.outbox.core.MessageClock
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 死信管理面（消息通知域核心设计 §2.5.7 DeadLetterService 行——原仓 DeadLetterAdminService.kt
 * 行为基线；@Transactional 挂 core 服务〔core 唯一事务层，规则 5〕）。
 * 人工重发 = DEAD→PENDING 复位族（§2.5.5 已裁定行）：manual_resent=true + retry_count 清零 +
 * next_attempt_at=now（非 null，重发后立即可被认领投递）+ unique_id 不变；死信行 → RESENT；
 * 前置 = status='DEAD' ∧ 死信 handle_status='UNHANDLED'（40973 拒重复操作）。
 * 丢弃 = UNHANDLED → DISCARDED（消息行不动——投递状态机终态保持 DEAD）。
 * CONFIG_DDL 审计留痕（§2.6.1 #20）。
 */
@Service
class DeadLetterService(
    private val deadLetterRepository: DeadLetterRepository,
    private val messageRepository: OutboxMessageRepository,
    private val auditRecorder: AuditRecorder,
    private val clock: MessageClock,
) {
    /** 死信分页（handleStatus 可空 = 不过滤；dead_at 倒序） */
    @Transactional(rollbackFor = [Exception::class])
    fun page(
        handleStatus: HandleStatus?,
        page: Int,
        size: Int,
    ): Pair<List<DeadLetterRow>, Long> = deadLetterRepository.page(handleStatus, page.coerceAtLeast(1), size.coerceIn(1, MAX_PAGE_SIZE))

    /**
     * 人工重发（§2.5.5 DEAD→PENDING 复位族——消息复位与死信留痕同事务；处理留痕 = 操作人 +
     * 处理时刻；审计 CONFIG_DDL 留痕）。返回复位后消息行 id（重发后消息立即可被认领投递）。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun resend(id: Long): Long {
        val letter = requireLetter(id)
        // 漂移守卫（死信行引用的消息行缺失——留存清理先行/数据漂移；按 40407 拒绝处置）。
        // 显式 if 内联 throw（?: Nothing 函数形态的 elvis 空臂探针不可达——drift 调用永不返回，
        // JaCoCo 空臂探针落点在调用之后——内联后探针先于 throw 可达，kover 100 口径）
        val message = messageRepository.findById(letter.messageId)
        if (message == null) {
            throw KortexException(MSG_DEAD_LETTER_NOT_FOUND, "死信引用的消息行缺失（漂移）：${letter.messageId}")
        }
        if (letter.handleStatus != HandleStatus.UNHANDLED.wire || message.status != MessageStatus.DEAD.wire) {
            throw KortexException(MSG_DEAD_LETTER_ALREADY_HANDLED, "死信已处理，不可重复操作：$id")
        }
        val now = clock.now()
        messageRepository.resetDeadToPending(letter.messageId, now)
        val updated = deadLetterRepository.markResent(id, operator(), now)
        if (updated == 0) {
            // 并发已处理（CAS 0 行）——整体回滚（消息复位一并撤销，40973 收口）
            throw KortexException(MSG_DEAD_LETTER_ALREADY_HANDLED, "死信已处理，不可重复操作：$id")
        }
        audit("MSG_DEAD_LETTER_RESEND", letter.uniqueId) {
            put("deadLetterId", id)
            put("messageId", letter.messageId)
            put("channelKey", letter.channelKey)
        }
        return letter.messageId
    }

    /** 丢弃（UNHANDLED → DISCARDED；消息行不动——终态 DEAD 保留审计链） */
    @Transactional(rollbackFor = [Exception::class])
    fun discard(id: Long) {
        val letter = requireLetter(id)
        if (letter.handleStatus != HandleStatus.UNHANDLED.wire) {
            throw KortexException(MSG_DEAD_LETTER_ALREADY_HANDLED, "死信已处理，不可重复操作：$id")
        }
        val updated = deadLetterRepository.markDiscarded(id, operator(), clock.now())
        if (updated == 0) {
            throw KortexException(MSG_DEAD_LETTER_ALREADY_HANDLED, "死信已处理，不可重复操作：$id")
        }
        audit("MSG_DEAD_LETTER_DISCARD", letter.uniqueId) {
            put("deadLetterId", id)
            put("messageId", letter.messageId)
        }
    }

    /** 导出行集（§2.6.1 #19——上限 10000 行如实截断；CSV 渲染在 web 薄层） */
    @Transactional(rollbackFor = [Exception::class])
    fun exportRows(handleStatus: HandleStatus?): List<DeadLetterRow> =
        deadLetterRepository.exportRows(handleStatus, DeliveryModels.EXPORT_LIMIT)

    // ------------------------------------------------------------------ internals

    /** 死信行读面（40407——不存在拒绝） */
    private fun requireLetter(id: Long): DeadLetterRow =
        deadLetterRepository.findById(id) ?: throw KortexException(MSG_DEAD_LETTER_NOT_FOUND, "死信记录不存在：$id")

    private inline fun audit(
        action: String,
        businessKey: String,
        detail: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ) {
        auditRecorder.record(
            AuditEntry(
                action = action,
                businessKey = businessKey,
                actor = operator(),
                detail = buildJsonObject(detail),
            ),
        )
    }

    private fun operator(): String = ActorContext.get()?.username ?: ActorContext.SYSTEM_ACTOR_KEY

    private companion object {
        /** 分页上限（common.yaml SizeParam 平台硬约束 ≤200，RuleService 同款） */
        const val MAX_PAGE_SIZE = 200
    }
}
