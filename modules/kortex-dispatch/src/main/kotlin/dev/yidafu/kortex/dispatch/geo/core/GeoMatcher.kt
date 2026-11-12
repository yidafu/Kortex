package dev.yidafu.kortex.dispatch.geo.core

import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow

/*
 * geo 匹配入口（分派域核心设计 §2.4.8⑤）：区划码优先（U4-6，仅 ADMIN 型参与——前缀层级
 * 包含街道>区县>市，多命中取更具体层级 M4⑤）→ 坐标回落（P1 JTS PreparedGeometry 线性扫）；
 * 无码无坐标 = null（地理维静默跳过，五路降级 null 不阻塞）。ancestorChain 恒入只读短事务
 * （裸读 Exposed 抛 No transaction 整单降级——原仓评审修复批 B 教训）。
 */

/** geo 命中产物（matched_region_key/level 落决策行；GRID 派生 poolKey 锚） */
data class RegionMatch(
    val regionKey: String,
    val listKey: String,
    val regionType: String,
    val level: String,
    val adminCode: String?,
    val priority: Int,
)

interface GeoMatcher {
    /** 匹配主入口：adminCode 优先（P0）→ coordinate 回落（P1）；双空 = null 静默跳过 */
    fun match(
        adminCode: String?,
        coordinate: GeoPoint?,
        geoListKeys: List<String>?,
    ): RegionMatch?

    /** 区划码比对（P0——仅 ADMIN 型；前缀层级包含，多命中取更长码 = 更具体层级） */
    fun matchByAdminCode(
        adminCode: String,
        geoListKeys: List<String>?,
    ): RegionMatch?

    /** 祖先链（自细至粗 region_key 序——REGION 级兜底「首个有映射祖先」与 GRID 片区上溯消费） */
    fun ancestorChain(regionKey: String): List<GeoRegionRow>

    /** 沿 parent_key 最近指定类型祖先（GRID DISTRICT_CREW 片区上溯，§2.4.8⑥） */
    fun nearestAncestorOfType(
        regionKey: String,
        regionType: String,
    ): GeoRegionRow?
}
