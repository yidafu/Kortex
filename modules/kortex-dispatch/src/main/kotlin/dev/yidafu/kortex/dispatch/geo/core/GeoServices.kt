package dev.yidafu.kortex.dispatch.geo.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatchRuleRepository
import dev.yidafu.kortex.dispatch.config.domain.table.StringListCarrier
import dev.yidafu.kortex.dispatch.core.DispatchErrorCodes
import dev.yidafu.kortex.dispatch.geo.domain.repository.GeoRegionRepository
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionListRepository
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionOrgMappingRepository
import dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow
import dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionTable
import dev.yidafu.kortex.dispatch.geo.domain.table.MappingTargetType
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionListRow
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionListTable
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionListType
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionOrgMappingRow
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionOrgMappingTable
import dev.yidafu.kortex.dispatch.infra.JtsLinearScanMatcher
import java.math.BigDecimal
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 区域列表载荷（创建/更新共用参数对象） */
data class RegionListPayload(
    val name: String,
    val description: String?,
    val allowedRegionTypes: List<String>?,
    val status: String?,
)

/** 地理区域载荷（创建参数对象；regionKey/listKey 随通道显式传） */
data class GeoRegionPayload(
    val name: String,
    val regionType: String,
    val level: String,
    val adminCode: String?,
    val parentKey: String?,
    val geojson: JsonElement?,
    val radiusMeter: BigDecimal?,
    val coordSystem: String,
    val priority: Int,
)

/** 地理区域补丁（更新参数对象——可空位 = 不改） */
data class GeoRegionPatch(
    val name: String?,
    val adminCode: String?,
    val parentKey: String?,
    val geojson: JsonElement?,
    val radiusMeter: BigDecimal?,
    val priority: Int?,
    val status: String?,
    val effectiveFrom: java.time.OffsetDateTime?,
    val effectiveTo: java.time.OffsetDateTime?,
)

/*
 * 区域三资产服务（§2.4.5 geo/core：三资产 CRUD + 40930-40933/42250-42252/42258 校验 +
 * geo.region.changed 发布）。物理删除无逻辑删列；删除前置 = 引用反查为空。
 * Exposed 直写（D21：Table 对象即 schema 权威源）；CAS 面在资产行 version_no。
 */

/** 规则 geo 引用反查实现（config 仓只读面消费——域内跨子域查询收口） */
@Component
class RuleGeoReferencingImpl(
    private val ruleRepository: DispatchRuleRepository,
) : RuleGeoReferencing {
    override fun countReferencing(listKey: String): Long = ruleRepository.countReferencingGeoList(listKey)
}

interface RuleGeoReferencing {
    fun countReferencing(listKey: String): Long
}

/** 几何有效性校验（写路径收口 42258——Polygon/MultiPolygon 解析 + buffer(0) 修复语义） */
@Component
class JtsGeometryValidator(
    private val jtsMatcher: JtsLinearScanMatcher,
) : GeometryValidator {
    override fun validate(
        regionType: String,
        geojson: JsonElement?,
    ) {
        if (geojson == null) return // 无边界区域（片区可仅经网格父链触达，§2.4.4）
        if (regionType == "ADMIN" || regionType == "CIRCLE_BUFFER") return // 区划码型无几何 / 圆心自由对象（lon/lat+radius）
        // parseGeometry 内建 buffer(0) 修复（无效面先修复再返回）——修复后仍空面（零面积
        // 塌缩/不可修复形）= 无效，拒绝；空几何 isValid=true 不可作有效性判据
        val parsed =
            jtsMatcher.parseGeometry(geojson.toString())
                ?: throw KortexException(DispatchErrorCodes.DISPATCH_GEO_GEOMETRY_INVALID, "GeoJSON 解析失败（支持 Polygon/MultiPolygon/Point）")
        if (parsed.isEmpty) {
            throw KortexException(DispatchErrorCodes.DISPATCH_GEO_GEOMETRY_INVALID, "几何无效（修复后空面）")
        }
    }
}

interface GeometryValidator {
    fun validate(
        regionType: String,
        geojson: JsonElement?,
    )
}

