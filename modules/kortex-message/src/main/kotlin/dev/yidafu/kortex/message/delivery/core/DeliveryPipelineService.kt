package dev.yidafu.kortex.message.delivery.core

import dev.yidafu.kortex.message.api.MessageChannelAdapter
import dev.yidafu.kortex.message.api.OutboundMessage
import dev.yidafu.kortex.message.api.Recipient
import dev.yidafu.kortex.message.api.SendResult
import dev.yidafu.kortex.message.delivery.domain.repository.DeadLetterRepository
import dev.yidafu.kortex.message.delivery.domain.repository.OutboxMessageRepository
import dev.yidafu.kortex.message.delivery.domain.repository.SendLogRepository
import dev.yidafu.kortex.message.delivery.domain.table.OutboxMessageRow
import dev.yidafu.kortex.message.infra.MessageProperties
import dev.yidafu.kortex.message.infra.MessageTransactions
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.outbox.core.OutboxModels
import jakarta.annotation.PreDestroy
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/*
 * 投递编排（消息通知域核心设计 §2.5.4 执行模型 / §2.5.8 管线伪代码——原仓 DeliveryPipelineService
 * .kt:53-577 行为基线）：认领 → 租约 → 发送 → 回写前置 CAS → 退避/死信。
 *
 * 事务边界（§2.5.8 纪律要点）：每步独立短事务（MessageTransactions.newTx），网络 IO 恒事务外；
 * 调度器直调无 @Transactional 入口（防自调用代理失效）。
 * - 认领：SKIP LOCKED 原子拾取（仓层两步式行级锁事务——claimPending）；
 * - 渠道扇出：组间 VT per-task 并行（JDK 25 裁定）、组内保序串行 + 逐条异常隔离（U6 #1——单条
 *   意外异常只作废该条不中断后继，否则滞留 SENDING 凭空多一轮重复外发窗口）；扫描线程阻塞待
 *   全组完成（同实例悬挂回收不与本批并发——原仓 future.get 同语义，§7-10 注记）；
 * - 认领租约心跳（U6 #8）：发送等待按 10s 切片轮询，切片间隙 sending_since CAS 续期——发送线程
 *   存活期间悬挂回收永不触发；续期失败 = 租约已被回收/改写 → 本次尝试整体作废（不回写不落日志）；
 * - 结果回写 = 状态前置原子 UPDATE（M3③）：WHERE status='SENDING' ∧ sending_since=租约当前值
 *   （心跳推进后非拾取原值）——影响行数 0 = 已回收/并发改写，丢弃结果不落日志（迟到结果被拒绝）；
 * - 限速让路（U6 #7）：RATE_LIMITED 不递增 retry_count、不进退避/死信链、零发送日志，仅 +15s 置回。
 *
 * 心跳切片秒数（kortex.message.heartbeat-slice-seconds，缺省 10 = §2.5.4 批常量）为测试注入缝
 * ——慢渠道/续期失败路径以短切片 IT 实证，生产恒缺省（§7-10 实现形态落码钉死项）。
 */
