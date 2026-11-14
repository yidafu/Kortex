package dev.yidafu.kortex.dispatch.geo.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.dispatch.config.domain.table.StringListCarrier
import dev.yidafu.kortex.dispatch.geo.core.GeoRegionPayload
import dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow
import dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionTable
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionListRow
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionListTable
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionListType
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionOrgMappingRow
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionOrgMappingTable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Repository

/*
 * 区域三资产仓（geo/ 三服务与 GeoMatcher 消费面；事务声明在 geo/core 服务层）。
 * 匹配读面 = 启用列表 + 启用区域 + 生效期过滤（停用列表其下区域全退——§2.3.6）。
 */

/** 区划码匹配投影（admin_code 非空保证——空码行查询面滤除，core 匹配层免空防） */
data class AdminCodeRegion(
    val region: GeoRegionRow,
    val adminCode: String,
)

@Repository
class RegionListRepository {
    fun findByKey(listKey: String): RegionListRow? =
        RegionListTable
            .selectAll()
            .where { RegionListTable.listKey eq listKey }
            .firstOrNull()
            ?.let(RegionListRow::of)

    fun listAll(): List<RegionListRow> =
        RegionListTable
            .selectAll()
            .orderBy(RegionListTable.listKey to SortOrder.ASC)
            .map(RegionListRow::of)

    /** 启用列表（匹配参与域；geoListKeys 限定空 = 全部启用列表） */
    fun listEnabled(geoListKeys: List<String>?): List<RegionListRow> {
        val base: Op<Boolean> = RegionListTable.status eq "ENABLED"
        val predicate =
            if (geoListKeys.isNullOrEmpty()) base else base and (RegionListTable.listKey inList geoListKeys)
        return RegionListTable.selectAll().where { predicate }.map(RegionListRow::of)
    }

    /** 列表插入载荷（区划 SYSTEM 形态随 seed；业务面经 RegionListService） */
    data class RegionListInsert(
        val listKey: String,
        val name: String,
        val description: String?,
        val allowedRegionTypes: List<String>?,
        val listType: RegionListType,
        val status: String,
        val actor: String,
    )

    /** 列表插入（区划 SYSTEM 形态随 seed；业务面经 RegionListService） */
    fun insert(payload: RegionListInsert): Long =
        RegionListTable
            .insert {
                it[RegionListTable.listKey] = payload.listKey
                it[RegionListTable.name] = payload.name
                it[RegionListTable.description] = payload.description
                it[RegionListTable.listType] = payload.listType.name
                it[allowedRegionTypesJson] = payload.allowedRegionTypes?.let { types -> StringListCarrier.encode(types) }
                it[RegionListTable.status] = payload.status
                it.stampCreated(RegionListTable, payload.actor)
            }.let { checkNotNull(it)[RegionListTable.id].value }
}

@Repository
class GeoRegionRepository {
    fun findByKey(regionKey: String): GeoRegionRow? =
        GeoRegionTable
            .selectAll()
            .where { GeoRegionTable.regionKey eq regionKey }
            .firstOrNull()
            ?.let(GeoRegionRow::of)

