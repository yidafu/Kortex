package dev.yidafu.kortex.design.modeling.table.web.mapper

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.SchemaPlanChange
import dev.yidafu.kortex.design.api.model.CompatMatrix
import dev.yidafu.kortex.design.api.model.CompatMatrixEntriesInner
import dev.yidafu.kortex.design.api.model.DataType
import dev.yidafu.kortex.design.api.model.DdlLogEntry
import dev.yidafu.kortex.design.api.model.DdlLogPage
import dev.yidafu.kortex.design.api.model.DriftReport
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.PgColumnDef
import dev.yidafu.kortex.design.api.model.PgIndexDef
import dev.yidafu.kortex.design.api.model.PlanImpact
import dev.yidafu.kortex.design.api.model.PlanImpactReferencedByInner
import dev.yidafu.kortex.design.api.model.SchemaPlan
import dev.yidafu.kortex.design.api.model.SchemaPlanDetail
import dev.yidafu.kortex.design.api.model.SchemaPlanPage
import dev.yidafu.kortex.design.api.model.TableCreate
import dev.yidafu.kortex.design.api.model.TableDef
import dev.yidafu.kortex.design.api.model.TableDefUpdate
import dev.yidafu.kortex.design.api.model.TableEntry
import dev.yidafu.kortex.design.api.model.TableEntryPage
import dev.yidafu.kortex.design.modeling.table.core.CompatMatrix as CompatMatrixSource
import dev.yidafu.kortex.design.modeling.table.core.SchemaPlanService
import dev.yidafu.kortex.design.modeling.table.core.TableModelService
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.DdlChangeLogRow
import dev.yidafu.kortex.design.modeling.table.domain.table.DriftReport as DomainDriftReport
import dev.yidafu.kortex.design.modeling.table.domain.table.ImpactReport
import dev.yidafu.kortex.design.modeling.table.domain.table.IndexDef
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaPlanRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.datetime.Instant as KxInstant

/** java.time.OffsetDateTime → kotlinx.datetime.Instant（0.7+ 移除 java 互转扩展——毫秒精度足够展示面） */
private fun OffsetDateTime.toKt(): KxInstant = KxInstant.fromEpochMilliseconds(toInstant().toEpochMilli())

/*
 * 表建模端点族映射器（架构规则 5/6：mapper 收口 DTO 映射；wire ↔ domain 命名经 import 别名区分）。
 * change_spec jsonb → wire 密封族解码走 KJson（编码同源，SchemaPlanService.encodeSpec）。
 */

fun TableRegistryRow.toEntry(pendingPlanNo: String?): TableEntry =
    TableEntry(
        tableName = tableName,
        status = status,
        role = role,
        currentStructureVersion = currentStructureVersion,
        driftStatus = driftStatus,
        displayName = displayName,
        platform = platform,
        ownerFormKey = ownerFormKey,
        pendingPlanNo = pendingPlanNo,
        updateTime = updateTime.toKt(),
    )

fun TableRegistryRow.toDef(): TableDef =
    TableDef(
        tableName = tableName,
        status = status,
        role = role,
        currentStructureVersion = currentStructureVersion,
        driftStatus = driftStatus,
        columns = structureDef.columns.map { it.toWire() },
        indexes = structureDef.indexes.map { it.toWire() },
        version = versionNo,
        displayName = displayName,
        platform = platform,
        ownerFormKey = ownerFormKey,
    )

fun TableCreate.toCmd(): TableModelService.CreateCmd =
    TableModelService.CreateCmd(
        tableName = tableName,
        displayName = displayName,
        role = role,
        structure = structureOf(columns.map { it.toDomain() }, indexes.orEmpty().map { it.toDomain() }),
    )

fun TableDefUpdate.toCmd(): TableModelService.UpdateCmd =
    TableModelService.UpdateCmd(
        displayName = displayName,
        structure = structureOf(columns.map { it.toDomain() }, indexes.orEmpty().map { it.toDomain() }),
        expectedVersion = version,
    )

fun DomainDriftReport.toWire(
    tableName: String,
    driftStatus: DriftStatus,
): DriftReport =
    DriftReport(
        tableName = tableName,
        driftStatus = driftStatus,
        checkedAt =
            KxInstant.fromEpochMilliseconds(
                Instant
                    .parse(checkedAt)
                    .toEpochMilli(),
            ),
        differences = differences,
    )

