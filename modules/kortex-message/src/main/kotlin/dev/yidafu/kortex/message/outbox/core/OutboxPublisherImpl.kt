package dev.yidafu.kortex.message.outbox.core

import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.message.outbox.domain.repository.OutboxEventRepository
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/*
 * OutboxPublisher 实现（消息通知域核心设计 §2.5.8 outbox 底座接线——原仓 OutboxPublisherImpl.kt:54-93
 * 形态减订阅扇出与 KEventBus，§7-9）：一条 INSERT（kx_outbox_event PENDING_MATCH）+
 * afterCommit wakeUp（入箱即唤醒，信号丢失无损失）。入箱路径内禁止规则匹配与任何网络调用
 * （消息永不阻塞流程，§1.2-1 铁律——匹配由唤醒/周期 tick 在事务外驱动）。
 *
 * MANDATORY（F-M10-05-01）：无活动事务调用 = 调用面配错（配置错非数据错），error 不降级——
 * 消灭「事件静默丢失」形态。经 Exposed TransactionManager 侦测（Spring 桥接事务与裸 Exposed 事务
 * 均可命中——K2 双形态调用面兼容）。
 *
 * 入箱幂等（uk_outbox_event_id）：确定性 event_id 的重发布撞唯一键忽略——忽略时 afterCommit 唤醒
 * 一并跳过（首发次已完成，整体 no-op 零副作用）。
 */

@Component
class OutboxPublisherImpl(
    private val repository: OutboxEventRepository,
    private val wakerProvider: ObjectProvider<OutboxScanWaker>,
    private val clock: MessageClock,
) : OutboxPublisher {
    private val log = LoggerFactory.getLogger(OutboxPublisherImpl::class.java)

    override fun publish(event: KEvent) {
        // MANDATORY 语义：无活动 Exposed 事务 = 调用面配错，显式失败不降级
        checkNotNull(TransactionManager.currentOrNull()) {
            "OutboxPublisher.publish 须在事务内调用（MANDATORY F-M10-05-01）：eventType=${event.eventType} eventId=${event.eventId}"
        }
        val inserted = repository.insertIgnore(event, clock.now())
        if (inserted == null) {
            // uk_outbox_event_id 冲突 = 同 event_id 重发布：首发次唤醒已完成，本句整体 no-op
            log.debug("重复事件入箱忽略（uk_outbox_event_id 冲突）eventId={} eventType={}", event.eventId, event.eventType)
            return
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // 提交边界后唤醒（回滚不唤醒）；钩子全程不抛——唤醒面故障不得拖垮已提交业务（周期 tick 兜底）。
            // 裸 Exposed 事务（无 Spring 同步）静默跳过——调用面为 Spring 事务域服务（§2.5.8 发布域侧形态）
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCommit() {
                        runCatching { wakerProvider.getIfAvailable()?.wakeUp() }
                            .onFailure { log.warn("afterCommit 唤醒失败（周期 tick 兜底，信号丢失无损失）", it) }
                    }
                },
            )
        }
    }
}
