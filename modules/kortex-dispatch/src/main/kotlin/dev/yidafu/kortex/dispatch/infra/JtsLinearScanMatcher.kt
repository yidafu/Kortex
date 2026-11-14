package dev.yidafu.kortex.dispatch.infra

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.dispatch.api.GeoPoint
import kotlin.math.cos
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.prep.PreparedGeometry
import org.locationtech.jts.geom.prep.PreparedGeometryFactory
import org.springframework.stereotype.Component

/*
 * P1 JTS 线性扫匹配器（geo/infra，§2.4.8⑤ 坐标回落通道）：数百多边形 PreparedGeometry
 * 线性扫 P99<50ms；几何有效性修复 buffer(0)（42258 写路径同款语义——读侧容错）；多命中按
 * priority 高者。索引三件套随规模批 §6-13（届时仅替换本实现内部结构，接口不变）。
 * GeoJSON 解析自持（jts-core 无 geojson 包——Polygon/MultiPolygon/Point 最小解析面）。
 */

/** 坐标扫候选（geo 资产行投影：regionKey 定位 + geojson 承载 + priority 裁决） */
data class GeometryCandidate(
    val regionKey: String,
    val regionType: String,
    val level: String,
    val adminCode: String?,
    val priority: Int,
    val geoJsonText: String,
)

@Component
class JtsLinearScanMatcher {
    private val geometryFactory = GeometryFactory()

    /** 几何类型解析器表驱动（when-on-String 哈希合成臂不可覆盖——表查找替之） */
    private val geometryParsers: Map<String, (JsonElement) -> Geometry?> =
        mapOf(
            "Polygon" to ::polygonOf,
            "MultiPolygon" to ::multiPolygonOf,
            "Point" to ::pointOf,
        )

    /** 线性扫：全部命中后按 priority 高者取（并列取首现——稳定序） */
    fun firstMatch(
        coordinate: GeoPoint,
        candidates: List<GeometryCandidate>,
    ): GeometryCandidate? {
        val point: Point = geometryFactory.createPoint(Coordinate(coordinate.lon, coordinate.lat))
        return candidates
            .filter { candidate ->
                parseGeometry(candidate.geoJsonText)?.let { geometry -> geometry.intersects(point) } == true
            }.maxByOrNull { it.priority }
    }

    /** GeoJSON → JTS Geometry（Polygon / MultiPolygon / Point；无效几何 buffer(0) 修复——42258 同款） */
    fun parseGeometry(geoJsonText: String): Geometry? =
        runCatching {
            val root = KJson.default.parseToJsonElement(geoJsonText).jsonObject
            val parser = root.typeOf()?.let(geometryParsers::get) ?: return@runCatching null
            val geometry = parser(root["coordinates"] ?: return@runCatching null)
            when {
                geometry == null -> null
                geometry.isValid -> geometry
                else -> geometry.buffer(0.0)
            }
        }.getOrNull()

    /** 圆缓冲判定（CIRCLE_BUFFER：中心点 + radius_meter；经纬度近似米距——GCJ02 小范围容差足够） */
    fun withinCircle(
        coordinate: GeoPoint,
        centerLon: Double,
        centerLat: Double,
        radiusMeter: Double,
    ): Boolean {
        val dx = (coordinate.lon - centerLon) * 111_320.0 * cos(Math.toRadians(coordinate.lat))
        val dy = (coordinate.lat - centerLat) * 110_540.0
        return (dx * dx + dy * dy) <= radiusMeter * radiusMeter
    }

    /** 预构建几何（PreparedGeometry 加速 contains——批量候选预处理） */
    fun prepare(geometry: Geometry): PreparedGeometry = PreparedGeometryFactory.prepare(geometry)

    // ------------------------------------------------------------------ GeoJSON 最小解析面

    private fun JsonObject.typeOf(): String? = (this["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun ringOf(element: JsonElement): List<Coordinate> =
        element.jsonArray.mapNotNull { coord ->
            val pair = coord.jsonArray
            if (pair.size < 2) {
                null
            } else {
                val lon = (pair[0] as? JsonPrimitive)?.doubleOrNull
                val lat = (pair[1] as? JsonPrimitive)?.doubleOrNull
                if (lon != null && lat != null) Coordinate(lon, lat) else null
            }
        }

    private fun polygonOf(coordinates: JsonElement): Polygon? {
        val rings = coordinates.jsonArray.mapNotNull { ring -> ringOf(ring).takeIf { it.size >= 4 } }
        val shell = rings.firstOrNull() ?: return null
        val holes = rings.drop(1).map { ring -> geometryFactory.createLinearRing(ring.toTypedArray()) }
        return geometryFactory.createPolygon(
            geometryFactory.createLinearRing(shell.toTypedArray()),
            holes.toTypedArray(),
        )
    }

    private fun multiPolygonOf(coordinates: JsonElement): Geometry? {
        val polygons: List<Geometry> = coordinates.jsonArray.mapNotNull { polygonOf(it) }
        return polygons.reduceOrNull { acc, geometry -> acc.union(geometry) }
    }

    private fun pointOf(coordinates: JsonElement): Point? {
        val pair = coordinates.jsonArray
        if (pair.size < 2) return null
        val lon = (pair[0] as? JsonPrimitive)?.doubleOrNull ?: return null
        val lat = (pair[1] as? JsonPrimitive)?.doubleOrNull ?: return null
        return geometryFactory.createPoint(Coordinate(lon, lat))
    }
}
