package dev.yidafu.kortex.dispatch.pipeline.domain.repository

import dev.yidafu.kortex.dispatch.pipeline.domain.table.DispatchRrCounterTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * RR 计数器仓（§2.4.8③）：批查 inList（H 批 N+1 收口）+ 仅被选中者幂等 ensureRow +
 * 同事务原子自增（uk 行锁串行化）。事务由 RrCounterService 经 DispatchTransactions.shortTx 承载。
 */

@Repository
class DispatchRrCounterRepository {
    /** 批查计数 + 行锁（FOR UPDATE——M3：并发取人经行锁串行化，读即持锁；缺行视 0——调用面兜底语义） */
    fun findCountersForUpdate(targetKeys: List<String>): Map<String, Long> =
        if (targetKeys.isEmpty()) {
            emptyMap()
        } else {
            DispatchRrCounterTable
                .selectAll()
                .where { DispatchRrCounterTable.targetKey inList targetKeys.distinct() }
                .forUpdate()
                .associate { it[DispatchRrCounterTable.targetKey] to it[DispatchRrCounterTable.counter] }
        }

    /** 幂等建行（uk 冲突静默——常态零 insert 往返后仅被选中者到达） */
    fun ensureRow(
        targetKey: String,
        actor: String,
        now: OffsetDateTime,
    ) {
        DispatchRrCounterTable.insertIgnore {
            it[DispatchRrCounterTable.targetKey] = targetKey
            it[createBy] = actor
            it[createTime] = now
            it[updateBy] = actor
            it[updateTime] = now
        }
    }

    /** 原子自增（UPDATE ... SET counter = counter + 1——行锁串行化） */
    fun increment(
        targetKey: String,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        DispatchRrCounterTable.update({ DispatchRrCounterTable.targetKey eq targetKey }) {
            it[counter] = DispatchRrCounterTable.counter plus 1L
            it[updateBy] = actor
            it[updateTime] = now
        } > 0

    /** 测试面读全量 */
    internal fun readAll(): Map<String, Long> =
        DispatchRrCounterTable
            .selectAll()
            .associate { it[DispatchRrCounterTable.targetKey] to it[DispatchRrCounterTable.counter] }
}
