package dev.yidafu.kortex.design.modeling.table.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.SchemaPlanStatus
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.table.domain.table.ChangeExecuteStatus
import dev.yidafu.kortex.design.modeling.table.domain.table.DdlChangeLogRow
import dev.yidafu.kortex.design.modeling.table.domain.table.DdlChangeLogTable
import dev.yidafu.kortex.design.modeling.table.domain.table.DriftReport
import dev.yidafu.kortex.design.modeling.table.domain.table.ImpactReport
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaChangeRow
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaChangeTable
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaPlanRow
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaPlanTable
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaVersionRow
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaVersionTable
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryTable
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.design.modeling.table.infra.seed.TableSeed
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * 表结构子域仓储族（架构规则 5 / 表单域 §4.10.4 定案②）：
 * 仓不发起新事务（@Transactional 归 core）；状态/乐观锁更新一律 CAS（where 带 status + version_no，
 * 0 行 = 冲突交 core 抛 409 语义码）；台账仓仅 INSERT + 读（无 UPDATE/DELETE 面）。
 * 合一文件承 PlatformTables 聚合先例。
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
            throw dev.yidafu.kortex.common.api.KortexException(
                dev.yidafu.kortex.common.api.ErrorCodes.VERSION_CONFLICT,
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

private fun combine(ops: List<Op<Boolean>>): Op<Boolean> =
    when (ops.size) {
        0 -> Op.TRUE
        else -> ops.reduce { acc, op -> acc and op }
    }
