package dev.yidafu.kortex.dispatch.geo.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.JsonElementCarrier
import dev.yidafu.kortex.dispatch.config.domain.table.StringListCarrier
import java.math.BigDecimal
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * 区域三表（§2.3.6，D25——地理分派器名下配置资产；结构与语义 1:1 对齐原仓 §3.2）。
 * 一表两用 ADMIN + 自定义；层级树限同列表内；网格派单承载 = 约定用法（§2.4.4——零新表零新列）。
 */

/** 列表类型：SYSTEM 仅 ADMIN 一个（禁改禁停禁删 40930） */
enum class RegionListType { SYSTEM, BUSINESS }

/** 区域类型（region_type 值域；网格派单 = JURISDICTION 片区 + GRID 网格两级树） */
enum class RegionType { ADMIN, POLYGON, CIRCLE_BUFFER, GRID, ROUTE, SITE, JURISDICTION }

/** 区域层级（level 值域） */
enum class RegionLevel { CITY, DISTRICT, STREET, CUSTOM }

/** 映射目标类型（target_type 值域；组织/班组 = 成员处置人 + 负责人主管，§2.3.6 目标解析语义） */
enum class MappingTargetType { ORG, ROLE, CREW, PERSON }

/** 坐标系（coord_system 值域；匹配前归一 GCJ02——D45 归一在触发组装步 0） */
enum class CoordSystem { GCJ02, WGS84 }

/** kx_region_list 场景区域集 */
object RegionListTable : LongIdTable("kx_region_list"), AuditColumns {
    val listKey = varchar("list_key", 64)
    val name = varchar("name", 128)
    val description = varchar("description", 512).nullable()
    val listType = varchar("list_type", 16)
    val allowedRegionTypesJson =
        jsonb<String>("allowed_region_types_json", { raw -> raw }, { raw -> raw }).nullable()
    val status = varchar("status", 16).default("ENABLED")
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_region_list_key", listKey)
        index(customIndexName = "idx_region_list_status", isUnique = false, status)
    }
}

data class RegionListRow(
    val id: Long,
    val listKey: String,
    val name: String,
    val description: String?,
    val listType: RegionListType,
    val allowedRegionTypes: List<String>?,
    val status: String,
    val versionNo: Long,
) {
    companion object {
        fun of(r: ResultRow): RegionListRow =
            RegionListRow(
                id = r[RegionListTable.id].value,
                listKey = r[RegionListTable.listKey],
                name = r[RegionListTable.name],
                description = r[RegionListTable.description],
                listType = RegionListType.valueOf(r[RegionListTable.listType]),
                allowedRegionTypes = StringListCarrier.decode(r[RegionListTable.allowedRegionTypesJson]),
                status = r[RegionListTable.status],
                versionNo = r[RegionListTable.versionNo],
            )
    }
}

/** kx_geo_region 地理区域（一表两用；单隶属唯一列表；ADMIN 部分唯一 admin_code 见 V7） */
object GeoRegionTable : LongIdTable("kx_geo_region"), AuditColumns {
    val regionKey = varchar("region_key", 64)
    val listKey = varchar("list_key", 64)
    val name = varchar("name", 128)
    val regionType = varchar("region_type", 16)
    val level = varchar("level", 16)
    val adminCode = varchar("admin_code", 12).nullable()
    val parentKey = varchar("parent_key", 64).nullable()
    val geojson =
        jsonb<JsonElement>(
            "geojson",
            JsonElementCarrier::serialize,
            JsonElementCarrier::deserialize,
        ).nullable()
    val radiusMeter = decimal("radius_meter", 12, 2).nullable()
    val coordSystem = varchar("coord_system", 8).default("GCJ02")
    val priority = integer("priority").default(0)
    val effectiveFrom = timestampWithTimeZone("effective_from").nullable()
    val effectiveTo = timestampWithTimeZone("effective_to").nullable()
    val status = varchar("status", 16).default("ENABLED")
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_geo_region_key", regionKey)
        index(customIndexName = "idx_geo_region_list_status", isUnique = false, listKey, status)
        index(customIndexName = "idx_geo_region_admin_code", isUnique = false, adminCode)
        index(customIndexName = "idx_geo_region_parent", isUnique = false, parentKey)
        index(customIndexName = "idx_geo_region_status", isUnique = false, status)
    }
}

data class GeoRegionRow(
    val id: Long,
    val regionKey: String,
    val listKey: String,
    val name: String,
    val regionType: RegionType,
    val level: RegionLevel,
    val adminCode: String?,
    val parentKey: String?,
    val geojson: JsonElement?,
    val radiusMeter: BigDecimal?,
    val coordSystem: String,
    val priority: Int,
    val effectiveFrom: OffsetDateTime?,
    val effectiveTo: OffsetDateTime?,
    val status: String,
    val versionNo: Long,
) {
    companion object {
        fun of(r: ResultRow): GeoRegionRow =
            GeoRegionRow(
                id = r[GeoRegionTable.id].value,
                regionKey = r[GeoRegionTable.regionKey],
                listKey = r[GeoRegionTable.listKey],
                name = r[GeoRegionTable.name],
                regionType = RegionType.valueOf(r[GeoRegionTable.regionType]),
                level = RegionLevel.valueOf(r[GeoRegionTable.level]),
                adminCode = r[GeoRegionTable.adminCode],
                parentKey = r[GeoRegionTable.parentKey],
                geojson = r[GeoRegionTable.geojson],
                radiusMeter = r[GeoRegionTable.radiusMeter],
                coordSystem = r[GeoRegionTable.coordSystem],
                priority = r[GeoRegionTable.priority],
                effectiveFrom = r[GeoRegionTable.effectiveFrom],
                effectiveTo = r[GeoRegionTable.effectiveTo],
                status = r[GeoRegionTable.status],
                versionNo = r[GeoRegionTable.versionNo],
            )
    }
}

/** kx_region_org_mapping 目标展开映射 */
object RegionOrgMappingTable : LongIdTable("kx_region_org_mapping"), AuditColumns {
    val regionKey = varchar("region_key", 64)
    val targetType = varchar("target_type", 16)
    val targetKey = varchar("target_key", 64)
    val mappingPriority = integer("mapping_priority").default(0)
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        index(customIndexName = "idx_region_mapping_region", isUnique = false, regionKey)
        uniqueIndex(
            customIndexName = "uk_region_mapping_target",
            regionKey,
            targetType,
            targetKey,
        )
    }
}

data class RegionOrgMappingRow(
    val id: Long,
    val regionKey: String,
    val targetType: MappingTargetType,
    val targetKey: String,
    val mappingPriority: Int,
    val versionNo: Long,
) {
    companion object {
        fun of(r: ResultRow): RegionOrgMappingRow =
            RegionOrgMappingRow(
                id = r[RegionOrgMappingTable.id].value,
                regionKey = r[RegionOrgMappingTable.regionKey],
                targetType = MappingTargetType.valueOf(r[RegionOrgMappingTable.targetType]),
                targetKey = r[RegionOrgMappingTable.targetKey],
                mappingPriority = r[RegionOrgMappingTable.mappingPriority],
                versionNo = r[RegionOrgMappingTable.versionNo],
            )
    }
}
