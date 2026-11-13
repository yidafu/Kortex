package dev.yidafu.kortex.workforce.workload.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.workforce.workload.domain.table.WorkloadSnapshotRow
import dev.yidafu.kortex.workforce.workload.domain.table.WorkloadSnapshotTable
import kotlin.math.roundToInt
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ExpressionWithColumnType
import org.jetbrains.exposed.v1.core.IColumnType
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * kx_workload_snapshot 仓（原仓 WorkloadRepository.kt:59-84 行为对齐，d04 复核确认的 upsert 锚）：
 * 四计数原子自增 UPDATE（GREATEST 钳 0——尽力而为档事件乱序/重复的负增量吸收）→ 0 行 = 首签
 * INSERT 落行（四计数负增量 coerceAtLeast(0) 起步；并发首签由 uk_workload_person 兜底）→ 命中行
 * 同事务 recomputeInFlight（in_flight = signed + ROUND(candidate × weight)——折算只在重算时发生
 * 一次不逐事件累加舍入）。显式无乐观锁（D31/裁决 M3）；每日校准绝对值覆盖自愈（calibrate 备而
 * 未挂 Job——校准 Job 后置 §6-6）。
 */

/** 四口径增量载体（PersonDelta 拆解后的仓侧形态；负增量合法——钳 0 吸收） */
data class WorkloadDeltas(
    val signed: Int,
    val candidate: Int,
    val delegated: Int,
    val subtask: Int,
)

/** 负权重口径约定（weight < 0 时 in_flight 重算仍恒 ≥ 0——表达式外层 GREATEST 兜底） */
data class WorkloadWeight(
    val candidateWeight: Double,
)

@Component
class WorkloadRepository {
    fun findById(personId: Long): WorkloadSnapshotRow? =
        WorkloadSnapshotTable
            .selectAll()
            .where { WorkloadSnapshotTable.personId eq personId }
            .limit(1)
            .firstOrNull()
            ?.let(WorkloadSnapshotRow::of)

    /** 批量快照读（无快照者不出现于结果——「不落假 0」降级语义的读面承载，D31） */
    fun findByPersonIds(personIds: Collection<Long>): List<WorkloadSnapshotRow> =
        if (personIds.isEmpty()) {
            emptyList()
        } else {
            WorkloadSnapshotTable.selectAll().where { WorkloadSnapshotTable.personId inList personIds }.map(WorkloadSnapshotRow::of)
        }

    /**
     * 原子自增 upsert（§2.4.8⑨）：GREATEST(0, 列 + 增量) 单语句四计数 → 0 行 = 首签 INSERT
     * （并发首签败方 23505 交调用方尽力而为档吸收）→ in_flight 派生重算（读后写同事务——派生列
     * 非计数本体，时序竞态由每日校准自愈）。
     */
    fun adjust(
        personId: Long,
        deltas: WorkloadDeltas,
        weight: WorkloadWeight,
        actor: String,
        now: java.time.OffsetDateTime,
    ) {
        val updated =
            WorkloadSnapshotTable.update({ WorkloadSnapshotTable.personId eq personId }) {
                it[signedCount] = nonNegInc(WorkloadSnapshotTable.signedCount, deltas.signed)
                it[candidateCount] = nonNegInc(WorkloadSnapshotTable.candidateCount, deltas.candidate)
                it[delegatedCount] = nonNegInc(WorkloadSnapshotTable.delegatedCount, deltas.delegated)
                it[subtaskCount] = nonNegInc(WorkloadSnapshotTable.subtaskCount, deltas.subtask)
                it[lastUpdated] = now
                it.stampUpdated(WorkloadSnapshotTable, actor)
            }
        if (updated == 0) {
            // 首签落行：四计数以负增量钳 0 起步；in_flight 同表达式口径重算
            WorkloadSnapshotTable.insert {
                it[WorkloadSnapshotTable.personId] = personId
                val signed = deltas.signed.coerceAtLeast(0)
                val candidate = deltas.candidate.coerceAtLeast(0)
                it[WorkloadSnapshotTable.signedCount] = signed
                it[WorkloadSnapshotTable.candidateCount] = candidate
                it[WorkloadSnapshotTable.delegatedCount] = deltas.delegated.coerceAtLeast(0)
                it[WorkloadSnapshotTable.subtaskCount] = deltas.subtask.coerceAtLeast(0)
                it[inFlightCount] = inFlightOf(signed, candidate, weight)
                it[WorkloadSnapshotTable.lastUpdated] = now
                it.stampCreated(WorkloadSnapshotTable, actor, now)
            }
        } else {
            recomputeInFlight(personId, weight, actor, now)
        }
    }

