package dev.yidafu.kortex.message.infra

import dev.yidafu.kortex.message.delivery.core.DeliveryModels
import dev.yidafu.kortex.message.delivery.core.DeliveryPipelineService
import dev.yidafu.kortex.message.delivery.domain.repository.OutboxMessageRepository
import dev.yidafu.kortex.message.outbox.core.OutboxMatcher
import dev.yidafu.kortex.message.outbox.core.OutboxModels
import dev.yidafu.kortex.message.outbox.core.OutboxScanWaker
import dev.yidafu.kortex.message.outbox.domain.repository.OutboxEventRepository
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import jakarta.annotation.PreDestroy
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/*
 * 发件箱扫描调度（消息通知域核心设计 §2.5-① / §2.5.8 单 tick 段序——原仓 MessageScanScheduler.kt:31-118
 * 减订阅引擎 tick 与认领清理两项）：@Scheduled fixedDelay 5s 串行驱动 + afterCommit wakeUp（入箱即
 * 唤醒——单线程执行器异步驱动，不占提交方线程；信号丢失无损失，周期 tick 为延迟地板）。
 *
 * 单 tick 段序 = ① FAILED 补偿重扫 → ② 匹配 → ③ 悬挂回收 → ④ 投递（段内等待全组完成，§2.5-①/
 * §2.5.8——段间 runCatching 单段异常不塌 tick，原仓同款；N1 两段 → N3 四段接续）。
 * 就绪门：ApplicationReadyEvent 前不开扫（@Scheduled 先于迁移 runner 触发时表尚不存在的防护）。
 * 指标：事件堆积/FAILED + 消息堆积/死信四 Gauge 带 30s TTL 采样器（防 Prometheus 高频抓取放大
 * 全表 count，原仓 :54-77 口径）。
 */

@Component
@Suppress("LongParameterList") // 依赖直注（调度汇聚点——四段序两执行器 + 双仓 + 事务/配置/指标面，§2.5.8 段序编排者）
class MessageScanScheduler(
    private val matcher: OutboxMatcher,
    private val pipeline: DeliveryPipelineService,
    private val repository: OutboxEventRepository,
    private val messageRepository: OutboxMessageRepository,
    private val transactions: MessageTransactions,
    properties: MessageProperties,
    meterProvider: ObjectProvider<MeterRegistry>,
) : OutboxScanWaker {
    private val log = LoggerFactory.getLogger(MessageScanScheduler::class.java)
    private val scanEnabled: Boolean = properties.scanEnabled

    /** 唤醒执行器（单线程守护——afterCommit 回调线程只投递不等待，匹配延迟与提交方解耦） */
    private val wakeExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "kortex-message-scan-wake").apply { isDaemon = true }
        }

    /** 就绪门：@Scheduled 先于迁移 ApplicationRunner 触发，未就绪期表尚不存在——置位后才开扫 */
    @Volatile
    private var ready = false

    init {
        meterProvider.ifAvailable?.let { meter -> registerGauges(meter) }
    }

    @EventListener(ApplicationReadyEvent::class)
    fun markReady() {
        ready = true
    }

    /** afterCommit 入箱即唤醒（异步单线程——信号丢失无损失，周期 tick 为延迟地板） */
    override fun wakeUp() {
        if (!scanEnabled || !ready) return
        wakeExecutor.execute { runScanSegments() }
    }

    @Scheduled(fixedDelayString = "\${kortex.message.scan-interval-ms:5000}")
    fun scan() {
        if (!scanEnabled || !ready) return
        runScanSegments()
    }

    @PreDestroy
    fun shutdown() {
        wakeExecutor.shutdownNow()
    }

    // ------------------------------------------------------------------ internals

    /** 单 tick 段序（§2.5.8——原仓段序减订阅引擎 tick 与认领清理两项，段间 runCatching 不塌 tick） */
    private fun runScanSegments() {
        runCatching { matcher.rematchFailedBatch(OutboxModels.MATCH_BATCH) }
            .onFailure { log.warn("事件补偿重扫失败", it) }
        runCatching { matcher.matchDueBatch(OutboxModels.MATCH_BATCH) }
            .onFailure { log.warn("事件匹配扫描失败", it) }
        runCatching { pipeline.recoverHanging(DeliveryModels.RECOVER_BATCH) }
            .onFailure { log.warn("悬挂回收失败", it) }
        runCatching { pipeline.deliverDueBatch(DeliveryModels.DELIVER_BATCH) }
            .onFailure { log.warn("投递批次失败", it) }
    }

    private fun registerGauges(meter: MeterRegistry) {
        // Gauge 每次指标抓取即采样——TTL 采样器降频（30s 复用上次采样值，backlog 指标允许秒级滞后）；
        // 采样器按实例缓存采样值——每个 Gauge 独立实例（原仓同款注记）
        val backlogSampler = TtlSampler(SAMPLE_TTL_MS)
        val failedSampler = TtlSampler(SAMPLE_TTL_MS)
        val messageBacklogSampler = TtlSampler(SAMPLE_TTL_MS)
        val deadSampler = TtlSampler(SAMPLE_TTL_MS)
        Gauge
            .builder("kortex.message.outbox.event.backlog") {
                backlogSampler.sample { transactions.readOnly { repository.countBacklog() }.toDouble() }
            }.register(meter)
        // FAILED 事件滞留量（补偿上限耗尽后永久停留——「为什么没收到」排查信号与堆积告警面，§2.7）
        Gauge
            .builder("kortex.message.outbox.event.failed") {
                failedSampler.sample { transactions.readOnly { repository.countFailed() }.toDouble() }
            }.register(meter)
        // 待投递消息堆积量（PENDING + SENDING，§2.7 message.backlog——N3 接续）
        Gauge
            .builder("kortex.message.outbox.message.backlog") {
                messageBacklogSampler.sample { transactions.readOnly { messageRepository.countBacklog() }.toDouble() }
            }.register(meter)
        // DEAD 消息滞留量（死信告警面 F-M10-05-04，§2.7）
        Gauge
            .builder("kortex.message.dead.letter.count") {
                deadSampler.sample { transactions.readOnly { messageRepository.countDead() }.toDouble() }
            }.register(meter)
    }

    companion object {
        private const val SAMPLE_TTL_MS = 30_000L
    }
}

/** TTL 采样器：TTL 窗口内复用上次采样值，过期才重算（backlog Gauge 抓取降频收口，原仓同款） */
internal class TtlSampler(
    ttlMs: Long,
) {
    private val ttlNanos = TimeUnit.MILLISECONDS.toNanos(ttlMs)
    private val ref = AtomicReference<Pair<Long, Double>?>()

    fun sample(loader: () -> Double): Double {
        val now = System.nanoTime()
        ref.get()?.let { (sampledAt, value) ->
            if (now - sampledAt < ttlNanos) return value
        }
        val value = loader()
        ref.set(now to value)
        return value
    }
}
