package dev.yidafu.kortex.dispatch.geo.core

import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.geo.domain.repository.AdminCodeRegion
import dev.yidafu.kortex.dispatch.geo.domain.repository.GeoRegionRepository
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionListRepository
import dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionType
import dev.yidafu.kortex.dispatch.infra.DispatchTransactions
import dev.yidafu.kortex.dispatch.infra.GeometryCandidate
import dev.yidafu.kortex.dispatch.infra.JtsLinearScanMatcher
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.springframework.stereotype.Component

/*
 * GeoMatcher 默认实现（P0 区划码 + P1 坐标回落同体，§2.4.8⑤）：区划码优先（仅 ADMIN 型，
 * 前缀层级包含，多命中取更长码 = 更具体层级 M4⑤）→ 坐标 JTS 线性扫（geojson 多边形 +
 * CIRCLE_BUFFER 圆判定；多命中 priority 高者）。停用列表其下区域全退（§2.3.6——
 * activeLists 先行过滤）。回源读恒 readOnly 短事务（裸读 Exposed 整单降级教训）。
 */

@Component
class AdminCodeGeoMatcher(
    private val regionListRepository: RegionListRepository,
    private val geoRegionRepository: GeoRegionRepository,
    private val jtsMatcher: JtsLinearScanMatcher,
    private val transactions: DispatchTransactions,
) : GeoMatcher {
    override fun match(
        adminCode: String?,
        coordinate: GeoPoint?,
        geoListKeys: List<String>?,
    ): RegionMatch? =
        if (!adminCode.isNullOrBlank()) {
            matchByAdminCode(adminCode, geoListKeys)
        } else if (coordinate != null) {
            matchByCoordinate(coordinate, geoListKeys)
        } else {
            null
        }

    override fun matchByAdminCode(
        adminCode: String,
        geoListKeys: List<String>?,
    ): RegionMatch? =
        transactions.readOnly {
            val lists = regionListRepository.listEnabled(geoListKeys)
            // 仓层投影保证码非空——显式循环取最长码 = 更具体层级（街道>区县>市；并列取首现稳定序）
            var best: AdminCodeRegion? = null
            for (candidate in geoRegionRepository.listAdminCodeRegions(lists.map { it.listKey })) {
                val prefixHit = adminCode.startsWith(candidate.adminCode)
                if (prefixHit && (best == null || candidate.adminCode.length > best.adminCode.length)) {
                    best = candidate
                }
            }
            best?.region?.toMatch()
        }

    /** 坐标回落（P1）：geojson 多边形/JTS intersects + CIRCLE_BUFFER 圆；多命中 priority 高者 */
    fun matchByCoordinate(
        coordinate: GeoPoint,
        geoListKeys: List<String>?,
    ): RegionMatch? =
        transactions.readOnly {
            val lists = regionListRepository.listEnabled(geoListKeys)
            val listKeys = lists.map { it.listKey }
            val rows = geoRegionRepository.listGeometryRegions(listKeys)
            val polygonal =
                rows.map { region ->
                    GeometryCandidate(
                        regionKey = region.regionKey,
                        regionType = region.regionType.name,
                        level = region.level.name,
                        adminCode = region.adminCode,
                        priority = region.priority,
                        geoJsonText = region.geojson.toString(),
                    )
                }
            jtsMatcher.firstMatch(coordinate, polygonal)?.let { candidate ->
                rows.first { it.regionKey == candidate.regionKey }.toMatch() // 同事务同候选列表——命中键恒在
            } ?: matchCircleBuffer(coordinate, listKeys)
        }

    /** CIRCLE_BUFFER 圆判定（geojson Point 中心 + radius_meter；调用面须在 readOnly 事务内） */
    private fun matchCircleBuffer(
        coordinate: GeoPoint,
        listKeys: List<String>,
    ): RegionMatch? =
        geoRegionRepository
            .listGeometryRegions(listKeys)
            .filter { it.regionType == RegionType.CIRCLE_BUFFER }
            .firstOrNull { region ->
                val center = (region.geojson as? JsonObject)
                val lon = (center?.get("lon") ?: center?.get("longitude") ?: center?.get("coordinates")) as? JsonPrimitive
                val lat = center?.get("lat") ?: center?.get("latitude")
                val lonValue = lon?.doubleOrNull
                val latValue = (lat as? JsonPrimitive)?.doubleOrNull
                val radius = region.radiusMeter?.toDouble()
                lonValue != null &&
                    latValue != null &&
                    radius != null &&
                    jtsMatcher.withinCircle(coordinate, lonValue, latValue, radius)
            }?.toMatch()

    /** 祖先链自细至粗（parent_key 上溯限同列表；恒 readOnly 短事务——§2.4.1 步 4 注记） */
    override fun ancestorChain(regionKey: String): List<GeoRegionRow> =
        transactions.readOnly {
            val start = geoRegionRepository.findByKey(regionKey) ?: return@readOnly emptyList()
            buildAncestorChain(start)
        }

    /** 逐级上溯（单出口收口——跨列表/缺父即止：层级树限同列表内 §2.3.6） */
    private fun buildAncestorChain(start: GeoRegionRow): List<GeoRegionRow> {
        val chain = mutableListOf(start)
        var current = start
        var walked = 0
        var ascending = true
        while (ascending && walked < CHAIN_WALK_LIMIT) {
            val next =
                current.parentKey
                    ?.let { parentKey -> geoRegionRepository.findByKey(parentKey) }
                    ?.takeIf { parent -> parent.listKey == start.listKey }
            if (next == null) {
                ascending = false
            } else {
                chain += next
                current = next
                walked++
            }
        }
        return chain
    }

    override fun nearestAncestorOfType(
        regionKey: String,
        regionType: String,
    ): GeoRegionRow? = ancestorChain(regionKey).firstOrNull { it.regionType.name == regionType }

    private fun GeoRegionRow.toMatch(): RegionMatch =
        RegionMatch(
            regionKey = regionKey,
            listKey = listKey,
            regionType = regionType.name,
            level = level.name,
            adminCode = adminCode,
            priority = priority,
        )

    companion object {
        const val CHAIN_WALK_LIMIT = 32
    }
}
