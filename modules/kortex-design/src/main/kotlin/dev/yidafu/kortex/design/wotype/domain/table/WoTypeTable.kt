package dev.yidafu.kortex.design.wotype.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_wo_type 工单类型三级树（行为对齐原仓 0030-form-020）：
 * AABBCC 三级路径码（编码即层级即路径）；parent_code 哨兵空串非 NULL（规避 NULLS DISTINCT 分支）；
 * prefix = 业务号前缀（一级禁配、二/三级必填、全局 UQ；R10：无 BUILTIN seed——类型树由运营配置）。
 * A2 最小面 = 读面（WoTypeQueryService：get/isLaunchable）+ 前缀承载；管理面 CRUD 随 C1。
 */

enum class WoTypeStatus { ENABLED, DISABLED }

enum class WoTypeSource { BUILTIN, CUSTOM }

object WoTypeTable : LongIdTable("kx_wo_type"), AuditColumns {
    val typeCode = varchar("type_code", 6)
    val name = varchar("name", 64)
    val level = integer("level")
    val parentCode = varchar("parent_code", 6).default("")
    val sortNo = integer("sort_no").default(0)
    val status = varchar("status", 16).default(WoTypeStatus.ENABLED.name)
    val prefix = varchar("prefix", 4).nullable()
    val assetSource = varchar("source", 16).default(WoTypeSource.CUSTOM.name)
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_wo_type_code", typeCode)
        uniqueIndex(customIndexName = "uk_wo_type_prefix", prefix)
        uniqueIndex(customIndexName = "uk_wo_type_parent_name", parentCode, name)
        index(customIndexName = "idx_wo_type_parent", isUnique = false, parentCode)
        index(customIndexName = "idx_wo_type_source", isUnique = false, assetSource)
    }
}

data class WoTypeRow(
    val id: Long,
    val typeCode: String,
    val name: String,
    val level: Int,
    val parentCode: String,
    val sortNo: Int,
    val status: WoTypeStatus,
    val prefix: String?,
    val source: WoTypeSource,
    val versionNo: Long,
    val createBy: String,
    val createTime: OffsetDateTime,
    val updateBy: String,
    val updateTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): WoTypeRow =
            WoTypeRow(
                id = r[WoTypeTable.id].value,
                typeCode = r[WoTypeTable.typeCode],
                name = r[WoTypeTable.name],
                level = r[WoTypeTable.level],
                parentCode = r[WoTypeTable.parentCode],
                sortNo = r[WoTypeTable.sortNo],
                status = WoTypeStatus.valueOf(r[WoTypeTable.status]),
                prefix = r[WoTypeTable.prefix],
                source = WoTypeSource.valueOf(r[WoTypeTable.assetSource]),
                versionNo = r[WoTypeTable.versionNo],
                createBy = r[WoTypeTable.createBy],
                createTime = r[WoTypeTable.createTime],
                updateBy = r[WoTypeTable.updateBy],
                updateTime = r[WoTypeTable.updateTime],
            )
    }
}
