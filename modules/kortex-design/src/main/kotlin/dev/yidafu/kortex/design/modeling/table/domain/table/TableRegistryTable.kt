package dev.yidafu.kortex.design.modeling.table.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * kx_table_registry 表注册中心（R6 表结构先行——表结构是独立资产；表单域核心设计 §4.10.4 定案②）：
 * 建模定义 structure_def 与已执行结构版本分置——草稿期自由编辑 definition，执行成功后才落
 * kx_schema_version 不可变快照并推高 current_structure_version。
 */

object TableRegistryTable : LongIdTable("kx_table_registry"), AuditColumns {
    val dataTable = varchar("table_name", 63)
    val displayName = varchar("display_name", 128).nullable()
    val status = varchar("status", 16)
    val role = varchar("role", 16)
    val platform = bool("platform").default(false)
    val currentStructureVersion = integer("current_structure_version").default(0)

    /** 首绑锁定（可空；跨 form_key 共表 = 绑定写入与发布校验双重拦截 42249） */
    val ownerFormKey = varchar("owner_form_key", 64).nullable()
    val structureDef =
        jsonb(
            "structure_def",
            { KJson.default.encodeToString(TableStructure.serializer(), it) },
            { KJson.default.decodeFromString(TableStructure.serializer(), it) },
        )
    val driftStatus = varchar("drift_status", 16).default(DriftStatus.NOT_CHECKED.name)
    val driftReport =
        jsonb(
            "drift_report",
            { KJson.default.encodeToString(DriftReport.serializer(), it) },
            { KJson.default.decodeFromString(DriftReport.serializer(), it) },
        ).nullable()
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_table_registry_name", dataTable)
        index(customIndexName = "idx_table_registry_status", isUnique = false, status)
    }
}

data class TableRegistryRow(
    val id: Long,
    val tableName: String,
    val displayName: String?,
    val status: TableStatus,
    val role: TableRole,
    val platform: Boolean,
    val currentStructureVersion: Int,
    val ownerFormKey: String?,
    val structureDef: TableStructure,
    val driftStatus: DriftStatus,
    val driftReport: DriftReport?,
    val versionNo: Long,
    val createBy: String,
    val createTime: java.time.OffsetDateTime,
    val updateTime: java.time.OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): TableRegistryRow =
            TableRegistryRow(
                id = r[TableRegistryTable.id].value,
                tableName = r[TableRegistryTable.dataTable],
                displayName = r[TableRegistryTable.displayName],
                status = TableStatus.valueOf(r[TableRegistryTable.status]),
                role = TableRole.valueOf(r[TableRegistryTable.role]),
                platform = r[TableRegistryTable.platform],
                currentStructureVersion = r[TableRegistryTable.currentStructureVersion],
                ownerFormKey = r[TableRegistryTable.ownerFormKey],
                structureDef = r[TableRegistryTable.structureDef],
                driftStatus = DriftStatus.valueOf(r[TableRegistryTable.driftStatus]),
                driftReport = r[TableRegistryTable.driftReport],
                versionNo = r[TableRegistryTable.versionNo],
                createBy = r[TableRegistryTable.createBy],
                createTime = r[TableRegistryTable.createTime],
                updateTime = r[TableRegistryTable.updateTime],
            )
    }
}
