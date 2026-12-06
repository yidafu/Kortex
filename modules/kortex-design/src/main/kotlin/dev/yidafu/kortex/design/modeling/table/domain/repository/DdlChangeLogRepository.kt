package dev.yidafu.kortex.design.modeling.table.domain.repository

import dev.yidafu.kortex.design.modeling.table.domain.table.DdlChangeLogRow
import dev.yidafu.kortex.design.modeling.table.domain.table.DdlChangeLogTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Component

/*
 * DDL 台账仓单文件（2026-12-06 拆分批）。
 */

/** DDL 台账仓：只追加（仅 INSERT + 读；成功失败均落行——无 UPDATE/DELETE 面） */
@Suppress("LongParameterList") // 台账行字段即落库列，平铺 = 与 kx_ddl_change_log 列序同构（可读性优先）
@Component // 同上
class DdlChangeLogRepository {
    fun insert(
        planNo: String?,
        tableName: String,
        operation: String,
        ddlText: String,
        checksum: String?,
        operator: String,
        approvedBy: String?,
        result: String,
        durationMs: Long?,
        now: OffsetDateTime,
    ): Long =
        DdlChangeLogTable
            .insert {
                it[DdlChangeLogTable.planNo] = planNo
                it[dataTable] = tableName
                it[DdlChangeLogTable.operation] = operation
                it[DdlChangeLogTable.ddlText] = ddlText
                it[DdlChangeLogTable.checksum] = checksum
                it[DdlChangeLogTable.operator] = operator
                it[DdlChangeLogTable.approvedBy] = approvedBy
                it[DdlChangeLogTable.result] = result
                it[DdlChangeLogTable.durationMs] = durationMs
                it[createTime] = now
            }.let { checkNotNull(it)[DdlChangeLogTable.id].value }

    fun list(
        page: Int,
        size: Int,
        tableName: String?,
        result: String?,
    ): Pair<List<DdlChangeLogRow>, Long> {
        val cond =
            combine(
                listOfNotNull(
                    tableName?.takeIf { t -> t.isNotBlank() }?.let { t -> DdlChangeLogTable.dataTable eq t },
                    result?.takeIf { r -> r.isNotBlank() }?.let { r -> DdlChangeLogTable.result eq r },
                ),
            )
        val total = DdlChangeLogTable.selectAll().where { cond }.count()
        val rows =
            DdlChangeLogTable
                .selectAll()
                .where { cond }
                .orderBy(DdlChangeLogTable.id, SortOrder.DESC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(DdlChangeLogRow::of)
        return rows to total
    }
}
