package dev.yidafu.kortex.sla.core

import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/*
 * 事件出站缺省实现（§2.5.4 core/SlaEventPublisherAdapter——afterCommit 尽力而为档，
 * WorkforceEventNotifier / DispatchEventPublisher 同批语义；outbox 升档随消息域 N1）。
 * 事务内 = registerSynchronization afterCommit 单臂（调用方事务提交才发——扫描逐行短事务内发射即此形态）；
 * 事务外（无同步上下文）= 直发不静默（尽力而为档无静默支路）。
 */
@Component
class SlaEventPublisherAdapter(
    private val springPublisher: ApplicationEventPublisher,
) : SlaEventPublisher {
    override fun publish(event: SlaEvent) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCommit() {
                        springPublisher.publishEvent(event)
                    }
                },
            )
        } else {
            springPublisher.publishEvent(event)
        }
    }
}
