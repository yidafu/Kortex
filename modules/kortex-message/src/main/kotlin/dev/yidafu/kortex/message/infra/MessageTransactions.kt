package dev.yidafu.kortex.message.infra

import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

/*
 * 域事务模板（承分派域 DispatchTransactions 形态——事务语义单点收口，传播/超时不散落各服务）：
 * newTx = REQUIRES_NEW 独立短事务（匹配单事件短事务 / markFailed 独立新事务 / FAILED 补偿置回；
 * afterCommit 唤醒路径必须 REQUIRES_NEW——afterCommit 回调期原事务资源仍绑定线程，REQUIRED 会
 * 「参与」已提交事务导致静默丢失，Spring TransactionSynchronization#afterCommit 契约明示）；
 * readOnly = 无锁预筛/计数读面（无外层自开，有则加入外层）。
 */

@Component
class MessageTransactions(
    transactionManager: PlatformTransactionManager,
) {
    private val newTxTemplate: TransactionTemplate =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

    private val readOnlyTemplate: TransactionTemplate =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRED
            isReadOnly = true
        }

    /** REQUIRES_NEW 独立短事务（挂起外层——afterCommit 唤醒路径的必需传播行为） */
    @Suppress("UNCHECKED_CAST") // 泛型擦除直传（可空 T 的 null 是合法块产物——claim 空手跳过语义）
    fun <T> newTx(block: () -> T): T = newTxTemplate.execute { block() } as T

    /** 只读短事务（预筛/计数——无外层事务时自开，有则加入外层） */
    @Suppress("UNCHECKED_CAST") // 同 newTx：可空块产物（未命中 = null）非异常
    fun <T> readOnly(block: () -> T): T = readOnlyTemplate.execute { block() } as T
}
