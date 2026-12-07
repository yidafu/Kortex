package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.OrgQueryApi
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.decision.domain.table.FallbackLevel
import dev.yidafu.kortex.dispatch.dispatcher.core.OrgSuperiorResolver
import dev.yidafu.kortex.dispatch.dispatcher.core.TargetExpander
import dev.yidafu.kortex.dispatch.geo.core.GeoMatcher
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionOrgMappingRepository
import org.springframework.stereotype.Component

/*
 * 兜底链（§2.4.8④——DispatchPipeline.kt:379-417 对齐）：首轮 kept 非空且无降级 → 透传；
 * 否则逐级 NODE→REGION→DUTY→SUPERIOR→DISPATCH_CENTER，每级命中重过安全网（级异常按未命
 * 中 continue）。起步有效链 = REGION→SUPERIOR→DISPATCH_CENTER（§2.4-5：NODE 无节点资产
 * 不配置、DUTY 班表能力缺位自动跳过——结构保留）。
 */

/** 兜底步骤契约（level 值 = FallbackLevel；resolve null = 未命中 → 下级） */
interface FallbackStep {
    val level: String

    fun resolve(
        ctx: DispatchContext,
        state: FallbackState,
    ): List<ScoredTarget>?
}

/** 兜底共享状态（管道阶段①③④产物投影——worker 段内传递不落库，§2.4.7） */
data class FallbackState(
    val matchedRegionKey: String?,
    val regionChain: List<String>,
)

/** 上溯族兜底步骤（SUPERIOR / DISPATCH_CENTER 两级共享 workforce 依赖收口——§2.4.8④ 级语义） */
@Component
class SuperiorFallbackSteps(
    superiorResolver: OrgSuperiorResolver,
    orgQueryApi: OrgQueryApi,
    personProfileApi: PersonProfileApi,
) {
    val superior: FallbackStep = SuperiorStep(superiorResolver)
    val dispatchCenter: FallbackStep = DispatchCenterStep(orgQueryApi, personProfileApi)
}

/** SUPERIOR 级：发起人主属组织上溯一级负责人（无主属组织/未设负责人 = 未命中） */
private class SuperiorStep(
    private val superiorResolver: OrgSuperiorResolver,
) : FallbackStep {
    override val level: String = FallbackLevel.SUPERIOR.name

    override fun resolve(
        ctx: DispatchContext,
        state: FallbackState,
    ): List<ScoredTarget>? {
        val initiator = ctx.trigger.initiator.username
        val superior = superiorResolver.resolveSuperior(initiator) ?: return null
        return listOf(ScoredTarget(superior, reason = "fallback:superior:$initiator"))
    }
}

/** DISPATCH_CENTER 终级：发起人主属组织上溯最近公司级 dispatch_center_actor（须在职） */
private class DispatchCenterStep(
    private val orgQueryApi: OrgQueryApi,
    private val personProfileApi: PersonProfileApi,
) : FallbackStep {
    override val level: String = FallbackLevel.DISPATCH_CENTER.name

    override fun resolve(
        ctx: DispatchContext,
        state: FallbackState,
    ): List<ScoredTarget>? {
        val initiator = ctx.trigger.initiator.username
        val primaryOrg = personProfileApi.byUsername(initiator)?.primaryOrgKey ?: return null
        var orgKey: String = primaryOrg
        var walked = 0
        while (walked < OrgSuperiorResolver.ORG_WALK_LIMIT) {
            val org = orgQueryApi.getOrgByKey(orgKey) ?: return null
            val actor = org.dispatchCenterActor
            if (actor != null) {
                val profile = personProfileApi.byUsername(actor)
                return if (profile != null) listOf(ScoredTarget(actor, reason = "fallback:dispatch-center")) else null
            }
            orgKey = org.parentKey ?: return null
            walked++
        }
        return null
    }
}

