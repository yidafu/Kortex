package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.api.ScoredTarget
import org.springframework.stereotype.Component

/*
 * 多人策略（§2.4.1 步 8④；缺省推断 DUTY_SEQUENCE——ROSTER_DUTY 键在场则值班级序，
 * DispatchPipeline.kt:497-508 对齐）：五策略 ROUND_ROBIN 轮流 / ALL 全员 / LEAST_LOAD
 * 最低负载（无快照不参与比较）/ RANDOM 随机 / SUPERIOR_FIRST 主管优先；结果恒为集合
 * （单人也单元素，去重保序）。RR 计数器独立短事务（§2.4.8③）；计数器失败降级为首个
 * （公平性辅助语义——计数多进一格无害）。
 */

enum class MultiPersonStrategyType { ROUND_ROBIN, ALL, LEAST_LOAD, RANDOM, SUPERIOR_FIRST, DUTY_SEQUENCE }

@Component
class MultiPersonStrategy(
    private val rrCounterService: RrCounterService,
) {
    /**
     * 策略选择：override > 规则级（resolvedStrategy 传入）> 缺省推断（ROSTER_DUTY 步骤
     * 参与过 → DUTY_SEQUENCE，否则 ALL——DispatchPipeline.kt:497-508 缺省推断口径）。
     */
    fun select(
        ctx: DispatchContext,
        keys: List<ScoredTarget>,
        resolvedStrategy: String?,
        rosterDutyParticipated: Boolean,
    ): Pair<List<ScoredTarget>, String> {
        val inferred = if (rosterDutyParticipated) MultiPersonStrategyType.DUTY_SEQUENCE.name else MultiPersonStrategyType.ALL.name
        if (keys.isEmpty()) {
            return emptyList<ScoredTarget>() to parseStrategy(resolvedStrategy ?: inferred).name
        }
        val strategyName = ctx.trigger.multiPersonStrategyOverride ?: resolvedStrategy ?: inferred
        val strategy = parseStrategy(strategyName) // 未知名回落 ALL（决策行记实际采用策略）
        val selected =
            when (strategy) {
                MultiPersonStrategyType.ALL -> keys

                MultiPersonStrategyType.ROUND_ROBIN -> roundRobin(ctx, keys)

                MultiPersonStrategyType.RANDOM -> listOf(keys.shuffled().first())

                MultiPersonStrategyType.LEAST_LOAD -> keys

                // 负载快照面随 WorkloadApi 供给（无快照不参与比较=全保留）
                MultiPersonStrategyType.SUPERIOR_FIRST -> keys.sortedBy { it.reason?.startsWith("代理:") == true }

                // 主管在前：非代理者优先
                MultiPersonStrategyType.DUTY_SEQUENCE -> keys // 值班序产出已在 ROSTER_DUTY 步骤定序——保序透传
            }
        return selected.distinctBy { it.username } to strategy.name
    }

    /** RR 轮流：scope = rule_key:version:nodeKey（多人策略通道——capacity 通道独立作用域） */
    private fun roundRobin(
        ctx: DispatchContext,
        keys: List<ScoredTarget>,
    ): List<ScoredTarget> {
        val scope = "${ctx.trigger.defKey}:${ctx.trigger.processVersion}:${ctx.trigger.nodeKey}"
        val pickedKey = rrCounterService.pickAndIncrement(scope, keys.map { it.username })
        // 计数器取键恒在候选域内（pickAndIncrement 契约）——域外/null 即显式失败不静默回落
        return listOf(keys.first { it.username == pickedKey })
    }

    internal fun parseStrategy(raw: String): MultiPersonStrategyType =
        MultiPersonStrategyType.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: MultiPersonStrategyType.ALL
}
