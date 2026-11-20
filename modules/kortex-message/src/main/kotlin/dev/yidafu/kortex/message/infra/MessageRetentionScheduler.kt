package dev.yidafu.kortex.message.infra

import dev.yidafu.kortex.message.delivery.domain.repository.DeadLetterRepository
import dev.yidafu.kortex.message.delivery.domain.repository.OutboxMessageRepository
import dev.yidafu.kortex.message.delivery.domain.repository.SendLogRepository
import dev.yidafu.kortex.message.notification.domain.repository.NotificationRepository
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.outbox.domain.repository.OutboxEventRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/*
 * 留存清理调度（消息通知域核心设计 §6-2 MessageRetentionScheduler 行 / §2.5.10⑪——域内自持
 * 归档替代：在线月数可配（缺省 12 对齐原仓）、月批 DELETE 分批（batch-size 缺省 1000）、审计三段
 * 同批时间窗（断链防护语义保留——三段同刻同窗清理，防「删中间段留两段」断链）+ kx_notification
 * + 死信已处理行同批（kx_notification 清理窗单独核 = §7-6 既有项）。
 *
 * 清理策略（§6-2 边界钉死）：cut = now − online-months；
 * - send_log / outbox_event / kx_notification：create_time < cut 全量；
 * - kx_outbox_message：create_time < cut ∧ 终态（SENT/DEAD）——在途 PENDING/SENDING 不清
 *   （在制工作不因时间窗丢失；终态-only 与死信 UNHANDLED 不清同构）；
 * - kx_msg_dead_letter：create_time < cut ∧ handle_status ≠ UNHANDLED（处置责任不因时间窗消失）。
 * 依赖序（send_log → dead_letter → notification → outbox_message → outbox_event）：仅逻辑链
 * 递向（无外键约束——断链防护 = 同批同窗，非 FK 序）；批循环 = 每表按 batch 分批删到零行为止。
 * 冷存储归档后置（治理批，§6-2——在线清理先行）。
 */
@Component
@Suppress("LongParameterList") // 依赖直注（清理编排汇聚点——五段清理仓 + 事务/钟/配置，§6-2 依赖序编排者）
class MessageRetentionScheduler(
    private val outboxEventRepository: OutboxEventRepository,
    private val messageRepository: OutboxMessageRepository,
    private val sendLogRepository: SendLogRepository,
    private val deadLetterRepository: DeadLetterRepository,
    private val notificationRepository: NotificationRepository,
    private val transactions: MessageTransactions,
    private val clock: MessageClock,
    private val properties: MessageProperties,
) {
    private val log = LoggerFactory.getLogger(MessageRetentionScheduler::class.java)

    /** 就绪门：迁移前表尚不存在——置位后才开扫（MessageScanScheduler 同款） */
    @Volatile
    private var ready = false

    @EventListener(ApplicationReadyEvent::class)
    fun markReady() {
        ready = true
    }

    /** 月批（每月 1 日 03:00 UTC——留存清理为离线低频批，与扫描节拍互不相干） */
    @Scheduled(cron = "\${kortex.message.retention-cron:0 0 3 1 * *}", zone = "UTC")
    fun purge() {
        if (!ready) return
        runCatching { purgeOnce() }
            .onFailure { log.warn("留存清理批次失败（下一月批重试）", it) }
    }

    /**
     * 单轮清理（purge 直调体——IT 以本方法断言批次边界防调度竞态，§2.8 扫描开关同款口径）。
     * 返回各段清除行数（断链防护 = 五段同轮同 cut）。
     */
    fun purgeOnce(now: java.time.OffsetDateTime = clock.now()): RetentionSummary {
        val cut = now.minusMonths(properties.retentionOnlineMonths.toLong())
        val batch = properties.retentionBatchSize
        val sendLog = purgeLoop { sendLogRepository.purgeCreatedBefore(cut, batch) }
        val deadLetter = purgeLoop { deadLetterRepository.purgeHandledBefore(cut, batch) }
        val notification = purgeLoop { notificationRepository.purgeCreatedBefore(cut, batch) }
        val message = purgeLoop { messageRepository.purgeTerminalBefore(cut, batch) }
        val event = purgeLoop { outboxEventRepository.purgeCreatedBefore(cut, batch) }
        val summary =
            RetentionSummary(
                cut = cut,
                sendLog = sendLog,
                deadLetter = deadLetter,
                notification = notification,
                message = message,
                event = event,
            )
        if (summary.total > 0) log.info("留存清理完成 cut={} total={}", cut, summary.total)
        return summary
    }

    /** 单段批循环（PG 无 DELETE LIMIT——IN 子查询批删至零行；单段单事务） */
    private fun purgeLoop(purge: () -> Int): Long {
        var total = 0L
        while (true) {
            val purged = transactions.newTx { purge() }
            if (purged == 0) return total
            total += purged
        }
    }
}

/** 单轮清理各段清除行数（§6-2 审计三段 + 通知 + 死信已处理五段汇总；断链防护 = 同轮同 cut） */
data class RetentionSummary(
    val cut: java.time.OffsetDateTime,
    val sendLog: Long,
    val deadLetter: Long,
    val notification: Long,
    val message: Long,
    val event: Long,
) {
    val total: Long
        get() = sendLog + deadLetter + notification + message + event
}
