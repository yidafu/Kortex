package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.DispatcherConfigSchemas
import dev.yidafu.kortex.dispatch.api.DispatcherKeyCatalogs
import dev.yidafu.kortex.dispatch.api.RuleInputDataType
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import dev.yidafu.kortex.dispatch.geo.core.GeoMatcher
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionOrgMappingRepository
import dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionOrgMappingRow
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionType
import kotlinx.serialization.json.JsonObject
import org.springframework.stereotype.Component

/*
 * GRID 网格分派器（Kortex2 原生第 12 类，2026-11-07 用户指令——分派域核心设计 §2.4.4/§2.4.8⑥
 * 即权威，无原仓行为基线）：直配 regionKey（须 GRID 型——发布校验 + 运行期注记）跳匹配；
 * 否则区划码优先、坐标回落（geoListKeys 匹配域限定一次到位 D22）→ 命中区域须 GRID 型
 * （命中片区 = 网格覆盖缺口，视为未命中 + 注记——不静默降级到片区映射）。GRID_MEMBER
 * （缺省）= 命中网格映射目标展开；DISTRICT_CREW = 沿 parent_key 最近 JURISDICTION 祖先 →
 * 片区 CREW 映射展开（与 GRID_MEMBER 同一定位点——两类工单地理判定一致）。收窄同
 * REGION_MAPPING covers；无坐标无区划码 = candidates 原样 + 注记；网格调整零改规则
 * （区域资产改即时生效）；抢修/常规分流归规则条件不进本分派器（§2.4.4）。
 */

@Component
class GridDispatcher(
    private val geoMatcher: GeoMatcher,
    private val mappingRepository: RegionOrgMappingRepository,
    private val targetExpander: TargetExpander,
    private val transactions: dev.yidafu.kortex.dispatch.infra.DispatchTransactions,
) : AbstractAtomicDispatcher() {
    override val typeKey: String = BuiltinDispatcherKeys.GRID
    override val title: String = "网格派单"
    override val supportedOps: Set<StepOp> = setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT)
    override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER, DispatchRole.REVIEWER, DispatchRole.CC)
    override val inputSchema: List<VarDecl> =
        listOf(
            VarDecl("regionCode", "区划码直配通道", RuleInputDataType.REGION, required = false),
        )
    override val configSchema: JsonObject =
        DispatcherConfigSchemas.objectSchema(
            "网格派单",
            mapOf(
                "mode" to
                    DispatcherConfigSchemas.modeEnum(
                        "网格模式（DISTRICT_CREW 上溯片区派抢修班组）",
                        listOf("GRID_MEMBER", "DISTRICT_CREW"),
                    ),
                "regionKey" to
                    DispatcherConfigSchemas.keySet("命中网格键（沙箱/诊断直配）", DispatcherKeyCatalogs.REGION, single = true),
                "regionCode" to DispatcherConfigSchemas.text("行政区划码（优先匹配，可映射）"),
                "geoListKeys" to DispatcherConfigSchemas.regionListKeySet("区域列表限定（空 = 全部启用列表）"),
            ),
        )

    /** 网格模式（config.mode 缺省 GRID_MEMBER） */
    internal fun modeOf(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): GridMode {
        val raw = stringConfig(ctx, config, "mode")?.uppercase() ?: GridMode.GRID_MEMBER.name
        return if (raw == GridMode.DISTRICT_CREW.name) GridMode.DISTRICT_CREW else GridMode.GRID_MEMBER
    }

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
        candidates: List<ScoredTarget>,
        op: StepOp,
    ): List<ScoredTarget> {
        val hit = locateGrid(ctx, config)
        if (hit == null) return candidates.also { ctx.note("grid 无坐标无区划码/未命中——原样") }
        if (hit.regionType != RegionType.GRID) {
            return candidates.also { ctx.note("grid 命中片区 = 网格覆盖缺口，视为未命中——原样") }
        }
        ctx.matchedRegionKey = hit.regionKey
        val mode = modeOf(ctx, config)
        ctx.gridMode = mode.name
        if (op == StepOp.INTERSECT) return candidates // covers 收窄随 REGION_MAPPING 形态承载（网格步骤常规单为生成型）
        return when (mode) {
            GridMode.GRID_MEMBER -> {
                val mappings = transactions.readOnly { mappingRepository.findByRegion(hit.regionKey) }
                if (mappings.isEmpty()) {
                    emptyList<ScoredTarget>().also { ctx.note("grid 命中网格无映射——空结果进兜底") }
                } else {
                    expand(mappings.sortedByDescending { it.mappingPriority }, ctx, "grid:${hit.regionKey}")
                }
            }

            GridMode.DISTRICT_CREW -> {
                val district: GeoRegionRow =
                    geoMatcher.nearestAncestorOfType(hit.regionKey, RegionType.JURISDICTION.name)
                        ?: return emptyList<ScoredTarget>().also { ctx.note("grid 上溯无片区——空结果进兜底") }
                val crews =
                    transactions.readOnly { mappingRepository.findByRegion(district.regionKey) }.filter { it.targetType.name == "CREW" }
                if (crews.isEmpty()) {
                    emptyList<ScoredTarget>().also { ctx.note("grid 片区无 CREW 映射——空结果进兜底") }
                } else {
                    expand(crews.sortedByDescending { it.mappingPriority }, ctx, "grid-crew:${district.regionKey}")
                }
            }
        }
    }

    /** 网格定位：直配 regionKey（须 GRID 型）→ 区划码 → 坐标（geoListKeys 限定域） */
    private fun locateGrid(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): GeoRegionRow? {
        stringConfig(ctx, config, "regionKey")?.let { regionKey ->
            val direct = geoMatcher.ancestorChain(regionKey).firstOrNull() // 缺行键 = 链空回落后续通道
            if (direct != null) {
                if (direct.regionType != RegionType.GRID) ctx.note("grid 直配 regionKey 非 GRID 型——发布校验 42253 拦截面")
                return direct
            }
        }
        val mergedGeoLists = (ctx.geoListKeys + stringsConfig(ctx, config, "geoListKeys")).distinct().ifEmpty { null }
        val adminCode = stringConfig(ctx, config, "regionCode")
        val matched = geoMatcher.match(adminCode, ctx.coordinate, mergedGeoLists) ?: return null
        return geoMatcher.ancestorChain(matched.regionKey)[0] // 命中即链首恒在
    }

    /** 映射目标展开（成员 = 处置人 + 负责人 = 主管，TargetExpander 角色分工） */
    private fun expand(
        mappings: List<RegionOrgMappingRow>,
        ctx: DispatchStepContext,
        reason: String,
    ): List<ScoredTarget> =
        mappings
            .flatMap { mapping -> targetExpander.expand(mapping.targetType.name, mapping.targetKey, ctx.role) }
            .distinct()
            .map { username -> ScoredTarget(username, reason = reason) }

    /** 网格模式（poolKey 派生分支键，§2.4.8⑦） */
    enum class GridMode { GRID_MEMBER, DISTRICT_CREW }
}
