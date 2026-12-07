package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatchOutcome
import dev.yidafu.kortex.dispatch.api.isWorkOrderFamily
import dev.yidafu.kortex.dispatch.decision.core.DecisionLogger
import dev.yidafu.kortex.dispatch.decision.domain.table.FallbackReason
import dev.yidafu.kortex.dispatch.geo.core.GeoMatcher
import org.springframework.stereotype.Component

/*
 * 六阶段编排（§2.4.6 runInternal——步 2–8 worker 段；§6-11 阶段组件显式注入）：
 * ① RuleResolver（含绑定空 → ② AssigneeResolver 分支同汇）→ ④ geo → ③ 安全网 → ⑤ 兜底链
 * （先于多人策略——实码执行序注记）→ ④ 多人策略。全程 try/catch 收口（PRD 硬约束 3）。
 * ⑥ 命令线程收口（写回 + 决策日志 + 画像）独立 [OutcomeApplier]——worker 段与命令段组件分层。
 */

@Component
class DispatchPipeline(
    private val ruleResolver: RuleResolver,
    private val geoMatcher: GeoMatcher,
    private val activeSafetyNet: ActiveSafetyNet,
    private val fallbackChain: FallbackChain,
    private val multiPersonStrategy: MultiPersonStrategy,
    private val outcomeApplier: OutcomeApplier,
) {
    /** worker 段（VT 提交体；总预算由 DispatchFacade 命令线程钳制） */
    fun runInternal(ctx: DispatchContext): PipelineResult {
        val startedAt = System.nanoTime()
        val resolution = ruleResolver.resolve(ctx) // 步 3① + 5②（绑定空分支内汇）
        val geo = geoStage(ctx) // 步 4：coordinate 非空才走；null = 静默跳过
        val kept = activeSafetyNet.apply(resolution.keys) // 步 6③：不可 off
        // 步 7⑤（先于多人策略）：作者声明序优先，空声明 = 内置固定序
        val afterFallback = fallbackChain.ensure(ctx, kept, geo, ctx.trigger.fallbackChain)
        val (finalKeys, strategyName) =
            multiPersonStrategy.select(
                // 步 8④：RR 计数独立短事务；ROSTER_DUTY 参与过 → 缺省 DUTY_SEQUENCE
                ctx = ctx,
                keys = afterFallback.keys,
                resolvedStrategy = null,
                // 办理人回落保留诊断链，但不从失败的规则分支推断策略。
                rosterDutyParticipated =
                    resolution.hitRules.isNotEmpty() &&
                        resolution.hitChain.any { trace ->
                            trace.steps.any { it.dispatcher == BuiltinDispatcherKeys.ROSTER_DUTY }
                        },
            )
        return outcomeApplier.profiledResult(
            StageOutcome(
                resolution = resolution,
                kept = kept,
                afterFallback = afterFallback,
                finalKeys = finalKeys,
                strategyName = strategyName,
                durationMs = (System.nanoTime() - startedAt) / 1_000_000,
            ),
        )
    }

    /** ⑥ 命令线程收口（dryRun 三断言 + R11 工单族分流 + 决策日志照写） */
    fun applyOutcome(
        ctx: DispatchContext,
        result: PipelineResult,
    ): DispatchOutcome = outcomeApplier.applyOutcome(ctx, result)

    /** geo 阶段（步 4：匹配 + 祖先链；ancestorChain 恒 readOnly 短事务在 matcher 内） */
    private fun geoStage(ctx: DispatchContext): GeoStageResult {
        val matched = geoMatcher.match(null, ctx.coordinate, null) ?: return GeoStageResult.EMPTY
        ctx.matchedRegionKey = matched.regionKey
        ctx.matchedRegionLevel = matched.level
        val chain = geoMatcher.ancestorChain(matched.regionKey).map { it.regionKey }
        return GeoStageResult(matched, chain)
    }
}

/** worker 段尾产物（多人策略收敛后各阶段面打包——收口件单参消费） */
data class StageOutcome(
    val resolution: BindingResolution,
    val kept: SafetyNetResult,
    val afterFallback: FallbackResult,
    val finalKeys: List<dev.yidafu.kortex.dispatch.api.ScoredTarget>,
    val strategyName: String,
    val durationMs: Long,
)

/** ⑥ 命令线程收口件（写回 ⑥a + 决策日志 ⑥b + 候选画像——§2.4.1 步 9–11） */
@Component
class OutcomeApplier(
    private val outcomeWriter: OutcomeWriter,
    private val decisionLogger: DecisionLogger,
    private val guard: DispatchGuard,
) {
    /** worker 段尾：多人策略产物 → PipelineResult（画像投影 + writeBack 占位） */
    fun profiledResult(stage: StageOutcome): PipelineResult =
        PipelineResult(
            finalKeys = stage.finalKeys,
            resolution = stage.resolution,
            safetyTrace = stage.kept.trace,
            fallback = stage.afterFallback,
            strategyType = "RULE", // K2 起步恒 RULE（§2.4.1 步 2：三级解析链语义保留）
            multiPersonStrategy = stage.strategyName,
            candidatesProfile = guard.profileOf(stage.finalKeys),
            writeBack = null, // ⑥a 由 applyOutcome 装配（dryRun 预案同源）
            durationMs = stage.durationMs,
        )

    fun applyOutcome(
        ctx: DispatchContext,
        result: PipelineResult,
    ): DispatchOutcome {
        if (ctx.trigger.dryRun) {
            // 沙箱隔离：跳写回/落库/入箱（三断言 §5.1 D4）——writeBack 出预案不执行
            val plan = outcomeWriter.writeBack(ctx, result)
            return result.toOutcome(decisionId = null, ctx = ctx).copy(writeBack = plan)
        }
        val writeBack =
            if (ctx.trigger.candidateOnly || ctx.trigger.triggerType.isWorkOrderFamily()) {
                // 候选直取（任务族内核 AssignmentPort 路径——候选由调用方落 kx_flow_task）/ 工单族
                // ⑥a 任务写回均不发生（§2.4.1 R11 段）；决策行照写
                null
            } else {
                outcomeWriter.writeBack(ctx, result)
            }
        val withWriteBack =
            result.copy(
                writeBack = writeBack,
                // 写回失败注记上浮决策行 fallback_reason（任务空候选进「未分配」——⑥a 不阻塞主链）
                fallback =
                    if (!writeBack?.failures.isNullOrEmpty()) {
                        result.fallback.copy(reason = FallbackReason.WRITE_BACK_FAILED.name)
                    } else {
                        result.fallback
                    },
            )
        val decisionId = decisionLogger.append(ctx, withWriteBack) // ⑥b：REQUIRES_NEW 独立短事务
        return withWriteBack.toOutcome(decisionId, ctx)
    }
}
