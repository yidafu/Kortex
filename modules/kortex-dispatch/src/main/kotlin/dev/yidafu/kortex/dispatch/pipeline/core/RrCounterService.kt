package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.infra.DispatchTransactions
import dev.yidafu.kortex.dispatch.pipeline.domain.repository.DispatchRrCounterRepository
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.springframework.stereotype.Component

/*
 * RR 计数器服务（§2.4.8③——裁决 M3）：取最小与自增同独立短事务；FOR UPDATE 锁定读 +
 * 缺行全量补齐重读（并发首取经 uk 唯一等待 + 行锁串行化——无锁读并发下会重复选中）；
 * 行齐后热路径零 insert 往返（H 批 N+1 收口保持）。短事务失败 → 调用面降级（公平性辅助
 * 语义——命令事务回滚致多进一格无害）。
 */

@Component
class RrCounterService(
    private val repository: DispatchRrCounterRepository,
    private val transactions: DispatchTransactions,
) {
    /** 取最小候选并自增（返回被选中 username；候选空 = null） */
    fun pickAndIncrement(
        scope: String,
        candidateKeys: List<String>,
    ): String? {
        if (candidateKeys.isEmpty()) return null
        return transactions.shortTx {
            val keys = candidateKeys.distinct()
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            var counters = repository.findCountersForUpdate(keys.map { composite(scope, it) })
            if (counters.size < keys.size) {
                // 缺行补齐后锁定重读——并发首取经 uk 唯一等待 + FOR UPDATE 行锁串行化（M3 纪律：
                // 取最小与自增同短事务；无锁读在并发下会重复选中或唯一冲突）
                keys.forEach { repository.ensureRow(composite(scope, it), ACTOR_SYSTEM, now) }
                counters = repository.findCountersForUpdate(keys.map { composite(scope, it) })
            }
            // 并发首取窗口：re-read 快照可能仍早于并发 ensureRow 提交（READ COMMITTED 下未提交
            // 插入不可见）——缺行视 0（仓层契约注释同语义）：被选中的缺行 increment 落空自愈，
            // 下一轮补齐后归位。fail-fast 在此窗口会打死并发取人线程（8 线程首轮实测 2 死）。
            var picked = keys.first()
            var minCount = counters[composite(scope, picked)] ?: 0L
            for (username in keys.drop(1)) {
                val count = counters[composite(scope, username)] ?: 0L
                if (count < minCount) {
                    picked = username
                    minCount = count
                }
            }
            repository.increment(composite(scope, picked), ACTOR_SYSTEM, now)
            picked
        }
    }

    companion object {
        const val ACTOR_SYSTEM = "SYSTEM"

        /** 复合作用域键 UQ = `<scope>:<username>` take(192)（§2.3.4） */
        fun composite(
            scope: String,
            username: String,
        ): String = "$scope:$username".take(192)
    }
}
