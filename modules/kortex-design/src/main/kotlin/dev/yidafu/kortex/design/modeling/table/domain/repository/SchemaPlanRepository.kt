package dev.yidafu.kortex.design.modeling.table.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.design.api.model.SchemaPlanStatus
import dev.yidafu.kortex.design.modeling.table.domain.table.ImpactReport
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaPlanRow
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaPlanTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * 表结构方案仓单文件（2026-12-06 拆分批）。
 */

/** 方案仓：状态机 CAS 迁移族（approve/reject/startExecuting/finish）+ 活跃单查重 + 全局执行锁 */
@Suppress("LongParameterList") // 同上：CAS 迁移方法带前置态与审计双尾参，收参数对象只加解包噪音
@Component // 同上
class SchemaPlanRepository {
    fun insert(
        planNo: String,
        tableName: String,
        status: SchemaPlanStatus,
        checksum: String,
        changeCount: Int,
        targetVersion: Int?,
        impact: ImpactReport?,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        SchemaPlanTable
            .insert {
                it[SchemaPlanTable.planNo] = planNo
                it[dataTable] = tableName
                it[SchemaPlanTable.status] = status.name
                it[SchemaPlanTable.checksum] = checksum
                it[SchemaPlanTable.changeCount] = changeCount
                it[SchemaPlanTable.targetVersion] = targetVersion
                it[impactReport] = impact
                it.stampCreated(SchemaPlanTable, actor, now)
            }.let { checkNotNull(it)[SchemaPlanTable.id].value }

    /** 占位号换正式号（SP-yyyy-nnnn，同事务内调用；uk 冲突不可能——id 唯一） */
    fun assignPlanNo(
        id: Long,
        planNo: String,
    ): Boolean =
        SchemaPlanTable.update({ SchemaPlanTable.id eq id }) {
            it[SchemaPlanTable.planNo] = planNo
        } > 0

    fun findById(id: Long): SchemaPlanRow? =
        SchemaPlanTable
            .selectAll()
            .where { SchemaPlanTable.id eq id }
            .firstOrNull()
            ?.let(SchemaPlanRow::of)

    fun list(
        page: Int,
        size: Int,
        status: SchemaPlanStatus?,
        tableName: String?,
    ): Pair<List<SchemaPlanRow>, Long> {
        val cond =
            combine(
                listOfNotNull(
                    status?.let { SchemaPlanTable.status eq it.name },
                    tableName?.takeIf { t -> t.isNotBlank() }?.let { t -> SchemaPlanTable.dataTable eq t },
                ),
            )
        val total = SchemaPlanTable.selectAll().where { cond }.count()
        val rows =
            SchemaPlanTable
                .selectAll()
                .where { cond }
                .orderBy(SchemaPlanTable.id, SortOrder.DESC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(SchemaPlanRow::of)
        return rows to total
    }

    /** 活跃方案（待审/已批/执行中——存在则拒重复生成，40924 语义交 core） */
    fun findActiveOf(tableName: String): SchemaPlanRow? =
        SchemaPlanTable
            .selectAll()
            .where {
                (SchemaPlanTable.dataTable eq tableName) and
                    (
                        (SchemaPlanTable.status eq SchemaPlanStatus.PENDING_REVIEW.name) or
                            (SchemaPlanTable.status eq SchemaPlanStatus.APPROVED.name) or
                            (SchemaPlanTable.status eq SchemaPlanStatus.EXECUTING.name)
                    )
            }.firstOrNull()
            ?.let(SchemaPlanRow::of)

    /** 平台级执行锁：全局同时仅一个 EXECUTING（40925 语义交 core） */
    fun existsExecutingGlobally(): Boolean =
        SchemaPlanTable.selectAll().where { SchemaPlanTable.status eq SchemaPlanStatus.EXECUTING.name }.any()

    fun approve(
        id: Long,
        expectedVersion: Long,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        SchemaPlanTable.update({
            (SchemaPlanTable.id eq id) and
                (SchemaPlanTable.status eq SchemaPlanStatus.PENDING_REVIEW.name) and
                (SchemaPlanTable.versionNo eq expectedVersion)
        }) {
            it[status] = SchemaPlanStatus.APPROVED.name
            it[approvedBy] = actor
            it[approvedAt] = now
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(SchemaPlanTable, actor, now)
        } > 0

    fun reject(
        id: Long,
        expectedVersion: Long,
        reason: String,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        SchemaPlanTable.update({
            (SchemaPlanTable.id eq id) and
                (SchemaPlanTable.status eq SchemaPlanStatus.PENDING_REVIEW.name) and
                (SchemaPlanTable.versionNo eq expectedVersion)
        }) {
            it[status] = SchemaPlanStatus.REJECTED.name
            it[rejectReason] = reason
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(SchemaPlanTable, actor, now)
        } > 0

    fun startExecuting(
        id: Long,
        expectedVersion: Long,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        SchemaPlanTable.update({
            (SchemaPlanTable.id eq id) and
                (SchemaPlanTable.status eq SchemaPlanStatus.APPROVED.name) and
                (SchemaPlanTable.versionNo eq expectedVersion)
        }) {
            it[status] = SchemaPlanStatus.EXECUTING.name
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(SchemaPlanTable, actor, now)
        } > 0

    fun finish(
        id: Long,
        expectedVersion: Long,
        finalStatus: SchemaPlanStatus,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        SchemaPlanTable.update({
            (SchemaPlanTable.id eq id) and
                (SchemaPlanTable.status eq SchemaPlanStatus.EXECUTING.name) and
                (SchemaPlanTable.versionNo eq expectedVersion)
        }) {
            it[status] = finalStatus.name
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(SchemaPlanTable, actor, now)
        } > 0
}
