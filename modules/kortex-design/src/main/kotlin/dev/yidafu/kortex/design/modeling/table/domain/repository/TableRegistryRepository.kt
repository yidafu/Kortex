package dev.yidafu.kortex.design.modeling.table.domain.repository

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.table.domain.table.DriftReport
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryTable
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.design.modeling.table.infra.seed.TableSeed
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * 表注册中心仓单文件（2026-12-06 行数预算拆分批自 TableRepositories.kt 逐仓出文件——同包移动零涟漪）。
 */

/** 注册中心仓：建模编辑（CAS version）/ 执行登记 / drift 回写 / owner 首绑锁定 */
@Suppress("LongParameterList") // 写仓签名 = 业务键平铺 + 审计双尾参（actor/now 由 core 传入，仓承盖戳不承事务）
@Component // 仓 = 无状态查询/CAS 壳，组件扫描注册（@Import 见 IT）
class TableRegistryRepository {
    fun insert(
        tableName: String,
        displayName: String?,
        role: TableRole,
        structure: TableStructure,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        TableRegistryTable
            .insert {
                it[dataTable] = tableName
                it[TableRegistryTable.displayName] = displayName
                it[status] = TableStatus.DRAFT.name
                it[TableRegistryTable.role] = role.name
                it[platform] = false
                it[structureDef] = structure
                it[driftStatus] = DriftStatus.NOT_CHECKED.name
                it.stampCreated(TableRegistryTable, actor, now)
            }.let { checkNotNull(it)[TableRegistryTable.id].value }

    /** seed 预置插入（启动幂等预置：platform 标记 + ACTIVE + v0；live 实体表可后续经 CREATE_TABLE 方案建立） */
    fun insertSeed(
        seed: TableSeed,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        TableRegistryTable
            .insert {
                it[dataTable] = seed.tableName
                it[TableRegistryTable.displayName] = seed.displayName
                it[status] = TableStatus.ACTIVE.name
                it[TableRegistryTable.role] = seed.role.name
                it[platform] = seed.platform
                it[structureDef] = seed.structure
                it[driftStatus] = DriftStatus.NOT_CHECKED.name
                it.stampCreated(TableRegistryTable, actor, now)
            }.let { checkNotNull(it)[TableRegistryTable.id].value }

    fun findByName(tableName: String): TableRegistryRow? =
        TableRegistryTable
            .selectAll()
            .where { TableRegistryTable.dataTable eq tableName }
            .firstOrNull()
            ?.let(TableRegistryRow::of)

    fun findById(id: Long): TableRegistryRow? =
        TableRegistryTable
            .selectAll()
            .where { TableRegistryTable.id eq id }
            .firstOrNull()
            ?.let(TableRegistryRow::of)

    fun list(
        page: Int,
        size: Int,
        status: TableStatus?,
        driftStatus: DriftStatus?,
        keyword: String?,
    ): Pair<List<TableRegistryRow>, Long> {
        val cond =
            combine(
                listOfNotNull(
                    status?.let { TableRegistryTable.status eq it.name },
                    driftStatus?.let { TableRegistryTable.driftStatus eq it.name },
                    keyword?.takeIf { k -> k.isNotBlank() }?.let { k -> TableRegistryTable.dataTable like "%$k%" },
                ),
            )
        val total = TableRegistryTable.selectAll().where { cond }.count()
        val rows =
            TableRegistryTable
                .selectAll()
                .where { cond }
                .orderBy(TableRegistryTable.dataTable)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(TableRegistryRow::of)
        return rows to total
    }

    /** 保存建模编辑（CAS：version_no 乐观锁；0 行 = 40902 交 core） */
    fun updateModeling(
        id: Long,
        expectedVersion: Long,
        displayName: String?,
        structure: TableStructure,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        TableRegistryTable.update({
            (TableRegistryTable.id eq id) and (TableRegistryTable.versionNo eq expectedVersion)
        }) {
            it[TableRegistryTable.displayName] = displayName
            it[structureDef] = structure
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(TableRegistryTable, actor, now)
        } > 0

    /** 执行成功登记（→ACTIVE + 结构版本推高 + 快照同源结构；CAS 0 行 = 执行期间建模定义被并发修改 → 40902） */
    fun markExecuted(
        id: Long,
        expectedVersion: Long,
        newStructureVersion: Int,
        executedStructure: TableStructure,
        actor: String,
        now: OffsetDateTime,
    ) {
        val updated =
            TableRegistryTable.update({
                (TableRegistryTable.id eq id) and (TableRegistryTable.versionNo eq expectedVersion)
            }) {
                it[status] = TableStatus.ACTIVE.name
                it[currentStructureVersion] = newStructureVersion
                it[structureDef] = executedStructure
                it[driftStatus] = DriftStatus.CONSISTENT.name
                it[versionNo] = expectedVersion + 1
                it.stampUpdated(TableRegistryTable, actor, now)
            }
        if (updated == 0) {
            throw KortexException(
                ErrorCodes.VERSION_CONFLICT,
                "执行登记时建模定义已被并发修改（version=$expectedVersion），请重试",
            )
        }
    }

    fun deleteDraft(id: Long): Boolean = TableRegistryTable.deleteWhere { TableRegistryTable.id eq id } > 0

    fun updateDrift(
        id: Long,
        driftStatus: DriftStatus,
        report: DriftReport?,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        TableRegistryTable.update({ TableRegistryTable.id eq id }) {
            it[TableRegistryTable.driftStatus] = driftStatus.name
            it[TableRegistryTable.driftReport] = report
            it.stampUpdated(TableRegistryTable, actor, now)
        } > 0

    /** owner 首绑锁定（仅 owner 为空时可写；0 行 = 已被他表单族锁定，42249 交 core） */
    fun lockOwnerIfAbsent(
        id: Long,
        formKey: String,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        TableRegistryTable.update({
            (TableRegistryTable.id eq id) and TableRegistryTable.ownerFormKey.isNull()
        }) {
            it[ownerFormKey] = formKey
            it.stampUpdated(TableRegistryTable, actor, now)
        } > 0

    /** owner 释放（绑定写面全量替换后不再引用的表；仅 owner 持有者本人可释放） */
    fun releaseOwnerIfHeld(
        id: Long,
        formKey: String,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        TableRegistryTable.update({
            (TableRegistryTable.id eq id) and (TableRegistryTable.ownerFormKey eq formKey)
        }) {
            it[ownerFormKey] = null
            it.stampUpdated(TableRegistryTable, actor, now)
        } > 0
}
