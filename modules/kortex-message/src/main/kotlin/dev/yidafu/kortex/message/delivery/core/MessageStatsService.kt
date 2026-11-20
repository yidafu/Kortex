package dev.yidafu.kortex.message.delivery.core

import dev.yidafu.kortex.message.delivery.domain.repository.DeadLetterRepository
import dev.yidafu.kortex.message.delivery.domain.repository.OutboxMessageRepository
import dev.yidafu.kortex.message.delivery.domain.repository.SendLogRepository
import dev.yidafu.kortex.message.delivery.domain.table.MessageStatus
import dev.yidafu.kortex.message.outbox.core.MessageClock
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 管理端统计摘要（消息通知域核心设计 §2.5.7 MessageStatsService 行 / §2.6.1 #10——KPI 条 +
 * 发件箱状态分布条 11 字段口径）。只读低频管理面（KPI 条消费），逐项小查询组合——索引覆盖
 * 单表计数，无聚合表依赖（统计报表域双层形态口径不适用本域——量级 = 在线消息行数）。
 */
@Service
class MessageStatsService(
    private val messageRepository: OutboxMessageRepository,
    private val sendLogRepository: SendLogRepository,
    private val deadLetterRepository: DeadLetterRepository,
    private val clock: MessageClock,
) {
    /** 统计摘要（11 字段——§2.6.1 #10 MessageStatsSummary 1:1） */
    @Transactional(rollbackFor = [Exception::class])
    fun summary(): MessageStatsSummary {
        val now = clock.now()
        val since24h = now.minusHours(24)
        val todayStart = now.toLocalDate().atStartOfDay(now.offset).toOffsetDateTime()
        val (sent24hAttempts, failed24hAttempts) = sendLogRepository.countAttemptsSince(since24h)
        val sentLast24h = messageRepository.countSentSince(since24h)
        return MessageStatsSummary(
            total = messageRepository.countAll(),
            pending = messageRepository.countByStatus(MessageStatus.PENDING),
            sending = messageRepository.countByStatus(MessageStatus.SENDING),
            retrying = messageRepository.countRetrying(),
            sentLast24h = sentLast24h,
            dead = messageRepository.countByStatus(MessageStatus.DEAD),
            deadUnhandled = deadLetterRepository.countUnhandled(),
            sentToday = messageRepository.countSentSince(todayStart),
            successRate24h =
                if (sent24hAttempts + failed24hAttempts == 0L) {
                    null
                } else {
                    sent24hAttempts.toDouble() / (sent24hAttempts + failed24hAttempts)
                },
            mergedLast24h = messageRepository.countMergedCreatedSince(since24h),
            sentTodayByChannel = sendLogRepository.countSentSinceByChannel(todayStart),
        )
    }
}

/** 统计摘要视图（§2.6.1 #10——11 字段；successRate24h 无尝试期 null 态如实承载） */
data class MessageStatsSummary(
    /** 全部消息行数（状态分布条分母） */
    val total: Long,
    val pending: Long,
    val sending: Long,
    /** PENDING ∧ retry_count > 0（退避重试中） */
    val retrying: Long,
    val sentLast24h: Long,
    val dead: Long,
    /** 死信 UNHANDLED 待处置数（死信表口径） */
    val deadUnhandled: Long,
    /** 今日（UTC 日界）SENT 数 */
    val sentToday: Long,
    /** 24h 尝试成功率（尝试链口径 SUCCESS / 全尝试；无尝试 = null） */
    val successRate24h: Double?,
    /** 24h 新建合并行数（MERGE 抑制观测量） */
    val mergedLast24h: Long,
    /** 今日按渠道发送分布（KPI 条渠道维度） */
    val sentTodayByChannel: Map<String, Long>,
)
