package dev.yidafu.kortex.sla.escalation.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationExecutionRow
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationExecutionStatus
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationExecutionTable
import dev.yidafu.kortex.sla.escalation.domain.table.StringListCarrier
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Repository

/*
 * 档位执行记录仓（§2.3.6 / §2.5.7-②③——只追加：insert / latestSuccessByObject〔min-gap 锚，
 * 仅 SUCCESS 式——FAILED 不锚定下轮重试〕/ latestTerminal〔幂等谓词 + repeat 窗口〕/ 端点分页查询）。仓不发起事务。
 */

@Repository
class EscalationExecutionRepository {
    /** 只追加落行（动作 + 执行记录同事务——FAILED 行由扫描器异常支路独立短事务落；[actor] = 署名） */
    fun insert(
        row: EscalationExecutionRow,
        actor: String,
    ): Int =
        EscalationExecutionTable
            .insert {
                it[EscalationExecutionTable.escalationKey] = row.escalationKey
                it[EscalationExecutionTable.objectType] = row.objectType.name
                it[EscalationExecutionTable.objectKey] = row.objectKey
                it[EscalationExecutionTable.businessKey] = row.businessKey
                it[EscalationExecutionTable.tierIndex] = row.tierIndex
                it[EscalationExecutionTable.triggerType] = row.triggerType
                it[EscalationExecutionTable.action] = row.action
                it[EscalationExecutionTable.targetsJson] = row.targets?.let { targets -> StringListCarrier(targets) }
                it[EscalationExecutionTable.status] = row.status.name
                it[EscalationExecutionTable.detail] = row.detail
                it[EscalationExecutionTable.executedAt] = row.executedAt
                it.stampCreated(EscalationExecutionTable, actor, row.executedAt)
            }.insertedCount

    /**
     * 同对象最近一次 SUCCESS 执行（min-gap 锚——「仅 SUCCESS 推进」语义整式：FAILED 行不锚定
     * 间隔，下轮重试不被自家失败行阻断，§2.5.7-②）。
     */
    fun latestSuccessByObject(
        escalationKey: String,
        objectKey: String,
    ): EscalationExecutionRow? =
        EscalationExecutionTable
            .selectAll()
            .where {
                (EscalationExecutionTable.escalationKey eq escalationKey) and
                    (EscalationExecutionTable.objectKey eq objectKey) and
                    (EscalationExecutionTable.status eq EscalationExecutionStatus.SUCCESS.name)
            }.orderBy(EscalationExecutionTable.executedAt, SortOrder.DESC)
            .limit(1)
            .singleOrNull()
            ?.let(EscalationExecutionRow.Companion::of)

    /**
     * 幂等终态谓词（§2.5.7-②③——escalation_key + object_key + tier_index + status ∈ {SUCCESS, SKIPPED}
     * + repeat 窗口 [windowStart, +∞)；windowStart = null 不限窗口〔非提醒类恒幂等一次〕）。
     * 与动作执行同一短事务（锁内终态复查——跨事务 check-then-act 竞态修复语义）。
     */
    fun latestTerminal(
        escalationKey: String,
        objectKey: String,
        tierIndex: Int,
        windowStart: OffsetDateTime?,
    ): EscalationExecutionRow? {
        var predicate: Op<Boolean> =
            (EscalationExecutionTable.escalationKey eq escalationKey) and
                (EscalationExecutionTable.objectKey eq objectKey) and
                (EscalationExecutionTable.tierIndex eq tierIndex) and
                (
                    EscalationExecutionTable.status inList
                        listOf(EscalationExecutionStatus.SUCCESS.name, EscalationExecutionStatus.SKIPPED.name)
                )
        if (windowStart != null) predicate = predicate and (EscalationExecutionTable.executedAt greaterEq windowStart)
        return EscalationExecutionTable
            .selectAll()
            .where { predicate }
            .orderBy(EscalationExecutionTable.executedAt, SortOrder.DESC)
            .limit(1)
            .singleOrNull()
            ?.let(EscalationExecutionRow.Companion::of)
    }

    /** 端点分页查询（businessKey/escalationKey 至少其一——原仓口径；executed_at 降序） */
    fun page(
        escalationKey: String?,
        businessKey: String?,
        page: Int,
        size: Int,
    ): Pair<List<EscalationExecutionRow>, Long> {
        var predicate: Op<Boolean> = Op.TRUE
        escalationKey?.let { predicate = predicate and (EscalationExecutionTable.escalationKey eq it) }
        businessKey?.let { predicate = predicate and (EscalationExecutionTable.businessKey eq it) }
        val total =
            EscalationExecutionTable
                .selectAll()
                .where { predicate }
                .count()
        val items =
            EscalationExecutionTable
                .selectAll()
                .where { predicate }
                .orderBy(EscalationExecutionTable.executedAt, SortOrder.DESC)
                .limit(size)
                .offset(((page - 1).coerceAtLeast(0)).toLong() * size)
                .map(EscalationExecutionRow.Companion::of)
        return items to total
    }
}
