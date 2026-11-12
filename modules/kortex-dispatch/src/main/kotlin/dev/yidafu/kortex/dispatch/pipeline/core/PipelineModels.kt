package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.api.AbnormalMark
import dev.yidafu.kortex.dispatch.api.DispatchOutcome
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.WriteBackSnapshot
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow
import dev.yidafu.kortex.dispatch.decision.domain.table.CandidateProfile
import dev.yidafu.kortex.dispatch.decision.domain.table.FallbackLevel
import dev.yidafu.kortex.dispatch.decision.domain.table.FallbackReason
import dev.yidafu.kortex.dispatch.decision.domain.table.FilterStepTrace
import dev.yidafu.kortex.dispatch.decision.domain.table.RuleHitTrace
import dev.yidafu.kortex.dispatch.decision.domain.table.StepHitTrace
import dev.yidafu.kortex.dispatch.geo.core.RegionMatch
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant

/*
 * 管道值对象族（§2.4.5 PipelineModels——就近 Models 不独立成层）：上下文/结果/绑定解析/
 * geo 阶段产物/兜底状态。管道段组件全部无状态（每触发新建 DispatchContext，域内无可变
 * 共享态——线程安全可并发复用）。
 */

/** 绑定集组合方式（combine 两级复用——步骤级与绑定集级同算法，§2.4.8②） */
enum class CombineMode { CASCADE, UNION, INTERSECT }

/** 管道执行上下文（组装步 0 产物 + worker 段只读） */
class DispatchContext(
    val trigger: DispatchTrigger,
    val coordinate: GeoPoint?,
    /** 分派时刻（触发 dispatchTime 缺省当前；沙箱虚拟时刻覆盖） */
    val dispatchTime: Instant,
) {
    val role: DispatchRole get() = trigger.role
    val traceId: String? = null // 信封 traceId 透传面（HTTP 入口装配时回填）

    /** 决策留痕收集面（分派器 notes 聚合——PipelineResult 进程内携带） */
    val notes: MutableList<String> = mutableListOf()

    /** 地理命中（geo 阶段或 GRID 步骤记录——matched_region_key 决策行锚） */
    var matchedRegionKey: String? = null
    var matchedRegionLevel: String? = null

    /** 命中 GRID 步骤 mode（poolKey 派生分支，进程内携带不落列） */
    var gridMode: String? = null

    /** 降级标记（DispatchGuard 产出——兜底链透传判定消费） */
    var abnormal: AbnormalMark? = null

    fun note(text: String) {
        notes += text
    }

    companion object {
        fun of(trigger: DispatchTrigger): DispatchContext =
            DispatchContext(
                trigger = trigger,
                coordinate = trigger.coordinate,
                dispatchTime =
                    trigger.dispatchTime
                        ?: Instant.fromEpochMilliseconds(OffsetDateTime.now(ZoneOffset.UTC).toInstant().toEpochMilli()),
            )
    }
}

/** 步骤管道产物（executeStepPipe 输出——累计集 + 逐步骤留痕） */
data class StepPipeResult(
    val acc: List<ScoredTarget>,
    val hitTrace: List<StepHitTrace>,
)

/** 绑定解析产物（步 3① 输出：绑定集 combine 后候选 + 两层命中链 + 组合方式留痕） */
data class BindingResolution(
    val keys: List<ScoredTarget>,
    val hitChain: List<RuleHitTrace>,
    val combineMode: CombineMode?,
    /** 命中规则集（级联 = 首个非空条；并集/交集 = 全部参与条） */
    val hitRules: List<DispatchRuleRow>,
)

/** geo 阶段产物（步 4：匹配命中 + 祖先链；无码无坐标 = null 静默跳过） */
data class GeoStageResult(
    val matchedRegion: RegionMatch?,
    val regionChain: List<String>,
) {
    companion object {
        val EMPTY = GeoStageResult(null, emptyList())
    }
}

/** 兜底链产物（步 7⑤：命中级别 + 安全网复检后候选；全链空 = DISPATCH_CENTER/NO_PERSON） */
data class FallbackResult(
    val level: String?,
    val keys: List<ScoredTarget>,
    val reason: String?,
) {
    companion object {
        fun passThrough(kept: SafetyNetResult): FallbackResult = FallbackResult(null, kept.keys, null)

        fun exhausted(): FallbackResult =
            FallbackResult(
                level = FallbackLevel.DISPATCH_CENTER.name,
                keys = emptyList(),
                reason = FallbackReason.NO_PERSON.name,
            )
    }
}

/** 管道总产物（worker 段输出——applyOutcome 消费组装 DispatchOutcome/决策行） */
data class PipelineResult(
    val finalKeys: List<ScoredTarget>,
    val resolution: BindingResolution,
    val safetyTrace: FilterStepTrace,
    val fallback: FallbackResult,
    val strategyType: String,
    val multiPersonStrategy: String?,
    val candidatesProfile: List<CandidateProfile>,
    val writeBack: WriteBackSnapshot?,
    val durationMs: Long,
    val assigneeIfAssigned: String? = null,
) {
    fun toOutcome(
        decisionId: Long?,
        ctx: DispatchContext,
    ): DispatchOutcome =
        DispatchOutcome(
            decisionId = decisionId,
            candidates = finalKeys,
            strategyType = strategyType,
            fallbackLevel = fallback.level,
            fallbackReason = fallback.reason,
            abnormal = ctx.abnormal,
            writeBack = writeBack,
            durationMs = durationMs,
            matchedRegionKey = ctx.matchedRegionKey,
            gridMode = ctx.gridMode,
        )
}
