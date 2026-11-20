package dev.yidafu.kortex.message.delivery.core

import dev.yidafu.kortex.message.delivery.domain.repository.MessageInsertCommand
import dev.yidafu.kortex.message.delivery.domain.repository.OutboxMessageRepository
import dev.yidafu.kortex.message.delivery.domain.table.MergedEventSummary
import dev.yidafu.kortex.message.delivery.domain.table.MessageStatus
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.outbox.domain.table.OutboxEventRow
import dev.yidafu.kortex.message.rule.core.RoutedMessage
import java.time.Instant
import java.time.OffsetDateTime
import org.springframework.stereotype.Component

/*
 * 合并窗口落库（消息通知域核心设计 §2.5.10④ MergeWindowService 行——原仓 mergeOrAppend
 * :766-853 行为基线）：全库态无内存，崩溃重启自然恢复（验收 6）。
 * - 首事件 insertIgnore 建行（unique_id = merge_group_key、next_attempt_at = 窗口结束、
 *   merged_events[0] = 主事件摘要）；
 * - 后续事件行级 FOR UPDATE 锁内读改写追加（status=PENDING 前置 = M3④）；
 * - 追加前置失配（窗口已关闭：已投递/发送中）→ 降级独立消息按事件幂等键立即投递；
 * - 同事件重放（FAILED 补偿重扫再匹配）幂等跳过——merged_events 已含该 eventId 不重复追加。
 *
 * 事务口径：appendOrInsert 在调用方匹配事务内执行（行级锁读改写——OutboxMatcher.matchOne
 * 单事件短事务承载，本服务零自开事务，§2.5.7 方法面表）。append internal = 白盒测试面
 * （行缺失降级防御臂直测——OutboxMatcher.markFailed 同口径）。
 */
@Component
class MergeWindowService(
    private val messageRepository: OutboxMessageRepository,
    private val clock: MessageClock,
) {
    /**
     * 建行 / 追加 / 降级三态（§2.5.7 MergeWindowService 方法面）。maxRetry = 渠道 retry_max
     * 降级建独立行时固化（§2.3.1 max_retry 行——创建时取渠道 retry_max）。
     */
    fun appendOrInsert(
        draft: RoutedMessage,
        event: OutboxEventRow,
        maxRetry: Int,
    ): MergeOutcome {
        val now = clock.now()
        val windowSec =
            draft.mergeWindowSec
                ?: return MergeOutcome.DOWNGRADED
        val slot = DeliveryModels.windowSlotOf(draft.occurredAt.toInstant().getEpochSecond(), windowSec)
        val mergeGroupKey = DeliveryModels.mergeGroupKeyOf(draft.ruleKey, draft.recipientId, slot, draft.recipientType)
        val created =
            messageRepository.insertMergeRow(
                draft.toCommand(mergeGroupKey, listOf(draft.toSummary()), maxRetry),
                tenantId = event.tenantId,
                nextAttemptAt = windowEndOf(draft.occurredAt, windowSec, slot),
                now = now,
            )
        return if (created) MergeOutcome.CREATED else append(mergeGroupKey, draft, now)
    }

    // ------------------------------------------------------------------ internals

    /**
     * 行级锁读改写追加（FOR UPDATE 串行化并发追加者防清单丢改；status=PENDING 前置 M3④）。
     * 行缺失 = 并发清理极端态——降级独立消息（防御臂直测面）。
     */
    internal fun append(
        mergeGroupKey: String,
        draft: RoutedMessage,
        now: OffsetDateTime,
    ): MergeOutcome {
        val row = messageRepository.lockByUniqueId(mergeGroupKey) ?: return MergeOutcome.DOWNGRADED
        if (row.status != MessageStatus.PENDING.wire) return MergeOutcome.DOWNGRADED
        val existing = row.mergedEvents.orEmpty()
        if (existing.any { it.eventId == draft.eventId }) return MergeOutcome.APPENDED
        messageRepository.appendMergedEvents(mergeGroupKey, existing + draft.toSummary(), now)
        return MergeOutcome.APPENDED
    }

    private fun RoutedMessage.toSummary(): MergedEventSummary =
        MergedEventSummary(
            eventId = eventId,
            occurredAt = kotlinx.datetime.Instant.fromEpochMilliseconds(occurredAt.toInstant().toEpochMilli()),
            summary = title,
        )

    /** 渲染意图 → 落库命令投影（合并行 mergeGroupKey = 窗口幂等锚，独立行走独立命令投影） */
    private fun RoutedMessage.toCommand(
        mergeGroupKey: String?,
        mergedEvents: List<MergedEventSummary>?,
        maxRetry: Int,
    ): MessageInsertCommand =
        MessageInsertCommand(
            eventId = eventId,
            uniqueId = DeliveryModels.uniqueIdOf(eventId, ruleKey, recipientId, recipientType),
            businessKey = businessKey,
            traceId = traceId,
            ruleKey = ruleKey,
            ruleVersion = ruleVersion,
            templateKey = templateKey,
            templateVersion = templateVersion,
            channelKey = channelKey,
            recipientId = recipientId,
            recipientName = recipientName,
            recipientType = recipientType,
            title = title,
            body = body,
            mergeGroupKey = mergeGroupKey,
            mergedEvents = mergedEvents,
            maxRetry = maxRetry,
        )

    /** 窗口结束时刻 = slot·w（§2.5.10④——消息行 next_attempt_at，窗口结束前不投递） */
    private fun windowEndOf(
        occurredAt: OffsetDateTime,
        windowSec: Int,
        slot: Long,
    ): OffsetDateTime = OffsetDateTime.ofInstant(Instant.ofEpochSecond(slot * windowSec.toLong()), occurredAt.offset)
}
