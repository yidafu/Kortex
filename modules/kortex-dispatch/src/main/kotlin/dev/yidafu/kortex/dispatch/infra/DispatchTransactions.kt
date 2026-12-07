package dev.yidafu.kortex.dispatch.infra

import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/*
 * 双事务模板（§2.4.5 方法面表）：shortTx = REQUIRES_NEW 独立短事务 3s（决策日志 ⑥b /
 * RR 计数器——命令线程预算边界内）；readOnly = 回源只读短事务（worker 段规则/geo 回源
 * ——裸读 Exposed 抛 No transaction 整单降级，原仓评审修复批 B 教训）。
 * 模板化收口 = 事务语义单点（传播/超时/只读不散落各服务）。
 */

@Component
class DispatchTransactions(
    transactionManager: PlatformTransactionManager,
) {
    private val shortTxTemplate: TransactionTemplate =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionTemplate.PROPAGATION_REQUIRES_NEW
            timeout = SHORT_TX_TIMEOUT_SECONDS
        }

    private val readOnlyTemplate: TransactionTemplate =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionTemplate.PROPAGATION_REQUIRED // 无外层自开（注册表装配期 refresh 面）
            isReadOnly = true
        }

    private val requiredTemplate: TransactionTemplate =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionTemplate.PROPAGATION_REQUIRED
        }

    /** REQUIRES_NEW 独立短事务（3s；内层挂起外层——决策日志不回滚调用方事务 H-4） */
    @Suppress("UNCHECKED_CAST") // 泛型擦除直传（可空 T 的 null 是合法块产物——match 静默跳过语义）
    fun <T> shortTx(block: () -> T): T = shortTxTemplate.execute { block() } as T

    /**
     * 同事务写（REQUIRED——加入外层，无第二连接）：候选直取路径（candidateOnly——任务族内核
     * 命令事务内）决策行专用。NESTED savepoint 在 Exposed SpringTransactionManager 下两层
     * 否决（SpringTxNestedPropagationIT 实证：manager 缺省关闭；放开后连接态损坏）——同事务
     * 语义 = 外层回滚决策行同亡（无孤儿行）。完整出箱化（kx_outbox_event 异步落决策行）留 S2。
     */
    @Suppress("UNCHECKED_CAST") // 同 shortTx：可空块产物（未命中 = null）非异常
    fun <T> requiredTx(block: () -> T): T = requiredTemplate.execute { block() } as T

    /** 只读短事务（回源读——无外层事务时自开，有则加入外层） */
    @Suppress("UNCHECKED_CAST") // 同 shortTx：可空块产物（未命中 = null）非异常
    fun <T> readOnly(block: () -> T): T = readOnlyTemplate.execute { block() } as T

    companion object {
        const val SHORT_TX_TIMEOUT_SECONDS = 3
    }
}
