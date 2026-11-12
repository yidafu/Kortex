package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.infra.DispatchTransactions
import dev.yidafu.kortex.dispatch.pipeline.domain.repository.DispatchRrCounterRepository
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.springframework.stereotype.Component

/*
 * RR 计数器服务（§2.4.8③——裁决 M3）：取最小与自增同独立短事务（uk_dispatch_rr_target
 * 行锁串行化）；批查 inList、缺行仅对被选中者幂等 ensureRow（常态零 insert 往返，H 批 N+1
 * 收口）。短事务失败 → 调用面降级（公平性辅助语义——命令事务回滚致多进一格无害）。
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
            val counters = repository.findCounters(keys.map { composite(scope, it) })
            val picked =
                keys.minByOrNull { username -> counters[composite(scope, username)] ?: 0L } // 缺行视 0
            if (picked != null) {
                val now = OffsetDateTime.now(ZoneOffset.UTC)
                repository.ensureRow(composite(scope, picked), ACTOR_SYSTEM, now)
                repository.increment(composite(scope, picked), ACTOR_SYSTEM, now)
            }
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
