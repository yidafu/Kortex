package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.api.AtomicDispatcher
import dev.yidafu.kortex.dispatch.api.ConditionNode
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.ExpressionEvaluator
import dev.yidafu.kortex.dispatch.api.RunIf
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatchRuleRepository
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStep
import dev.yidafu.kortex.dispatch.decision.domain.table.RuleHitTrace
import dev.yidafu.kortex.dispatch.decision.domain.table.StepHitTrace
import dev.yidafu.kortex.dispatch.infra.DispatchRegistrar
import dev.yidafu.kortex.dispatch.infra.DispatchTransactions
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.springframework.stereotype.Component

/*
 * 步 3① 规则解析器（§2.4.8①②）：绑定投影（K2 直连规则键形态）→（PUBLISHED+生效期）过滤
 * → 条件求值（结构化树原生解释器 ∥ condition_script QuickJS，两形态互斥）→ executeStepPipe
 * → 绑定集 combine（K2 直连缺省 CASCADE——多规则命中首非空短路，D14 语义）。companion
 * 纯函数（executeStepPipe / combine / 条件求值）依赖参数注入——op × runIf × 失败语义 ×
 * everPopulated 守卫矩阵纯 JVM 单测免 Spring（§5.1 D2）。
 */

@Component
class RuleResolver(
    private val ruleRepository: DispatchRuleRepository,
    private val registrar: DispatchRegistrar,
    private val evaluator: ExpressionEvaluator,
    private val transactions: DispatchTransactions,
    private val assigneeRouter: dev.yidafu.kortex.dispatch.assignee.core.AssigneeResolverRouter,
) {
    /** 绑定解析主链（worker 段调用；绑定空 → ② AssigneeResolver 分支同汇 §2.4.1 步 5） */
    fun resolve(ctx: DispatchContext): BindingResolution {
        if (ctx.trigger.ruleKeys.isEmpty()) return assigneeBranch(ctx)
        val now = java.time.OffsetDateTime.now(ZoneOffset.UTC)
        val rules =
            transactions.readOnly {
                // 逐 key 判定：钉版键精确 (key, version)、未钉键取最新 PUBLISHED（版本唯一，不堆叠）
                ruleRepository.findResolved(ctx.trigger.ruleKeys, ctx.trigger.ruleVersionPins, now)
            }
        return resolveWithRules(ctx, rules, evaluateConditions = true)
    }

    /** 规则集解析（沙箱 skipConditions 复用同链） */
    fun resolveWithRules(
        ctx: DispatchContext,
        rules: List<DispatchRuleRow>,
        evaluateConditions: Boolean,
    ): BindingResolution {
        val entries = mutableListOf<List<ScoredTarget>>()
        val hitChain = mutableListOf<RuleHitTrace>()
        val hitRules = mutableListOf<DispatchRuleRow>()
        val notes = mutableListOf<String>()
        var matchedRegionKey: String? = null
        var gridMode: String? = null
        for (rule in rules) {
            val stepCtx = stepContextOf(ctx, rule)
            val conditionMet = !evaluateConditions || conditionMet(rule, stepCtx)
            if (!conditionMet) {
                hitChain += RuleHitTrace(rule.ruleKey, rule.version, conditionMet = false, resultKeys = emptyList())
                continue
            }
            val pipe = executeStepPipe(rule.steps, stepCtx, registrar::lookup) { _, _ -> emptyList() }
            hitChain +=
                RuleHitTrace(
                    ruleKey = rule.ruleKey,
                    version = rule.version,
                    conditionMet = conditionMet,
                    resultKeys = pipe.acc.map { it.username },
                    steps = pipe.hitTrace,
                )
            entries += pipe.acc
            hitRules += rule
            notes += stepCtx.notes
            matchedRegionKey = stepCtx.matchedRegionKey ?: matchedRegionKey
            gridMode = stepCtx.gridMode ?: gridMode
        }
        val combined = combine(CombineMode.CASCADE, entries)
        ctx.matchedRegionKey = matchedRegionKey ?: ctx.matchedRegionKey
        ctx.gridMode = gridMode ?: ctx.gridMode
        ctx.notes += notes
        return BindingResolution(
            keys = combined,
            hitChain = hitChain,
            combineMode = if (entries.size > 1) CombineMode.CASCADE else null,
            hitRules = hitRules,
        ).takeIf { it.keys.isNotEmpty() && ctx.trigger.ruleKeys.isNotEmpty() }
            ?: assigneeBranch(ctx).copy(hitChain = hitChain)
    }

    /** ② 分支：resolverKey = ruleInputs.assigneeResolver 键值（未声明/未注册 = 空结果） */
    private fun assigneeBranch(ctx: DispatchContext): BindingResolution {
        val stepCtx = stepContextOf(ctx, null)
        val resolverKey =
            (stepCtx.ruleInputs["assigneeResolver"] as? kotlinx.serialization.json.JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
        val keys = assigneeRouter.route(resolverKey, stepCtx, null)
        return BindingResolution(keys = keys, hitChain = emptyList(), combineMode = null, hitRules = emptyList())
    }

    /** 条件求值（两形态互斥；脚本异常 = 不满足 = 空结果参与组合——不阻塞流程） */
    internal fun conditionMet(
        rule: DispatchRuleRow,
        ctx: DispatchStepContext,
    ): Boolean {
        val script = rule.conditionScript
        val node = rule.condition
        return when {
            script != null -> {
                runCatching {
                    evaluator.evaluate(script, "evaluate", variablesOf(ctx)) as? Boolean
                }.getOrNull() == true
            }

            // 结构化树解释器全函数无异常出口（D48 密封族穷尽 when + 标量比较全 null 安全）
            node != null -> {
                evaluateNode(node, ctx)
            }

            else -> {
                true
            }
        }
    }

    private fun stepContextOf(
        ctx: DispatchContext,
        rule: DispatchRuleRow?,
    ): DispatchStepContext =
        DispatchStepContext(
            role = ctx.role,
            ruleInputs = ctx.trigger.ruleInputs,
            variables = ctx.trigger.variables,
            kx = kxOf(ctx),
            coordinate = ctx.coordinate,
            geoListKeys = rule?.geoListKeys.orEmpty(),
        )

    /** kx:* 七键内置上下文（K2 直连形态四键起步——dispatchTime/dateType/slotType/coordinate/businessKey/initiator/prevHandler） */
    private fun kxOf(ctx: DispatchContext): Map<String, JsonElement> =
        buildMap {
            put("kx:dispatchTime", JsonPrimitive(ctx.dispatchTime.toString()))
            put("kx:dateType", JsonPrimitive(DispatchTimeDefaults.dateTypeFromDate(ctx.dispatchTime)))
            put("kx:slotType", JsonPrimitive(DispatchTimeDefaults.slotTypeFromMoment(ctx.dispatchTime)))
            ctx.coordinate?.let { put("kx:coordinate", JsonPrimitive("${it.lon},${it.lat}")) }
            ctx.trigger.businessKey?.let { put("kx:businessKey", JsonPrimitive(it)) }
            put("kx:initiator", JsonPrimitive(ctx.trigger.initiator.username))
            ctx.trigger.prevHandler?.let { put("kx:prevHandler", JsonPrimitive(it.username)) }
        }

    private fun variablesOf(ctx: DispatchStepContext): Map<String, Any?> =
        buildMap {
            ctx.ruleInputs.forEach { (key, value) -> put(key, primitiveOrNull(value)) }
            ctx.kx.forEach { (key, value) -> put(key, primitiveOrNull(value)) }
        }

    private fun primitiveOrNull(element: JsonElement): Any? =
        when (element) {
            is JsonPrimitive -> {
                when {
                    element.isString -> {
                        element.content
                    }

                    else -> {
                        element.content.toDoubleOrNull() ?: element.content.toBooleanStrictOrNull() ?: element.content
                    }
                }
            }

            else -> {
                element.toString()
            }
        }

    companion object {
        /**
         * 步骤管道执行体（§2.4.8① 纯函数）：op 代数 + runIf everPopulated 守卫 + 失败语义
         * （REPLACE/UNION = 空集参与；INTERSECT = 降级跳过 acc 原样——U4-8 不吞候选）。
         * 依赖参数注入（lookup / dispatch / onError 面由调用方裁剪）。
         */
        fun executeStepPipe(
            steps: List<DispatchStep>,
            input: DispatchStepContext,
            lookup: (String) -> AtomicDispatcher?,
            onError: (DispatchStep, Throwable) -> List<ScoredTarget>,
        ): StepPipeResult {
            var acc = emptyList<ScoredTarget>()
            var everPopulated = false
            val hitTrace = mutableListOf<StepHitTrace>()
            for (step in steps) {
                if (step.runIf == RunIf.ONLY_IF_EMPTY && everPopulated) continue
                val dispatcher = lookup(step.dispatcher) // 未注册/停用 → null：空集留痕不抛
                val produced: List<ScoredTarget> =
                    when {
                        dispatcher == null -> {
                            emptyList()
                        }

                        step.op !in dispatcher.supportedOps -> {
                            emptyList()
                        }

                        // 运行期 check 防御拒绝
                        else -> {
                            runCatching { dispatcher.resolve(input, step.config, acc, step.op) }
                                .getOrElse { ex ->
                                    if (step.op == StepOp.INTERSECT) {
                                        hitTrace +=
                                            StepHitTrace(
                                                dispatcher = step.dispatcher,
                                                resultKeys = acc.map { it.username },
                                            )
                                        continue // 收窄步异常降级跳过（acc 原样——U4-8 不吞候选）
                                    }
                                    onError(step, ex)
                                }
                        }
                    }
                acc =
                    when (step.op) {
                        StepOp.REPLACE -> produced
                        StepOp.UNION -> combine(CombineMode.UNION, listOf(acc, produced))
                        StepOp.INTERSECT -> combine(CombineMode.INTERSECT, listOf(acc, produced))
                    }
                if (acc.isNotEmpty()) everPopulated = true
                hitTrace += StepHitTrace(dispatcher = step.dispatcher, resultKeys = produced.map { it.username })
            }
            return StepPipeResult(acc, hitTrace)
        }

        /** combine 两级复用纯函数（§2.4.8②）：CASCADE 首非空短路 / UNION 去重保首现 / INTERSECT 任一空即空保首条序 */
        fun combine(
            mode: CombineMode,
            entries: List<List<ScoredTarget>>,
        ): List<ScoredTarget> =
            when (mode) {
                CombineMode.CASCADE -> {
                    entries.firstOrNull { it.isNotEmpty() }.orEmpty()
                }

                CombineMode.UNION -> {
                    entries.flatten().distinctBy { it.username }
                }

                CombineMode.INTERSECT -> {
                    if (entries.any { it.isEmpty() }) {
                        emptyList()
                    } else {
                        entries.first().filter { candidate ->
                            entries.drop(1).any { entry -> entry.any { it.username == candidate.username } }
                        }
                    }
                }
            }

        /** 结构化条件树原生解释器（D48 密封族穷尽 when——非法形态解析边界即拒） */
        fun evaluateNode(
            node: ConditionNode,
            ctx: DispatchStepContext,
        ): Boolean =
            when (node) {
                is ConditionNode.And -> node.children.all { evaluateNode(it, ctx) }
                is ConditionNode.Or -> node.children.any { evaluateNode(it, ctx) }
                is ConditionNode.Not -> !evaluateNode(node.child, ctx)
                is ConditionNode.Leaf -> evaluateLeaf(node, ctx)
            }

        private fun evaluateLeaf(
            leaf: ConditionNode.Leaf,
            ctx: DispatchStepContext,
        ): Boolean {
            val actual: JsonElement? = ctx.ruleInputs[leaf.`var`] ?: ctx.kx[leaf.`var`] ?: ctx.variables[leaf.`var`]
            val expected = leaf.value // null 保留——compareNum/Contains 缺位恒 false 面
            return when (leaf) {
                is ConditionNode.Eq -> {
                    jsonScalar(actual) == jsonScalar(expected)
                }

                is ConditionNode.Ne -> {
                    jsonScalar(actual) != jsonScalar(expected)
                }

                is ConditionNode.Gt -> {
                    compareNum(actual, expected) { a, b -> a > b }
                }

                is ConditionNode.Ge -> {
                    compareNum(actual, expected) { a, b -> a >= b }
                }

                is ConditionNode.Lt -> {
                    compareNum(actual, expected) { a, b -> a < b }
                }

                is ConditionNode.Le -> {
                    compareNum(actual, expected) { a, b -> a <= b }
                }

                is ConditionNode.In -> {
                    (expected as? JsonArray)?.any { member -> jsonScalar(member) == jsonScalar(actual) } ?: false
                }

                is ConditionNode.Contains -> {
                    jsonScalar(actual)?.contains(jsonScalar(expected) ?: return false) ?: false
                }
            }
        }

        /** 标量归一（JsonPrimitive → content 字符串；数组/对象 → 序列化文本） */
        private fun jsonScalar(element: JsonElement?): String? =
            when (element) {
                null -> null
                is JsonPrimitive -> element.content
                else -> element.toString()
            }

        private fun compareNum(
            actual: JsonElement?,
            expected: JsonElement?,
            predicate: (Double, Double) -> Boolean,
        ): Boolean {
            val a = (actual as? JsonPrimitive)?.content?.toDoubleOrNull() ?: return false
            val b = (expected as? JsonPrimitive)?.content?.toDoubleOrNull() ?: return false
            return predicate(a, b)
        }
    }
}

/** kx:dateType / kx:slotType 静态供给（节假日日历随排班批接入——§2.4.1 步 0 注记） */
object DispatchTimeDefaults {
    fun dateTypeFromDate(moment: kotlinx.datetime.Instant): String {
        val dow = moment.toJavaDayOfWeek()
        return if (dow >= 6) "WEEKEND" else "WORKDAY"
    }

    fun slotTypeFromMoment(moment: kotlinx.datetime.Instant): String {
        val hour = (moment.toEpochMilliseconds() / 3_600_000) % 24
        return if (hour in 9..17) "WORK_SLOT" else "DUTY_SLOT"
    }

    private fun kotlinx.datetime.Instant.toJavaDayOfWeek(): Int {
        val localDate =
            java.time.Instant
                .ofEpochMilli(toEpochMilliseconds())
                .atZone(ZoneOffset.UTC)
                .toLocalDate()
        return localDate.dayOfWeek.value
    }
}