@Component
@Suppress("LongParameterList") // 依赖直注（投递编排汇聚点——仓×3/目录/注册表/事务/钟/配置全协作者，§2.5.7 方法面）
class DeliveryPipelineService(
    private val messageRepository: OutboxMessageRepository,
    private val sendLogRepository: SendLogRepository,
    private val deadLetterRepository: DeadLetterRepository,
    private val channelDirectory: dev.yidafu.kortex.message.channel.core.ChannelDirectory,
    private val registrar: dev.yidafu.kortex.message.infra.MessageRegistrar,
    private val transactions: MessageTransactions,
    private val clock: MessageClock,
    properties: MessageProperties,
) {
    private val heartbeatSliceSeconds: Long = properties.heartbeatSliceSeconds
    private val log = LoggerFactory.getLogger(DeliveryPipelineService::class.java)

    /** 渠道发送执行器（VT per-task——网络 IO 阻塞型，JEP 491 解除 pinning，§2.5-②） */
    private val sendExecutor: ExecutorService = Executors.newVirtualThreadPerTaskExecutor()

    /** 渠道令牌桶注册表（per-channel 单实例内存，§2.5-④） */
    private val buckets = TokenBucketRegistry()

    /** 单批投递（调度器/IT 直调；返回本批认领消息数——组间并行、组内串行，阻塞待全组完成） */
    fun deliverDueBatch(limit: Int = DeliveryModels.DELIVER_BATCH): Int {
        val claimed = transactions.newTx { messageRepository.claimPending(limit, clock.now()) }
        if (claimed.isEmpty()) return 0
        val futures: List<Future<*>> =
            claimed.groupBy { it.channelKey }.map { (channelKey, messages) ->
                sendExecutor.submit {
                    // 渠道守卫配置装载（VT 事务外组任务——TTL 缓存回装包只读短事务，Exposed 事务上下文承载）
                    val config = transactions.readOnly { channelDirectory.sendConfig(channelKey) }
                    for (msg in messages) {
                        runCatching { deliverOne(msg, config) }
                            .onFailure { log.warn("单条投递作废（异常隔离不中断后继，U6 #1）id={}", msg.id, it) }
                    }
                }
            }
        futures.forEach { it.get() }
        return claimed.size
    }

    /** 悬挂回收（§2.5.4——SENDING ∧ sending_since < now−5min 置回 PENDING；接收端 unique_id 去重） */
    fun recoverHanging(limit: Int = DeliveryModels.RECOVER_BATCH): Int =
        transactions.newTx {
            messageRepository.recoverHanging(
                limit,
                clock.now().minusSeconds(DeliveryModels.HANGING_WINDOW_SECONDS),
                clock.now(),
            )
        }

    // ------------------------------------------------------------------ internals

    /**
     * 单条投递分支序（§2.5.4 deliverOne；internal = CAS 拒绝臂白盒测试面——fake 仓直测口径）。
     * 守卫失败（停用/适配器缺位）按本次失败计进退避/死信链并发送日志（生效尝试）。
     */
    internal fun deliverOne(
        msg: OutboxMessageRow,
        config: ChannelSendConfig,
    ) {
        val claimLease = SendLease(requireNotNull(msg.sendingSince) { "认领行 sending_since 缺失 id=${msg.id}" })
        if (!config.enabled) {
            recordAttemptAndWriteBack(msg, claimLease, SendResult.failure(DeliveryModels.ERR_CHANNEL_DISABLED, "渠道停用"))
            return
        }
        val adapter = registrar.adapterFor(msg.channelKey)
        if (adapter == null) {
            recordAttemptAndWriteBack(msg, claimLease, SendResult.failure(DeliveryModels.ERR_CHANNEL_NOT_REGISTERED, "适配器未注册"))
            return
        }
        if (config.rateLimitPerMin > 0 && !buckets.forChannel(msg.channelKey, config.rateLimitPerMin).tryAcquire()) {
            // 限速让路：不烧预算零日志零死信（U6 #7）
            transactions.newTx {
                messageRepository.deferByRateLimit(
                    msg.id,
                    claimLease.value,
                    clock.now().plusSeconds(DeliveryModels.RATE_LIMIT_DEFER_SECONDS),
                    clock.now(),
                )
            }
            return
        }
        val attempt = sendWithLease(msg, adapter, config, claimLease) ?: return
        recordAttemptAndWriteBack(msg, attempt.lease, attempt.result)
    }

    /**
     * 发送等待（租约心跳切片轮询——发送线程存活期间悬挂回收永不触发；续期失败整体作废返回 null；
     * 超时取消 future + SEND_TIMEOUT 按本次失败计，插件迟到结果被状态前置回写拒绝）。
     */
    private fun sendWithLease(
        msg: OutboxMessageRow,
        adapter: MessageChannelAdapter,
        config: ChannelSendConfig,
        lease: SendLease,
    ): SendAttempt? {
        val timeoutSec = config.sendTimeoutSec.coerceAtLeast(1).toLong()
        val sliceSec = heartbeatSliceSeconds.coerceAtLeast(1).coerceAtMost(timeoutSec)
        val future =
            sendExecutor.submit(
                Callable {
                    runCatching { adapter.send(outboundOf(msg), recipientOf(msg)) }
                        .getOrElse { SendResult.failure(DeliveryModels.ERR_ADAPTER_ERROR, it.message) }
                },
            )
        var current = lease
        var waited = 0L
        while (true) {
            try {
                val result = future.get(minOf(sliceSec, timeoutSec - waited), TimeUnit.SECONDS)
                return SendAttempt(current, result)
            } catch (_: TimeoutException) {
                // 切片间隙（预期等待路径，非异常态）——续租后继续等待
            }
            waited += minOf(sliceSec, timeoutSec - waited)
            if (waited >= timeoutSec) {
                future.cancel(true)
                return SendAttempt(current, SendResult.failure(DeliveryModels.ERR_SEND_TIMEOUT, "发送超时（${timeoutSec}s）"))
            }
            val renewedAt = clock.now()
            val renewed = transactions.newTx { messageRepository.renewLease(msg.id, current.value, renewedAt) > 0 }
            if (!renewed) {
                // 续期失败 = 租约已被回收/改写 → 本次尝试整体作废（不回写不落日志，U6 #8）
                log.warn("认领租约续期失败，尝试作废 id={} uniqueId={}", msg.id, msg.uniqueId)
                return null
            }
            current = current.advance(renewedAt)
        }
    }

    /**
     * 结果回写 = 状态前置原子 UPDATE（M3③）+ 退避/死信链 + 生效尝试日志（§2.5.8
     * recordAttemptAndWriteBack；internal = CAS 拒绝臂白盒测试面）。返回回写影响行数。
     */
    internal fun recordAttemptAndWriteBack(
        msg: OutboxMessageRow,
        lease: SendLease,
        result: SendResult,
    ): Int {
        val leaseValue = lease.value
        val now = clock.now()
        val error = result.errorCode?.let { DeliveryModels.errorText(it, result.detail) }
        val applied =
            if (result.success) {
                transactions.newTx { messageRepository.markSent(msg.id, leaseValue, now) }
            } else if (msg.retryCount + 1 < msg.maxRetry) {
                val backoffAt = now.plusSeconds(OutboxModels.backoffSeconds(msg.retryCount))
                transactions.newTx {
                    messageRepository.rescheduleWithBackoff(msg.id, leaseValue, backoffAt, error, msg.retryCount + 1, now)
                }
            } else {
                transactions.newTx {
                    val dead = messageRepository.markDead(msg.id, leaseValue, error, msg.retryCount + 1, now)
                    if (dead > 0) {
                        // 死信行 UPSERT 与 DEAD 推进同事务（U6 #1 critical——再死亡更新既有行防撞唯一键死循环）；
                        // retry_count = 死亡时终值（本次失败计入——审计口径「死亡时重试计数」）
                        deadLetterRepository.upsert(msg, error ?: "DEAD", now, msg.retryCount + 1)
                    }
                    dead
                }
            }
        if (applied > 0) {
            // 仅生效尝试落日志（作废尝试 = 回写被拒/续期失败零日志，§2.5.5）
            transactions.newTx { sendLogRepository.append(msg, result, now) }
        }
        return applied
    }

    /** 出站消息组装（合并行正文 = 主事件文 + 合并清单拼接，清单解析失败降级原文，§2.5.4） */
    private fun outboundOf(msg: OutboxMessageRow): OutboundMessage =
        OutboundMessage(
            uniqueId = msg.uniqueId,
            messageId = msg.id,
            eventId = msg.eventId,
            businessKey = msg.businessKey,
            traceId = msg.traceId,
            ruleKey = msg.ruleKey,
            channelKey = msg.channelKey,
            title = msg.title,
            body =
                if (msg.mergeGroupKey != null) {
                    DeliveryModels.assembleMergedBody(msg.body, msg.mergedEvents)
                } else {
                    msg.body
                },
        )

    private fun recipientOf(msg: OutboxMessageRow): Recipient = Recipient(recipientKey = msg.recipientId, recipientName = msg.recipientName)

    @PreDestroy
    fun shutdown() {
        sendExecutor.shutdownNow()
    }

    /** 单次尝试产物（回写输入——租约当前值 + 发送结果） */
    private data class SendAttempt(
        val lease: SendLease,
        val result: SendResult,
    )
}
