package dev.yidafu.kortex.design.modeling.table.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.model.SchemaPlanStatus
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/** 变更执行状态（kx_schema_change.execute_status——纯内部枚举，未进契约面） */
enum class ChangeExecuteStatus { PENDING, EXECUTED, ROLLED_BACK }

/*
 * kx_schema_plan / kx_schema_change / kx_schema_version / kx_ddl_change_log（表单域 §4.10.4 定案②）：
 * 方案状态机宿主 + 变更明细（结构化 ChangeSet 白名单 + checksum）+ 不可变结构版本快照 + 只追加台账。
 */

object SchemaPlanTable : LongIdTable("kx_schema_plan"), AuditColumns {
    val planNo = varchar("plan_no", 24)
    val dataTable = varchar("table_name", 63)
    val status = varchar("status", 24)
    val targetVersion = integer("target_version").nullable()
    val checksum = varchar("checksum", 64)
    val changeCount = integer("change_count").default(0)
    val approvedBy = varchar("approved_by", 64).nullable()
    val approvedAt = timestampWithTimeZone("approved_at").nullable()
    val rejectReason = varchar("reject_reason", 512).nullable()
    val impactReport =
        jsonb(
            "impact_report",
            { KJson.default.encodeToString(ImpactReport.serializer(), it) },
            { KJson.default.decodeFromString(ImpactReport.serializer(), it) },
        ).nullable()
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_schema_plan_no", planNo)
        index(customIndexName = "idx_schema_plan_table", isUnique = false, dataTable, status)
    }
}

/** 影响面报告（impact_report jsonb 载体；反查引用绑定——§4.10.3） */
@kotlinx.serialization.Serializable
data class ImpactReport(
    val referencedBy: List<ImpactRef> = emptyList(),
    val note: String? = null,
)

@kotlinx.serialization.Serializable
data class ImpactRef(
    val formKey: String,
    val fieldCount: Int,
)

data class SchemaPlanRow(
    val id: Long,
    val planNo: String,
    val tableName: String,
    val status: SchemaPlanStatus,
    val targetVersion: Int?,
    val checksum: String,
    val changeCount: Int,
    val approvedBy: String?,
    val approvedAt: java.time.OffsetDateTime?,
    val rejectReason: String?,
    val impactReport: ImpactReport?,
    val versionNo: Long,
    val createBy: String,
    val createTime: java.time.OffsetDateTime,
    val updateTime: java.time.OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): SchemaPlanRow =
            SchemaPlanRow(
                id = r[SchemaPlanTable.id].value,
                planNo = r[SchemaPlanTable.planNo],
                tableName = r[SchemaPlanTable.dataTable],
                status = SchemaPlanStatus.valueOf(r[SchemaPlanTable.status]),
                targetVersion = r[SchemaPlanTable.targetVersion],
                checksum = r[SchemaPlanTable.checksum],
                changeCount = r[SchemaPlanTable.changeCount],
                approvedBy = r[SchemaPlanTable.approvedBy],
                approvedAt = r[SchemaPlanTable.approvedAt],
                rejectReason = r[SchemaPlanTable.rejectReason],
                impactReport = r[SchemaPlanTable.impactReport],
                versionNo = r[SchemaPlanTable.versionNo],
                createBy = r[SchemaPlanTable.createBy],
                createTime = r[SchemaPlanTable.createTime],
                updateTime = r[SchemaPlanTable.updateTime],
            )
    }
}

/** 变更明细：change_spec jsonb = 结构化白名单变更（领域载体见 core/diff 引擎的 PlanChange 输出） */
object SchemaChangeTable : LongIdTable("kx_schema_change"), AuditColumns {
    val planId = long("plan_id")
    val executeOrder = integer("execute_order")
    val changeType = varchar("change_type", 24)
    val changeSpec =
        jsonb(
            "change_spec",
            {
                KJson.default.encodeToString(
                    kotlinx.serialization.json.JsonObject
                        .serializer(),
                    it,
                )
            },
            {
                KJson.default.decodeFromString(
                    kotlinx.serialization.json.JsonObject
                        .serializer(),
                    it,
                )
            },
        )
    val ddlText = text("ddl_text")
    val rollbackSql = text("rollback_sql")
    val checksum = varchar("checksum", 64)
    val executeStatus = varchar("execute_status", 16).default(ChangeExecuteStatus.PENDING.name)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_schema_change_order", planId, executeOrder)
        index(customIndexName = "idx_schema_change_plan", isUnique = false, planId)
    }
}