    /** in_flight 派生重算 = signed + ROUND(candidate × weight)（读后写同事务；非计数本体，校准自愈） */
    fun recomputeInFlight(
        personId: Long,
        weight: WorkloadWeight,
        actor: String,
        now: java.time.OffsetDateTime,
    ) {
        val row = findById(personId) ?: return
        val inFlight = inFlightOf(row.signedCount, row.candidateCount, weight)
        if (inFlight != row.inFlightCount) {
            WorkloadSnapshotTable.update({ WorkloadSnapshotTable.personId eq personId }) {
                it[inFlightCount] = inFlight
                it[lastUpdated] = now
                it.stampUpdated(WorkloadSnapshotTable, actor)
            }
        }
    }

    /** 每日校准（绝对值覆盖自愈；校准 Job 后置 §6-6——仓方法先备，Job 挂载随观测面批） */
    fun calibrate(
        personId: Long,
        absolute: WorkloadDeltas,
        weight: WorkloadWeight,
        actor: String,
        now: java.time.OffsetDateTime,
    ) {
        val updated =
            WorkloadSnapshotTable.update({ WorkloadSnapshotTable.personId eq personId }) {
                it[signedCount] = absolute.signed
                it[candidateCount] = absolute.candidate
                it[delegatedCount] = absolute.delegated
                it[subtaskCount] = absolute.subtask
                it[inFlightCount] = inFlightOf(absolute.signed, absolute.candidate, weight)
                it[lastUpdated] = now
                it.stampUpdated(WorkloadSnapshotTable, actor)
            }
        if (updated == 0) {
            WorkloadSnapshotTable.insert {
                it[WorkloadSnapshotTable.personId] = personId
                it[WorkloadSnapshotTable.signedCount] = absolute.signed
                it[WorkloadSnapshotTable.candidateCount] = absolute.candidate
                it[WorkloadSnapshotTable.delegatedCount] = absolute.delegated
                it[WorkloadSnapshotTable.subtaskCount] = absolute.subtask
                it[inFlightCount] = inFlightOf(absolute.signed, absolute.candidate, weight)
                it[WorkloadSnapshotTable.lastUpdated] = now
                it.stampCreated(WorkloadSnapshotTable, actor, now)
            }
        }
    }

    private fun inFlightOf(
        signed: Int,
        candidate: Int,
        weight: WorkloadWeight,
    ): Int = signed + (candidate * weight.candidateWeight).roundToInt()

    /** GREATEST(0, 列 + 增量) 自定义 SQL 函数表达式（钳 0 原子语义；delta 为 Int 字面量无注入面） */
    private class NonNegInc(
        private val column: Column<Int>,
        private val delta: Int,
    ) : ExpressionWithColumnType<Int>() {
        @Suppress("UNCHECKED_CAST")
        override val columnType: IColumnType<Int> = column.columnType as IColumnType<Int>

        override fun toQueryBuilder(queryBuilder: QueryBuilder) {
            queryBuilder.append("GREATEST(0, ")
            queryBuilder.append(column)
            queryBuilder.append(" + ")
            queryBuilder.registerArgument(column, delta)
            queryBuilder.append(")")
        }
    }

    private fun nonNegInc(
        column: Column<Int>,
        delta: Int,
    ): NonNegInc = NonNegInc(column, delta)
}