@Service
@Transactional
class RegionListService(
    private val regionListRepository: RegionListRepository,
    private val geoRegionRepository: GeoRegionRepository,
    private val ruleGeoReferencing: RuleGeoReferencing,
) {
    fun create(
        listKey: String,
        payload: RegionListPayload,
        actor: String,
    ): RegionListRow {
        if (regionListRepository.findByKey(listKey) != null) {
            throw KortexException(DispatchErrorCodes.REGION_MAPPING_DUPLICATE, "列表键已存在：$listKey")
        }
        val id =
            regionListRepository.insert(
                RegionListRepository.RegionListInsert(
                    listKey = listKey,
                    name = payload.name,
                    description = payload.description,
                    allowedRegionTypes = payload.allowedRegionTypes,
                    listType = RegionListType.BUSINESS,
                    status = "ENABLED",
                    actor = actor,
                ),
            )
        return RegionListRow(
            id = id,
            listKey = listKey,
            name = payload.name,
            description = payload.description,
            listType = RegionListType.BUSINESS,
            allowedRegionTypes = payload.allowedRegionTypes,
            status = "ENABLED",
            versionNo = 0,
        )
    }

    fun update(
        listKey: String,
        payload: RegionListPayload,
        expectedVersionNo: Long,
        actor: String,
    ): RegionListRow {
        val existing = requireList(listKey)
        if (existing.listType == RegionListType.SYSTEM) {
            throw KortexException(DispatchErrorCodes.REGION_LIST_SYSTEM_PROTECTED, "系统列表禁改（ADMIN）")
        }
        val updated =
            RegionListTable.update({
                (RegionListTable.listKey eq listKey) and (RegionListTable.versionNo eq expectedVersionNo)
            }) {
                it[RegionListTable.name] = payload.name
                it[RegionListTable.description] = payload.description
                payload.allowedRegionTypes?.let { types -> it[allowedRegionTypesJson] = StringListCarrier.encode(types) }
                payload.status?.let { s -> it[RegionListTable.status] = s }
                it[versionNo] = expectedVersionNo + 1
                it.stampUpdated(RegionListTable, actor)
            }
        if (updated == 0) throw KortexException(ErrorCodes.VERSION_CONFLICT, "region-list 版本冲突：$listKey")
        return requireList(listKey)
    }

    fun delete(listKey: String) {
        val existing = requireList(listKey)
        if (existing.listType == RegionListType.SYSTEM) {
            throw KortexException(DispatchErrorCodes.REGION_LIST_SYSTEM_PROTECTED, "系统列表禁删（ADMIN）")
        }
        if (geoRegionRepository.countByList(listKey) > 0) {
            throw KortexException(DispatchErrorCodes.REGION_LIST_DELETE_BLOCKED, "列表内仍有区域")
        }
        if (ruleGeoReferencing.countReferencing(listKey) > 0) {
            throw KortexException(DispatchErrorCodes.REGION_LIST_DELETE_BLOCKED, "仍被规则 geo_list_keys 引用")
        }
        RegionListTable.deleteWhere { RegionListTable.listKey eq listKey }
    }

    @Transactional(readOnly = true)
    fun get(listKey: String): RegionListRow = requireList(listKey)

    @Transactional(readOnly = true)
    fun listAll(): List<RegionListRow> = regionListRepository.listAll()

    @Transactional(readOnly = true)
    fun countRegions(listKey: String): Long = geoRegionRepository.countByList(listKey)

    private fun requireList(listKey: String): RegionListRow =
        regionListRepository.findByKey(listKey)
            ?: throw KortexException(DispatchErrorCodes.REGION_LIST_NOT_FOUND, "区域列表不存在：$listKey")
}

