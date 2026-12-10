package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.api.AtomicDispatcher
import dev.yidafu.kortex.dispatch.api.ConditionNode
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.RunIf
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStep
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 步骤管道代数矩阵（op × runIf × 失败语义 × everPopulated 守卫纯 JVM 单测免
 * Spring；RuleResolver companion 纯函数依赖参数注入直测——CombineAndGuardTest 先例）。
 */

private fun t(username: String) = ScoredTarget(username)

class StepPipeAlgebraTest : FunSpec() {
    private val ctx = DispatchStepContext(role = DispatchRole.HANDLER)

    private fun target(username: String) = t(username)

    private fun step(
        dispatcher: String,
        op: StepOp,
        runIf: RunIf = RunIf.ALWAYS,
    ) = DispatchStep(dispatcher = dispatcher, config = null, op = op, runIf = runIf)

    /** 固定产出分派器（S = produce；INTERSECT 时以 candidates 为池过滤） */
    internal class FixedDispatcher(
        private val produce: List<String>,
    ) : AtomicDispatcher {
        override val typeKey: String = "fixed"
        override val supportedOps: Set<StepOp> = setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT)
        override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER)
        override val inputSchema: List<VarDecl> = emptyList()
        override val configSchema: JsonObject = buildJsonObject { put("type", "null") }

        override fun resolve(
            ctx: DispatchStepContext,
            config: JsonObject?,
            candidates: List<ScoredTarget>,
            op: StepOp,
        ): List<ScoredTarget> =
            when (op) {
                StepOp.INTERSECT -> candidates.filter { it.username in produce }
                else -> produce.map { t(it) }
            }
    }

    /** 抛异常分派器（失败语义分流断言面） */
    private class BoomDispatcher : AtomicDispatcher {
        override val typeKey: String = "boom"
        override val supportedOps: Set<StepOp> = setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT)
        override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER)
        override val inputSchema: List<VarDecl> = emptyList()
        override val configSchema: JsonObject = buildJsonObject { put("type", "null") }

        override fun resolve(
            ctx: DispatchStepContext,
            config: JsonObject?,
            candidates: List<ScoredTarget>,
            op: StepOp,
        ): List<ScoredTarget> = error("boom")
    }

    private val registry =
        mapOf(
            "a" to FixedDispatcher(listOf("alice", "bob")),
            "b" to FixedDispatcher(listOf("bob", "carol")),
            "c" to FixedDispatcher(listOf("carol")),
            "empty" to FixedDispatcher(emptyList()),
            "boom" to BoomDispatcher(),
        )

    private val lookup: (String) -> AtomicDispatcher? = { registry[it] }

    // --------------------------------------------------------------- 条件树解释器

    private fun condCtx(vararg pairs: Pair<String, Any>) =
        DispatchStepContext(
            role = DispatchRole.HANDLER,
            ruleInputs =
                buildJsonObject {
                    pairs.forEach { (k, v) ->
                        when (v) {
                            is String -> put(k, v)
                            is Int -> put(k, v)
                            is Boolean -> put(k, v)
                        }
                    }
                },
        )

    private fun leafEq(
        varKey: String,
        value: String,
    ): ConditionNode.Leaf =
        ConditionNode.Eq(
            `var` = varKey,
            value = JsonPrimitive(value),
        )

    init {
        isolationMode = IsolationMode.InstancePerTest

        test("REPLACE 替换累计集") {
            val result =
                RuleResolver.executeStepPipe(
                    listOf(step("a", StepOp.REPLACE), step("c", StepOp.REPLACE)),
                    ctx,
                    lookup,
                ) { _, _ -> emptyList() }
            result.acc.map { it.username } shouldBe listOf("carol")
        }

        test("UNION 并入去重保首现") {
            val result =
                RuleResolver.executeStepPipe(
                    listOf(step("a", StepOp.REPLACE), step("b", StepOp.UNION)),
                    ctx,
                    lookup,
                ) { _, _ -> emptyList() }
            result.acc.map { it.username } shouldBe listOf("alice", "bob", "carol")
        }

        test("INTERSECT 收窄保首条序") {
            val result =
                RuleResolver.executeStepPipe(
                    listOf(step("a", StepOp.REPLACE), step("b", StepOp.INTERSECT)),
                    ctx,
                    lookup,
                ) { _, _ -> emptyList() }
            result.acc.map { it.username } shouldBe listOf("bob")
        }

        test("空集 UNION 等价首步生成") {
            val result =
                RuleResolver.executeStepPipe(
                    listOf(step("a", StepOp.REPLACE), step("empty", StepOp.UNION)),
                    ctx,
                    lookup,
                ) { _, _ -> emptyList() }
            result.acc.map { it.username } shouldBe listOf("alice", "bob")
        }

        test("REPLACE 空产出如实置空") {
            val result =
                RuleResolver.executeStepPipe(
                    listOf(step("a", StepOp.REPLACE), step("empty", StepOp.REPLACE)),
                    ctx,
                    lookup,
                ) { _, _ -> emptyList() }
            result.acc.shouldBeEmpty()
        }

        test("未注册分派器空集留痕不抛") {
            val result =
                RuleResolver.executeStepPipe(
                    listOf(step("ghost", StepOp.REPLACE), step("a", StepOp.UNION)),
                    ctx,
                    lookup,
                ) { _, _ -> emptyList() }
            result.acc.map { it.username } shouldBe listOf("alice", "bob")
            result.hitTrace.first().dispatcher shouldBe "ghost"
            result.hitTrace
                .first()
                .resultKeys
                .shouldBeEmpty()
        }

        test("步骤异常 REPLACE 空集参与") {
            val result =
                RuleResolver.executeStepPipe(
                    listOf(step("a", StepOp.REPLACE), step("boom", StepOp.REPLACE)),
                    ctx,
                    lookup,
                ) { _, _ -> emptyList() }
            result.acc.shouldBeEmpty()
        }

        test("步骤异常 UNION acc 不变") {
            val result =
                RuleResolver.executeStepPipe(
                    listOf(step("a", StepOp.REPLACE), step("boom", StepOp.UNION)),
                    ctx,
                    lookup,
                ) { _, _ -> emptyList() }
            result.acc.map { it.username } shouldBe listOf("alice", "bob")
        }

        test("步骤异常 INTERSECT 降级跳过 acc 原样") {
            val result =
                RuleResolver.executeStepPipe(
                    listOf(step("a", StepOp.REPLACE), step("boom", StepOp.INTERSECT)),
                    ctx,
                    lookup,
                ) { _, _ -> emptyList() }
            result.acc.map { it.username } shouldBe listOf("alice", "bob") // U4-8 不吞候选
        }

        test("onError 降级产物参与代数") {
            val result =
                RuleResolver.executeStepPipe(listOf(step("a", StepOp.REPLACE), step("boom", StepOp.UNION)), ctx, lookup) { _, _ ->
                    listOf(target("dave"))
                }
            result.acc.map { it.username } shouldBe listOf("alice", "bob", "dave")
        }

        test("ONLY_IF_EMPTY 累计非空过则跳过") {
            val result =
                RuleResolver.executeStepPipe(
                    listOf(step("a", StepOp.REPLACE), step("c", StepOp.REPLACE, RunIf.ONLY_IF_EMPTY)),
                    ctx,
                    lookup,
                ) { _, _ -> emptyList() }
            result.acc.map { it.username } shouldBe listOf("alice", "bob") // 已产出 → 不重灌
        }

        test("ONLY_IF_EMPTY 累计为空才执行") {
            val result =
                RuleResolver.executeStepPipe(
                    listOf(step("empty", StepOp.REPLACE), step("a", StepOp.REPLACE, RunIf.ONLY_IF_EMPTY)),
                    ctx,
                    lookup,
                ) { _, _ -> emptyList() }
            result.acc.map { it.username } shouldBe listOf("alice", "bob")
        }

        test("收窄筛空后不重灌（置位后不重置）") {
            val result =
                RuleResolver.executeStepPipe(
                    listOf(
                        step("a", StepOp.REPLACE),
                        step("c", StepOp.INTERSECT), // alice/bob ∩ carol = ∅
                        step("a", StepOp.REPLACE, RunIf.ONLY_IF_EMPTY), // everPopulated 已置位 → 跳过
                    ),
                    ctx,
                    lookup,
                ) { _, _ -> emptyList() }
            result.acc.shouldBeEmpty()
        }

        // --------------------------------------------------------------- combine 三模式
        test("combine CASCADE 首个非空短路") {
            val combined = RuleResolver.combine(CombineMode.CASCADE, listOf(emptyList(), listOf(target("x")), listOf(target("y"))))
            combined.map { it.username } shouldBe listOf("x")
        }

        test("combine CASCADE 全空为空") {
            RuleResolver.combine(CombineMode.CASCADE, listOf(emptyList(), emptyList())).shouldBeEmpty()
        }

        test("combine UNION 展平去重保首现") {
            val combined =
                RuleResolver.combine(
                    CombineMode.UNION,
                    listOf(listOf(target("x"), target("y")), listOf(target("y"), target("z"))),
                )
            combined.map { it.username } shouldBe listOf("x", "y", "z")
        }

        test("combine INTERSECT 任一空即空") {
            RuleResolver.combine(CombineMode.INTERSECT, listOf(listOf(target("x")), emptyList())).shouldBeEmpty()
        }

        test("combine INTERSECT 保首条序") {
            val combined =
                RuleResolver.combine(
                    CombineMode.INTERSECT,
                    listOf(listOf(target("x"), target("y"), target("z")), listOf(target("z"), target("x"))),
                )
            combined.map { it.username } shouldBe listOf("x", "z")
        }

        test("条件树 AND OR NOT 穷尽") {
            val node =
                ConditionNode.And(
                    children =
                        listOf(
                            ConditionNode.Or(listOf(leafEq("city", "shenzhen"), leafEq("city", "hangzhou"))),
                            ConditionNode.Not(leafEq("vip", "true")),
                        ),
                )
            RuleResolver.evaluateNode(node, condCtx("city" to "shenzhen", "vip" to "false")).shouldBeTrue()
            RuleResolver.evaluateNode(node, condCtx("city" to "beijing", "vip" to "false")).shouldBeFalse()
            RuleResolver.evaluateNode(node, condCtx("city" to "shenzhen", "vip" to "true")).shouldBeFalse()
        }

        test("叶子比较八操作符矩阵") {
            val eq = leafEq("wotype", "alarm")
            RuleResolver.evaluateNode(eq, condCtx("wotype" to "alarm")).shouldBeTrue()
            RuleResolver.evaluateNode(eq, condCtx("wotype" to "repair")).shouldBeFalse()

            RuleResolver.evaluateNode(ConditionNode.Ne("wotype", JsonPrimitive("alarm")), condCtx("wotype" to "repair")).shouldBeTrue()
            RuleResolver.evaluateNode(ConditionNode.Gt("level", JsonPrimitive(3)), condCtx("level" to 5)).shouldBeTrue()
            RuleResolver.evaluateNode(ConditionNode.Gt("level", JsonPrimitive(5)), condCtx("level" to 5)).shouldBeFalse()
            RuleResolver.evaluateNode(ConditionNode.Ge("level", JsonPrimitive(5)), condCtx("level" to 5)).shouldBeTrue()
            RuleResolver.evaluateNode(ConditionNode.Lt("level", JsonPrimitive(5)), condCtx("level" to 3)).shouldBeTrue()
            RuleResolver.evaluateNode(ConditionNode.Lt("level", JsonPrimitive(3)), condCtx("level" to 3)).shouldBeFalse()
            RuleResolver.evaluateNode(ConditionNode.Le("level", JsonPrimitive(3)), condCtx("level" to 3)).shouldBeTrue()
            RuleResolver
                .evaluateNode(
                    ConditionNode.In(
                        "wotype",
                        buildJsonArray {
                            add(JsonPrimitive("alarm"))
                            add(JsonPrimitive("repair"))
                        },
                    ),
                    condCtx("wotype" to "repair"),
                ).shouldBeTrue()
            RuleResolver
                .evaluateNode(
                    ConditionNode.In("wotype", buildJsonArray { add(JsonPrimitive("alarm")) }),
                    condCtx("wotype" to "repair"),
                ).shouldBeFalse()
            RuleResolver.evaluateNode(ConditionNode.Contains("title", JsonPrimitive("漏水")), condCtx("title" to "管网漏水告警")).shouldBeTrue()
            RuleResolver.evaluateNode(ConditionNode.Contains("title", JsonPrimitive("停电")), condCtx("title" to "管网漏水告警")).shouldBeFalse()
        }

        test("叶子缺 value 恒 false 与 kx 变量槽") {
            // value 缺省（null）：Eq/In/Contains 与数值序全 false（null 不等于任何标量）
            RuleResolver.evaluateNode(ConditionNode.Eq(`var` = "x", value = null), condCtx("x" to "y")).shouldBeFalse()
            RuleResolver.evaluateNode(ConditionNode.Ne("x", null), condCtx("x" to "y")).shouldBeTrue()
            RuleResolver.evaluateNode(ConditionNode.Gt("x", null), condCtx("x" to 1)).shouldBeFalse()
            RuleResolver.evaluateNode(ConditionNode.In("x", null), condCtx("x" to "a")).shouldBeFalse()
            RuleResolver.evaluateNode(ConditionNode.Contains("x", null), condCtx("x" to "abc")).shouldBeFalse()
            // kx 槽与 variables 槽取值（实际值三槽链：ruleInputs → kx → variables）
            val ctx =
                DispatchStepContext(
                    role = DispatchRole.HANDLER,
                    kx = mapOf("kx:initiator" to JsonPrimitive("bob")),
                    variables = mapOf("vv" to JsonPrimitive("deep")),
                )
            RuleResolver.evaluateNode(ConditionNode.Eq(`var` = "kx:initiator", value = JsonPrimitive("bob")), ctx).shouldBeTrue()
            RuleResolver.evaluateNode(ConditionNode.Eq(`var` = "vv", value = JsonPrimitive("deep")), ctx).shouldBeTrue()
        }

        test("叶子比较余臂 假值与缺位") {
            // Ne false / Ge false / Le false / Eq 缺位（jsonScalar null 面）
            RuleResolver.evaluateNode(ConditionNode.Ne("wotype", JsonPrimitive("alarm")), condCtx("wotype" to "alarm")).shouldBeFalse()
            RuleResolver.evaluateNode(ConditionNode.Ge("level", JsonPrimitive(5)), condCtx("level" to 4)).shouldBeFalse()
            RuleResolver.evaluateNode(ConditionNode.Le("level", JsonPrimitive(3)), condCtx("level" to 4)).shouldBeFalse()
            RuleResolver.evaluateNode(leafEq("missing", "x"), condCtx()).shouldBeFalse() // 缺位 = null ≠ "x"
            RuleResolver.evaluateNode(ConditionNode.Ne("missing", JsonPrimitive("x")), condCtx()).shouldBeTrue() // null ≠ x
            // Gt/Lt 数值侧缺位恒 false
            RuleResolver.evaluateNode(ConditionNode.Gt("missing", JsonPrimitive(1)), condCtx()).shouldBeFalse()
            RuleResolver.evaluateNode(ConditionNode.Lt("missing", JsonPrimitive(1)), condCtx()).shouldBeFalse()
        }

        test("数值比较非数值侧恒 false") {
            RuleResolver.evaluateNode(ConditionNode.Gt("city", JsonPrimitive(1)), condCtx("city" to "shenzhen")).shouldBeFalse()
        }
    }
}