    /** 列表内区域（管理面分页/查询；status 过滤可空） */
    fun listByPredicate(
        listKey: String?,
        regionType: String?,
        status: String?,
        page: Int,
        size: Int,
    ): Pair<List<GeoRegionRow>, Long> {
        val ops =
            buildList {
                listKey?.let { add(GeoRegionTable.listKey eq it) }
                regionType?.let { add(GeoRegionTable.regionType eq it) }
                status?.let { add(GeoRegionTable.status eq it) }
            }
        val predicate = if (ops.isEmpty()) Op.TRUE else ops.reduce { a, b -> a and b }
        val total = GeoRegionTable.selectAll().where { predicate }.count()
        val items =
            GeoRegionTable
                .selectAll()
                .where { predicate }
                .orderBy(GeoRegionTable.regionKey to SortOrder.ASC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(GeoRegionRow::of)
        return items to total
    }

    /** 区划码承载区集（P0 区划比对候选——ADMIN 列表区划 + GRID/JURISDICTION 资产码形态，§2.4.4 网格 P0）。
     *  投影承载非空码（空码行查询面滤除——core 匹配层免空防内联死臂，2026-11-14 强开批） */
    fun listAdminCodeRegions(listKeys: List<String>): List<AdminCodeRegion> =
        if (listKeys.isEmpty()) {
            emptyList()
        } else {
            val predicate =
                (GeoRegionTable.listKey inList listKeys) and
                    (GeoRegionTable.status eq "ENABLED")
            GeoRegionTable
                .selectAll()
                .where { predicate }
                .map(GeoRegionRow::of)
                .mapNotNull { region -> region.adminCode?.takeIf { it.isNotBlank() }?.let { AdminCodeRegion(region, it) } }
        }

    /** 有几何区域集（P1 JTS 线性扫候选——POLYGON/GRID/JURISDICTION 等含 geojson 行） */
    fun listGeometryRegions(listKeys: List<String>): List<GeoRegionRow> =
        if (listKeys.isEmpty()) {
            emptyList()
        } else {
            val predicate =
                (GeoRegionTable.listKey inList listKeys) and
                    (GeoRegionTable.status eq "ENABLED")
            GeoRegionTable
                .selectAll()
                .where { predicate }
                .map(GeoRegionRow::of)
                .filter { it.geojson != null }
        }

    /** 同列表子区域（parent_key 直查——祖先链逐级上溯消费） */
    fun findByParent(
        listKey: String,
        parentKey: String,
    ): List<GeoRegionRow> =
        GeoRegionTable
            .selectAll()
            .where {
                (GeoRegionTable.listKey eq listKey) and
                    (GeoRegionTable.parentKey eq parentKey) and
                    (GeoRegionTable.status eq "ENABLED")
            }.map(GeoRegionRow::of)

    /** 引用反查（列表删除前置 40931——列表内是否还有区域） */
    fun countByList(listKey: String): Long = GeoRegionTable.selectAll().where { GeoRegionTable.listKey eq listKey }.count()

    /** 区域插入（状态恒 ENABLED 起步；校验面在 GeoRegionService） */
    fun insert(
        regionKey: String,
        listKey: String,
        payload: GeoRegionPayload,
        actor: String,
    ): Long =
        GeoRegionTable
            .insert {
                it[GeoRegionTable.regionKey] = regionKey
                it[GeoRegionTable.listKey] = listKey
                it[GeoRegionTable.name] = payload.name
                it[GeoRegionTable.regionType] = payload.regionType
                it[GeoRegionTable.level] = payload.level
                it[GeoRegionTable.adminCode] = payload.adminCode
                it[GeoRegionTable.parentKey] = payload.parentKey
                it[GeoRegionTable.geojson] = payload.geojson
                it[GeoRegionTable.radiusMeter] = payload.radiusMeter
                it[GeoRegionTable.coordSystem] = payload.coordSystem
                it[GeoRegionTable.priority] = payload.priority
                it[status] = "ENABLED"
                it.stampCreated(GeoRegionTable, actor)
            }.let { checkNotNull(it)[GeoRegionTable.id].value }
}

@Repository
class RegionOrgMappingRepository {
    fun findByRegion(regionKey: String): List<RegionOrgMappingRow> =
        RegionOrgMappingTable
            .selectAll()
            .where { RegionOrgMappingTable.regionKey eq regionKey }
            .orderBy(RegionOrgMappingTable.mappingPriority to SortOrder.DESC)
            .map(RegionOrgMappingRow::of)

    /** 启用区域映射（RegionFallbackStep / GRID 派生消费——region 启用性由调用面判定） */
    fun findByRegions(regionKeys: List<String>): List<RegionOrgMappingRow> =
        if (regionKeys.isEmpty()) {
            emptyList()
        } else {
            RegionOrgMappingTable
                .selectAll()
                .where { RegionOrgMappingTable.regionKey inList regionKeys }
                .map(RegionOrgMappingRow::of)
        }

    fun page(
        regionKey: String?,
        page: Int,
        size: Int,
    ): Pair<List<RegionOrgMappingRow>, Long> {
        val predicate = regionKey?.let { RegionOrgMappingTable.regionKey eq it } ?: Op.TRUE
        val total = RegionOrgMappingTable.selectAll().where { predicate }.count()
        val items =
            RegionOrgMappingTable
                .selectAll()
                .where { predicate }
                .orderBy(RegionOrgMappingTable.id to SortOrder.ASC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(RegionOrgMappingRow::of)
        return items to total
    }

    /** 映射插入（重复校验在服务层） */
    fun insert(
        regionKey: String,
        targetType: String,
        targetKey: String,
        mappingPriority: Int,
        actor: String,
    ): Long =
        RegionOrgMappingTable
            .insert {
                it[RegionOrgMappingTable.regionKey] = regionKey
                it[RegionOrgMappingTable.targetType] = targetType
                it[RegionOrgMappingTable.targetKey] = targetKey
                it[RegionOrgMappingTable.mappingPriority] = mappingPriority
                it.stampCreated(RegionOrgMappingTable, actor)
            }.let { checkNotNull(it)[RegionOrgMappingTable.id].value }
}
