package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.DispatcherConfigSchemas
import dev.yidafu.kortex.dispatch.api.DispatcherKeyCatalogs
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.RuleInputDataType
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import dev.yidafu.kortex.dispatch.geo.core.GeoMatcher
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionOrgMappingRepository
import dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow
import dev.yidafu.kortex.dispatch.infra.DispatchTransactions
import kotlinx.serialization.json.JsonObject
import org.springframework.stereotype.Component

/*
 * REGION_MAPPING 分派器（RegionMappingDispatcher.kt:14-169 对齐）：直配 regionKey
 * 跳匹配；否则 region_code 优先 matchByAdminCode、未命中回落坐标匹配（U4-6）→ 命中区域映射
 * 目标展开（角色分工）。收窄 = 匹配区划码 → 保留可服务区域 covers（相等或前缀层级包含，
 * 裁决 R1）者——serviceRegionKeys 经 region_key→admin_code 换算；未配置可服务区域 = 不受限。
 * 无匹配区域（无码无坐标）= candidates 原样 + 注记；映射无行 = 空结果进组合。
 */

@Component
class RegionMappingDispatcher(
    private val geoMatcher: GeoMatcher,
    private val mappingRepository: RegionOrgMappingRepository,
    private val targetExpander: TargetExpander,
    private val personProfileApi: PersonProfileApi,
    private val transactions: DispatchTransactions,
) : AbstractAtomicDispatcher() {
    override val typeKey: String = BuiltinDispatcherKeys.REGION_MAPPING
    override val title: String = "区域映射圈人"
    override val supportedOps: Set<StepOp> = setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT)
    override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER, DispatchRole.REVIEWER, DispatchRole.CC)
    override val inputSchema: List<VarDecl> =
        listOf(
            VarDecl("regionCode", "区划码", RuleInputDataType.REGION, required = false),
        )
    override val configSchema: JsonObject =
        DispatcherConfigSchemas.objectSchema(
            "区域映射圈人",
            mapOf(
                "regionKey" to
                    DispatcherConfigSchemas.keySet("命中区域键（沙箱/诊断直配）", DispatcherKeyCatalogs.REGION, single = true),
                "regionCode" to DispatcherConfigSchemas.text("行政区划码（优先匹配，可映射）"),
                "geoListKeys" to DispatcherConfigSchemas.regionListKeySet("区域列表限定（空 = 全部启用列表）"),
            ),
        )

    /** 命中定位：直配 regionKey（须启用——沙箱/诊断用）→ 区划码 → 坐标（U4-6 序） */
    private fun locate(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): GeoRegionRow? {
        stringConfig(ctx, config, "regionKey")?.let { regionKey ->
            geoMatcher
                .ancestorChain(regionKey)
                .firstOrNull()
                ?.let { return it }
        }
        // 双通道取参已含投影回落（config 直配 → ruleInputs 同名标量）——不另设二次回落
        val adminCode = stringConfig(ctx, config, "regionCode")
        val mergedGeoLists = (ctx.geoListKeys + stringsConfig(ctx, config, "geoListKeys")).distinct().ifEmpty { null }
        return geoMatcher.match(adminCode, ctx.coordinate, mergedGeoLists)?.let { matched ->
            geoMatcher.ancestorChain(matched.regionKey)[0] // 命中区域链首恒在（findByKey 命中即 ≥1）
        }
    }

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
        candidates: List<ScoredTarget>,
        op: StepOp,
    ): List<ScoredTarget> {
        val hit = locate(ctx, config)
        if (hit == null) return candidates.also { ctx.note("region-mapping 无匹配区域——原样") }
        ctx.matchedRegionKey = hit.regionKey
        if (op == StepOp.INTERSECT) return coversNarrow(ctx, candidates, hit)
        val mappings = transactions.readOnly { mappingRepository.findByRegion(hit.regionKey) }
        if (mappings.isEmpty()) return emptyList<ScoredTarget>().also { ctx.note("region-mapping 映射无行——空结果") }
        return mappings
            .sortedByDescending { it.mappingPriority }
            .flatMap { mapping -> targetExpander.expand(mapping.targetType.name, mapping.targetKey, ctx.role) }
            .distinct()
            .map { username -> ScoredTarget(username, reason = "region:${hit.regionKey}") }
    }

    /** covers 收窄：可服务区域 admin_code 相等或前缀层级包含（R1 裁决）；未配置 = 不受限 */
    private fun coversNarrow(
        ctx: DispatchStepContext,
        candidates: List<ScoredTarget>,
        hit: GeoRegionRow,
    ): List<ScoredTarget> {
        val hitCode = hit.adminCode
        if (hitCode == null) return candidates.also { ctx.note("region-mapping 命中无区划码——收窄不受限") }
        return candidates.filter { candidate ->
            val profile = personProfileApi.byUsername(candidate.username) ?: return@filter false
            if (profile.serviceRegionKeys.isEmpty()) return@filter true // 未配置可服务区域 = 不受限
            profile.serviceRegionKeys.any { regionKey ->
                val coversCode =
                    geoMatcher.ancestorChain(regionKey).firstOrNull()?.adminCode
                coversCode != null && (hitCode.startsWith(coversCode) || coversCode.startsWith(hitCode))
            }
        }
    }
}