fun SchemaPlanRow.toWire(): SchemaPlan =
    SchemaPlan(
        planId = id,
        planNo = planNo,
        tableName = tableName,
        status = status,
        targetVersion = targetVersion,
        checksum = checksum,
        changeCount = changeCount,
        approvedBy = approvedBy,
        approvedAt = approvedAt?.toKt(),
        rejectReason = rejectReason,
        createdBy = createBy,
        createTime = createTime.toKt(),
        version = versionNo,
    )

fun SchemaPlanService.PlanDetail.toWire(): SchemaPlanDetail =
    SchemaPlanDetail(
        plan = plan.toWire(),
        changes = changes.map { KJson.default.decodeFromString(SchemaPlanChange.serializer(), it.changeSpec.toString()) },
        ddlTexts = changes.map { it.ddlText },
        rollbackSqls = changes.map { it.rollbackSql },
        impact = impact.toWire(),
    )

fun ImpactReport.toWire(): PlanImpact =
    PlanImpact(
        referencedBy = referencedBy.map { PlanImpactReferencedByInner(formKey = it.formKey, fieldCount = it.fieldCount) },
        note = note,
    )

fun DdlChangeLogRow.toWire(): DdlLogEntry =
    DdlLogEntry(
        logId = id,
        planNo = planNo,
        tableName = tableName,
        operation = operation,
        ddlText = ddlText,
        checksum = checksum,
        operator = operator,
        approvedBy = approvedBy,
        result = if (result == "SUCCESS") DdlLogEntry.Result.SUCCESS else DdlLogEntry.Result.FAILED,
        durationMs = durationMs,
        createTime = createTime.toKt(),
    )

fun compatMatrixOf(): CompatMatrix =
    CompatMatrix(
        propertyEntries =
            CompatMatrixSource.entries.map { (dataType, types) ->
                CompatMatrixEntriesInner(dataType = dataTypeOf(dataType), allowedTypes = types.toList())
            },
    )

// CompatMatrix.entries 键 = 小写 wire 词表，须按生成枚举的 @SerialName value
// 匹配——按常量名（大写）比对永不命中（2026-11-16 枚举 wire 值坑同族，compat-matrix 端点 500 实证）。
private fun dataTypeOf(wireName: String): DataType = DataType.entries.first { it.value == wireName }

private fun structureOf(
    columns: List<ColumnDef>,
    indexes: List<IndexDef>,
): TableStructure = TableStructure(columns = columns, indexes = indexes)

private fun ColumnDef.toWire(): PgColumnDef =
    PgColumnDef(
        columnName = columnName,
        columnType = columnType,
        length = length,
        precision = precision,
        scale = scale,
        nullable = nullable,
        comment = comment,
    )

private fun IndexDef.toWire(): PgIndexDef = PgIndexDef(indexName = indexName, unique = unique, columns = columns)

private fun PgColumnDef.toDomain(): ColumnDef =
    ColumnDef(
        columnName = columnName,
        columnType = columnType,
        length = length,
        precision = precision,
        scale = scale,
        nullable = nullable,
        comment = comment,
    )

private fun PgIndexDef.toDomain(): IndexDef = IndexDef(indexName = indexName, unique = unique, columns = columns)

fun tableEntryPage(
    items: List<TableEntry>,
    page: Int,
    size: Int,
    total: Long,
): TableEntryPage =
    TableEntryPage(
        items = items,
        page = page,
        propertySize = size,
        total = total,
        totalPages = if (total == 0L) 0 else ((total + size - 1) / size).toInt(),
    )

fun schemaPlanPage(
    items: List<SchemaPlan>,
    page: Int,
    size: Int,
    total: Long,
): SchemaPlanPage =
    SchemaPlanPage(
        items = items,
        page = page,
        propertySize = size,
        total = total,
        totalPages = if (total == 0L) 0 else ((total + size - 1) / size).toInt(),
    )

fun ddlLogPage(
    items: List<DdlLogEntry>,
    page: Int,
    size: Int,
    total: Long,
): DdlLogPage =
    DdlLogPage(
        items = items,
        page = page,
        propertySize = size,
        total = total,
        totalPages = if (total == 0L) 0 else ((total + size - 1) / size).toInt(),
    )