@Service
@Transactional
class GeoRegionService(
    private val geoRegionRepository: GeoRegionRepository,
    private val regionListRepository: RegionListRepository,
    private val regionOrgMappingRepository: RegionOrgMappingRepository,
    private val geometryValidator: GeometryValidator,
) {
    fun create(
        regionKey: String,
        listKey: String,
        payload: GeoRegionPayload,
        actor: String,
    ): GeoRegionRow {
        val list =
            regionListRepository.findByKey(listKey)
                ?: throw KortexException(DispatchErrorCodes.REGION_LIST_NOT_FOUND, "区域列表不存在：$listKey")
        validateAgainstList(list, payload.regionType, payload.adminCode)
        validateParent(listKey, payload.parentKey)
        geometryValidator.validate(payload.regionType, payload.geojson)
        geoRegionRepository.insert(
            regionKey = regionKey,
            listKey = listKey,
            payload = payload,
            actor = actor,
        )
        return requireRegion(regionKey)
    }

    fun update(
        regionKey: String,
        patch: GeoRegionPatch,
        expectedVersionNo: Long,
        actor: String,
    ): GeoRegionRow {
        val existing = requireRegion(regionKey)
        patch.parentKey?.let { validateParent(existing.listKey, it) }
        patch.geojson?.let { geometryValidator.validate(existing.regionType.name, it) }
        val updated =
            GeoRegionTable.update({
                (GeoRegionTable.regionKey eq regionKey) and (GeoRegionTable.versionNo eq expectedVersionNo)
            }) {
                patch.name?.let { n -> it[GeoRegionTable.name] = n }
                it[GeoRegionTable.adminCode] = patch.adminCode
                it[GeoRegionTable.parentKey] = patch.parentKey
                it[GeoRegionTable.geojson] = patch.geojson
                it[GeoRegionTable.radiusMeter] = patch.radiusMeter
                patch.priority?.let { p -> it[GeoRegionTable.priority] = p }
                patch.status?.let { s -> it[GeoRegionTable.status] = s }
                it[GeoRegionTable.effectiveFrom] = patch.effectiveFrom
                it[GeoRegionTable.effectiveTo] = patch.effectiveTo
                it[versionNo] = expectedVersionNo + 1
                it.stampUpdated(GeoRegionTable, actor)
            }
        if (updated == 0) throw KortexException(ErrorCodes.VERSION_CONFLICT, "geo-region 版本冲突：$regionKey")
        return requireRegion(regionKey)
    }

    fun delete(regionKey: String) {
        val existing = requireRegion(regionKey)
        if (regionOrgMappingRepository.findByRegion(regionKey).isNotEmpty()) {
            throw KortexException(DispatchErrorCodes.GEO_REGION_DELETE_BLOCKED, "区域仍被映射引用")
        }
        if (geoRegionRepository.findByParent(existing.listKey, regionKey).isNotEmpty()) {
            throw KortexException(DispatchErrorCodes.GEO_REGION_DELETE_BLOCKED, "区域仍有子区域")
        }
        GeoRegionTable.deleteWhere { GeoRegionTable.regionKey eq regionKey }
    }

    @Transactional(readOnly = true)
    fun get(regionKey: String): GeoRegionRow = requireRegion(regionKey)

    @Transactional(readOnly = true)
    fun page(
        listKey: String?,
        regionType: String?,
        status: String?,
        page: Int,
        size: Int,
    ): Pair<List<GeoRegionRow>, Long> = geoRegionRepository.listByPredicate(listKey, regionType, status, page, size)

    /** 列表级类型限定 + ADMIN 区划码必填（§2.3.6） */
    private fun validateAgainstList(
        list: RegionListRow,
        regionType: String,
        adminCode: String?,
    ) {
        val allowed = list.allowedRegionTypes
        if (!allowed.isNullOrEmpty() && regionType !in allowed) {
            throw KortexException(DispatchErrorCodes.GEO_REGION_TYPE_NOT_ALLOWED, "区域类型不在列表允许集：$regionType")
        }
        if (regionType == "ADMIN" && adminCode.isNullOrBlank()) {
            throw KortexException(DispatchErrorCodes.GEO_REGION_ADMIN_CODE_REQUIRED, "ADMIN 型区域区划码必填")
        }
    }

    /** 层级树限同列表内（§2.3.6 42251） */
    private fun validateParent(
        listKey: String,
        parentKey: String?,
    ) {
        if (parentKey == null) return
        val parent =
            geoRegionRepository.findByKey(parentKey)
                ?: throw KortexException(DispatchErrorCodes.GEO_REGION_PARENT_INVALID, "父区域不存在：$parentKey")
        if (parent.listKey != listKey) {
            throw KortexException(DispatchErrorCodes.GEO_REGION_PARENT_INVALID, "层级树限同列表内（parent 跨列表）")
        }
    }

    private fun requireRegion(regionKey: String): GeoRegionRow =
        geoRegionRepository.findByKey(regionKey)
            ?: throw KortexException(DispatchErrorCodes.GEO_REGION_NOT_FOUND, "地理区域不存在：$regionKey")
}

@Service
@Transactional
class RegionOrgMappingService(
    private val regionOrgMappingRepository: RegionOrgMappingRepository,
    private val geoRegionRepository: GeoRegionRepository,
) {
    fun create(
        regionKey: String,
        targetType: String,
        targetKey: String,
        mappingPriority: Int,
        actor: String,
    ): RegionOrgMappingRow {
        if (geoRegionRepository.findByKey(regionKey) == null) {
            throw KortexException(DispatchErrorCodes.GEO_REGION_NOT_FOUND, "区域不存在：$regionKey")
        }
        val duplicate =
            regionOrgMappingRepository.findByRegion(regionKey).any {
                it.targetType.name == targetType && it.targetKey == targetKey
            }
        if (duplicate) {
            throw KortexException(DispatchErrorCodes.REGION_MAPPING_DUPLICATE, "同区域同类型同键映射重复")
        }
        val id = regionOrgMappingRepository.insert(regionKey, targetType, targetKey, mappingPriority, actor)
        return RegionOrgMappingRow(
            id = id,
            regionKey = regionKey,
            targetType = MappingTargetType.valueOf(targetType),
            targetKey = targetKey,
            mappingPriority = mappingPriority,
            versionNo = 0,
        )
    }

    fun delete(id: Long) {
        val deleted = RegionOrgMappingTable.deleteWhere { RegionOrgMappingTable.id eq id }
        if (deleted == 0) throw KortexException(DispatchErrorCodes.REGION_MAPPING_NOT_FOUND, "映射不存在：$id")
    }

    fun update(
        id: Long,
        mappingPriority: Int,
        expectedVersionNo: Long,
        actor: String,
    ) {
        val updated =
            RegionOrgMappingTable.update({
                (RegionOrgMappingTable.id eq id) and (RegionOrgMappingTable.versionNo eq expectedVersionNo)
            }) {
                it[RegionOrgMappingTable.mappingPriority] = mappingPriority
                it[versionNo] = expectedVersionNo + 1
                it.stampUpdated(RegionOrgMappingTable, actor)
            }
        if (updated == 0) throw KortexException(ErrorCodes.VERSION_CONFLICT, "mapping 版本冲突：$id")
    }

    @Transactional(readOnly = true)
    fun page(
        regionKey: String?,
        page: Int,
        size: Int,
    ): Pair<List<RegionOrgMappingRow>, Long> = regionOrgMappingRepository.page(regionKey, page, size)
}
