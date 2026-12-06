package dev.yidafu.kortex.design.modeling.table.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.design.modeling.table.domain.table.ChangeExecuteStatus
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaChangeRow
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaChangeTable
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * 表结构变更明细仓单文件（2026-12-06 拆分批）。
 */

/** 变更明细仓：批量落单 + 按 planId 读（execute_order 序）+ 执行状态回写 */
@Component // 同上
class SchemaChangeRepository {
    data class Insert(
        val executeOrder: Int,
        val changeType: String,
        val changeSpec: JsonObject,
        val ddlText: String,
        val rollbackSql: String,
        val checksum: String,
    )

    fun insertAll(
        planId: Long,
        changes: List<Insert>,
        actor: String,
        now: OffsetDateTime,
    ) {
        changes.forEach { c ->
            SchemaChangeTable.insert {
                it[SchemaChangeTable.planId] = planId
                it[SchemaChangeTable.executeOrder] = c.executeOrder
                it[SchemaChangeTable.changeType] = c.changeType
                it[SchemaChangeTable.changeSpec] = c.changeSpec
                it[SchemaChangeTable.ddlText] = c.ddlText
                it[SchemaChangeTable.rollbackSql] = c.rollbackSql
                it[SchemaChangeTable.checksum] = c.checksum
                it[SchemaChangeTable.executeStatus] = ChangeExecuteStatus.PENDING.name
                it.stampCreated(SchemaChangeTable, actor, now)
            }
        }
    }

    fun findByPlanId(planId: Long): List<SchemaChangeRow> =
        SchemaChangeTable
            .selectAll()
            .where { SchemaChangeTable.planId eq planId }
            .orderBy(SchemaChangeTable.executeOrder)
            .map(SchemaChangeRow::of)

    fun markExecuteStatus(
        planId: Long,
        executeOrder: Int,
        status: ChangeExecuteStatus,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        SchemaChangeTable.update({
            (SchemaChangeTable.planId eq planId) and (SchemaChangeTable.executeOrder eq executeOrder)
        }) {
            it[SchemaChangeTable.executeStatus] = status.name
            it.stampUpdated(SchemaChangeTable, actor, now)
        } > 0
}
