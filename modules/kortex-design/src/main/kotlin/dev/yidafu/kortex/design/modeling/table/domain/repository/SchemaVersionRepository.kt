package dev.yidafu.kortex.design.modeling.table.domain.repository

import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaVersionRow
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaVersionTable
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Component

/*
 * 表结构版本仓单文件（2026-12-06 拆分批）。
 */

/** 结构版本仓：不可变快照只插 + 最新版本号 */
@Component // 同上
class SchemaVersionRepository {
    fun insert(
        tableName: String,
        version: Int,
        planNo: String,
        snapshot: TableStructure,
        now: OffsetDateTime,
    ): Long =
        SchemaVersionTable
            .insert {
                it[dataTable] = tableName
                it[SchemaVersionTable.version] = version
                it[SchemaVersionTable.planNo] = planNo
                it[structureSnapshot] = snapshot
                it[createTime] = now
            }.let { checkNotNull(it)[SchemaVersionTable.id].value }

    fun latestVersionOf(tableName: String): Int? =
        SchemaVersionTable
            .selectAll()
            .where { SchemaVersionTable.dataTable eq tableName }
            .maxOfOrNull { it[SchemaVersionTable.version] }

    fun findByTable(tableName: String): List<SchemaVersionRow> =
        SchemaVersionTable
            .selectAll()
            .where { SchemaVersionTable.dataTable eq tableName }
            .orderBy(SchemaVersionTable.version, SortOrder.DESC)
            .map(SchemaVersionRow::of)
}