data class SchemaChangeRow(
    val id: Long,
    val planId: Long,
    val executeOrder: Int,
    val changeType: String,
    val changeSpec: kotlinx.serialization.json.JsonObject,
    val ddlText: String,
    val rollbackSql: String,
    val checksum: String,
    val executeStatus: ChangeExecuteStatus,
) {
    companion object {
        fun of(r: ResultRow): SchemaChangeRow =
            SchemaChangeRow(
                id = r[SchemaChangeTable.id].value,
                planId = r[SchemaChangeTable.planId],
                executeOrder = r[SchemaChangeTable.executeOrder],
                changeType = r[SchemaChangeTable.changeType],
                changeSpec = r[SchemaChangeTable.changeSpec],
                ddlText = r[SchemaChangeTable.ddlText],
                rollbackSql = r[SchemaChangeTable.rollbackSql],
                checksum = r[SchemaChangeTable.checksum],
                executeStatus = ChangeExecuteStatus.valueOf(r[SchemaChangeTable.executeStatus]),
            )
    }
}

/** 结构版本快照（发布后不可变；快照 = 执行成功时刻的 TableStructure） */
object SchemaVersionTable : LongIdTable("kx_schema_version") {
    val dataTable = varchar("table_name", 63)
    val version = integer("version")
    val planNo = varchar("plan_no", 24)
    val structureSnapshot =
        jsonb(
            "structure_snapshot",
            { KJson.default.encodeToString(TableStructure.serializer(), it) },
            { KJson.default.decodeFromString(TableStructure.serializer(), it) },
        )
    val createTime = timestampWithTimeZone("create_time")

    init {
        uniqueIndex(customIndexName = "uk_schema_version", dataTable, version)
    }
}

data class SchemaVersionRow(
    val id: Long,
    val tableName: String,
    val version: Int,
    val planNo: String,
    val structureSnapshot: TableStructure,
    val createTime: java.time.OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): SchemaVersionRow =
            SchemaVersionRow(
                id = r[SchemaVersionTable.id].value,
                tableName = r[SchemaVersionTable.dataTable],
                version = r[SchemaVersionTable.version],
                planNo = r[SchemaVersionTable.planNo],
                structureSnapshot = r[SchemaVersionTable.structureSnapshot],
                createTime = r[SchemaVersionTable.createTime],
            )
    }
}

/** DDL 台账（只追加：应用层仅 INSERT——成功失败均落行；语义承 M04，无 UPDATE/DELETE 面） */
object DdlChangeLogTable : LongIdTable("kx_ddl_change_log") {
    val planNo = varchar("plan_no", 24).nullable()
    val dataTable = varchar("table_name", 63)
    val operation = varchar("operation", 24)
    val ddlText = text("ddl_text")
    val checksum = varchar("checksum", 64).nullable()
    val operator = varchar("operator", 64)
    val approvedBy = varchar("approved_by", 64).nullable()
    val result = varchar("result", 16)
    val durationMs = long("duration_ms").nullable()
    val createTime = timestampWithTimeZone("create_time")

    init {
        index(customIndexName = "idx_ddl_log_table_time", isUnique = false, dataTable, createTime)
    }
}

data class DdlChangeLogRow(
    val id: Long,
    val planNo: String?,
    val tableName: String,
    val operation: String,
    val ddlText: String,
    val checksum: String?,
    val operator: String,
    val approvedBy: String?,
    val result: String,
    val durationMs: Long?,
    val createTime: java.time.OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): DdlChangeLogRow =
            DdlChangeLogRow(
                id = r[DdlChangeLogTable.id].value,
                planNo = r[DdlChangeLogTable.planNo],
                tableName = r[DdlChangeLogTable.dataTable],
                operation = r[DdlChangeLogTable.operation],
                ddlText = r[DdlChangeLogTable.ddlText],
                checksum = r[DdlChangeLogTable.checksum],
                operator = r[DdlChangeLogTable.operator],
                approvedBy = r[DdlChangeLogTable.approvedBy],
                result = r[DdlChangeLogTable.result],
                durationMs = r[DdlChangeLogTable.durationMs],
                createTime = r[DdlChangeLogTable.createTime],
            )
    }
}