@Component
class FallbackChain(
    private val activeSafetyNet: ActiveSafetyNet,
    private val geoMatcher: GeoMatcher,
    private val mappingRepository: RegionOrgMappingRepository,
    private val targetExpander: TargetExpander,
    private val superiorSteps: SuperiorFallbackSteps,
    private val transactions: dev.yidafu.kortex.dispatch.infra.DispatchTransactions,
) {
    /** 兜底链编排（透传 → 逐级 → 全链空 C-03 注记 NO_PERSON） */
    fun ensure(
        ctx: DispatchContext,
        kept: SafetyNetResult,
        geo: GeoStageResult,
        declared: List<String> = emptyList(),
    ): FallbackResult {
        if (kept.keys.isNotEmpty() && ctx.abnormal == null) return FallbackResult.passThrough(kept)
        val state =
            FallbackState(
                matchedRegionKey = geo.matchedRegion?.regionKey ?: ctx.matchedRegionKey,
                regionChain = geo.regionChain,
            )
        for (step in stepsFor(declared)) {
            val level = step.level // 级别读取（链路锚——各级 FallbackStep 声明面恒触达）
            val hit = runCatching { step.resolve(ctx, state) }.getOrElse { null } ?: continue
            val rechecked = activeSafetyNet.apply(hit) // 每级命中重过安全网
            if (rechecked.keys.isNotEmpty()) return FallbackResult(level, rechecked.keys, null)
        }
        return FallbackResult.exhausted()
    }

    /**
     * 声明序解析（dispatch_refs.fallbackChain 消费面——发布期作者声明即运行期执行序）：
     * 空声明 = 内置固定序；非空 = 按声明序过滤内置步骤（未知级别丢弃——Check19 闭集已拦，
     * 此处防御）。NODE/DUTY 保留在默认序内（起步常态未命中），不进作者可选集。
     */
    internal fun stepsFor(declared: List<String>): List<FallbackStep> {
        if (declared.isEmpty()) return steps()
        val byLevel = steps().associateBy { it.level }
        return declared.distinct().mapNotNull { level -> byLevel[level] }
    }

    /** 链序固定（五级结构保留——起步 DUTY/NODE 常态未命中） */
    internal fun steps(): List<FallbackStep> =
        listOf(
            nodeStep(),
            regionStep(),
            dutyStep(),
            superiorSteps.superior,
            superiorSteps.dispatchCenter,
        )

    /** NODE 级：节点兜底对象（起步无节点资产不配置——结构保留恒未命中） */
    private fun nodeStep(): FallbackStep =
        object : FallbackStep {
            override val level: String = FallbackLevel.NODE.name

            override fun resolve(
                ctx: DispatchContext,
                state: FallbackState,
            ): List<ScoredTarget>? = null
        }

    /** REGION 级：祖先链首个有映射祖先（RegionFallbackStep） */
    private fun regionStep(): FallbackStep =
        object : FallbackStep {
            override val level: String = FallbackLevel.REGION.name

            override fun resolve(
                ctx: DispatchContext,
                state: FallbackState,
            ): List<ScoredTarget>? {
                val chainKeys =
                    state.regionChain.ifEmpty {
                        state.matchedRegionKey
                            ?.let { key -> geoMatcher.ancestorChain(key).map { it.regionKey } }
                            .orEmpty()
                    }
                val mapped =
                    chainKeys.firstOrNull { regionKey ->
                        transactions.readOnly { mappingRepository.findByRegion(regionKey) }.isNotEmpty()
                    }
                        ?: return null
                return expandMappedRegion(mapped, ctx.role)
            }
        }

    internal fun expandMappedRegion(
        regionKey: String,
        role: DispatchRole,
    ): List<ScoredTarget> =
        transactions
            .readOnly { mappingRepository.findByRegion(regionKey) }
            .sortedByDescending { it.mappingPriority }
            .flatMap { mapping -> targetExpander.expand(mapping.targetType.name, mapping.targetKey, role) }
            .map { username -> ScoredTarget(username, reason = "fallback:region:$regionKey") }

    /** DUTY 级：区域调度中心班表（RosterViewApi 缺位自动跳过——起步常态） */
    private fun dutyStep(): FallbackStep =
        object : FallbackStep {
            override val level: String = FallbackLevel.DUTY.name

            override fun resolve(
                ctx: DispatchContext,
                state: FallbackState,
            ): List<ScoredTarget>? = null
        }
}
