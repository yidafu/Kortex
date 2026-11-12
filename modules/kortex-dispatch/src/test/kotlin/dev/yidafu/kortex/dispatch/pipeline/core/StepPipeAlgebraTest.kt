package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.api.AtomicDispatcher
import dev.yidafu.kortex.dispatch.api.ConditionNode
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.RunIf
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 步骤管道代数矩阵（§5.1 D2——op × runIf × 失败语义 × everPopulated 守卫纯 JVM 单测免
 * Spring；RuleResolver companion 纯函数依赖参数注入直测——CombineAndGuardTest 先例）。
 */

private fun t(username: String) = ScoredTarget(username)

class StepPipeAlgebraTest {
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
        override val inputSchema: List<dev.yidafu.kortex.dispatch.api.VarDecl> = emptyList()
        override val configSchema: kotlinx.serialization.json.JsonObject = buildJsonObject { put("type", "null") }

        override fun resolve(
            ctx: DispatchStepContext,
            config: kotlinx.serialization.json.JsonObject?,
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
        override val inputSchema: List<dev.yidafu.kortex.dispatch.api.VarDecl> = emptyList()
        override val configSchema: kotlinx.serialization.json.JsonObject = buildJsonObject { put("type", "null") }

        override fun resolve(
            ctx: DispatchStepContext,
            config: kotlinx.serialization.json.JsonObject?,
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

    @Test
    fun `REPLACE 替换累计集`() {
        val result =
            RuleResolver.executeStepPipe(
                listOf(step("a", StepOp.REPLACE), step("c", StepOp.REPLACE)),
                ctx,
                lookup,
            ) { _, _ -> emptyList() }
        assertEquals(listOf("carol"), result.acc.map { it.username })
    }

    @Test
    fun `UNION 并入去重保首现`() {
        val result =
            RuleResolver.executeStepPipe(
                listOf(step("a", StepOp.REPLACE), step("b", StepOp.UNION)),
                ctx,
                lookup,
            ) { _, _ -> emptyList() }
        assertEquals(listOf("alice", "bob", "carol"), result.acc.map { it.username })
    }

    @Test
    fun `INTERSECT 收窄保首条序`() {
        val result =
            RuleResolver.executeStepPipe(
                listOf(step("a", StepOp.REPLACE), step("b", StepOp.INTERSECT)),
                ctx,
                lookup,
            ) { _, _ -> emptyList() }
        assertEquals(listOf("bob"), result.acc.map { it.username })
    }

    @Test
    fun `空集 UNION 等价首步生成`() {
        val result =
            RuleResolver.executeStepPipe(
                listOf(step("a", StepOp.REPLACE), step("empty", StepOp.UNION)),
                ctx,
                lookup,
            ) { _, _ -> emptyList() }
        assertEquals(listOf("alice", "bob"), result.acc.map { it.username })
    }

    @Test
    fun `REPLACE 空产出如实置空`() {
        val result =
            RuleResolver.executeStepPipe(
                listOf(step("a", StepOp.REPLACE), step("empty", StepOp.REPLACE)),
                ctx,
                lookup,
            ) { _, _ -> emptyList() }
        assertTrue(result.acc.isEmpty())
    }

    @Test
    fun `未注册分派器空集留痕不抛`() {
        val result =
            RuleResolver.executeStepPipe(
                listOf(step("ghost", StepOp.REPLACE), step("a", StepOp.UNION)),
                ctx,
                lookup,
            ) { _, _ -> emptyList() }
        assertEquals(listOf("alice", "bob"), result.acc.map { it.username })
        assertEquals("ghost", result.hitTrace.first().dispatcher)
        assertTrue(
            result.hitTrace
                .first()
                .resultKeys
                .isEmpty(),
        )
    }

    @Test
    fun `步骤异常 REPLACE 空集参与`() {
        val result =
            RuleResolver.executeStepPipe(
                listOf(step("a", StepOp.REPLACE), step("boom", StepOp.REPLACE)),
                ctx,
                lookup,
            ) { _, _ -> emptyList() }
        assertTrue(result.acc.isEmpty())
    }

    @Test
    fun `步骤异常 UNION acc 不变`() {
        val result =
            RuleResolver.executeStepPipe(
                listOf(step("a", StepOp.REPLACE), step("boom", StepOp.UNION)),
                ctx,
                lookup,
            ) { _, _ -> emptyList() }
        assertEquals(listOf("alice", "bob"), result.acc.map { it.username })
    }

    @Test
    fun `步骤异常 INTERSECT 降级跳过 acc 原样`() {
        val result =
            RuleResolver.executeStepPipe(
                listOf(step("a", StepOp.REPLACE), step("boom", StepOp.INTERSECT)),
                ctx,
                lookup,
            ) { _, _ -> emptyList() }
        assertEquals(listOf("alice", "bob"), result.acc.map { it.username }) // U4-8 不吞候选
    }

    @Test
    fun `onError 降级产物参与代数`() {
        val result =
            RuleResolver.executeStepPipe(listOf(step("a", StepOp.REPLACE), step("boom", StepOp.UNION)), ctx, lookup) { _, _ ->
                listOf(target("dave"))
            }
        assertEquals(listOf("alice", "bob", "dave"), result.acc.map { it.username })
    }

    @Test
    fun `ONLY_IF_EMPTY 累计非空过则跳过`() {
        val result =
            RuleResolver.executeStepPipe(
                listOf(step("a", StepOp.REPLACE), step("c", StepOp.REPLACE, RunIf.ONLY_IF_EMPTY)),
                ctx,
                lookup,
            ) { _, _ -> emptyList() }
        assertEquals(listOf("alice", "bob"), result.acc.map { it.username }) // 已产出 → 不重灌
    }

    @Test
    fun `ONLY_IF_EMPTY 累计为空才执行`() {
        val result =
            RuleResolver.executeStepPipe(
                listOf(step("empty", StepOp.REPLACE), step("a", StepOp.REPLACE, RunIf.ONLY_IF_EMPTY)),
                ctx,
                lookup,
            ) { _, _ -> emptyList() }
        assertEquals(listOf("alice", "bob"), result.acc.map { it.username })
    }

    @Test
    fun `收窄筛空后不重灌（置位后不重置）`() {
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
        assertTrue(result.acc.isEmpty())
    }

    // --------------------------------------------------------------- combine 三模式

    @Test
    fun `combine CASCADE 首个非空短路`() {
        val combined = RuleResolver.combine(CombineMode.CASCADE, listOf(emptyList(), listOf(target("x")), listOf(target("y"))))
        assertEquals(listOf("x"), combined.map { it.username })
    }

    @Test
    fun `combine CASCADE 全空为空`() {
        assertTrue(RuleResolver.combine(CombineMode.CASCADE, listOf(emptyList(), emptyList())).isEmpty())
    }

    @Test
    fun `combine UNION 展平去重保首现`() {
        val combined =
            RuleResolver.combine(
                CombineMode.UNION,
                listOf(listOf(target("x"), target("y")), listOf(target("y"), target("z"))),
            )
        assertEquals(listOf("x", "y", "z"), combined.map { it.username })
    }

    @Test
    fun `combine INTERSECT 任一空即空`() {
        assertTrue(RuleResolver.combine(CombineMode.INTERSECT, listOf(listOf(target("x")), emptyList())).isEmpty())
    }

    @Test
    fun `combine INTERSECT 保首条序`() {
        val combined =
            RuleResolver.combine(
                CombineMode.INTERSECT,
                listOf(listOf(target("x"), target("y"), target("z")), listOf(target("z"), target("x"))),
            )
        assertEquals(listOf("x", "z"), combined.map { it.username })
    }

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

    @Test
    fun `条件树 AND OR NOT 穷尽`() {
        val node =
            ConditionNode.And(
                children =
                    listOf(
                        ConditionNode.Or(listOf(leafEq("city", "shenzhen"), leafEq("city", "hangzhou"))),
                        ConditionNode.Not(leafEq("vip", "true")),
                    ),
            )
        assertTrue(RuleResolver.evaluateNode(node, condCtx("city" to "shenzhen", "vip" to "false")))
        assertFalse(RuleResolver.evaluateNode(node, condCtx("city" to "beijing", "vip" to "false")))
        assertFalse(RuleResolver.evaluateNode(node, condCtx("city" to "shenzhen", "vip" to "true")))
    }

    @Test
    fun `叶子比较八操作符矩阵`() {
        val eq = leafEq("wotype", "alarm")
        assertTrue(RuleResolver.evaluateNode(eq, condCtx("wotype" to "alarm")))
        assertFalse(RuleResolver.evaluateNode(eq, condCtx("wotype" to "repair")))

        assertTrue(RuleResolver.evaluateNode(ConditionNode.Ne("wotype", JsonPrimitive("alarm")), condCtx("wotype" to "repair")))
        assertTrue(RuleResolver.evaluateNode(ConditionNode.Gt("level", JsonPrimitive(3)), condCtx("level" to 5)))
        assertFalse(RuleResolver.evaluateNode(ConditionNode.Gt("level", JsonPrimitive(5)), condCtx("level" to 5)))
        assertTrue(RuleResolver.evaluateNode(ConditionNode.Ge("level", JsonPrimitive(5)), condCtx("level" to 5)))
        assertTrue(RuleResolver.evaluateNode(ConditionNode.Lt("level", JsonPrimitive(5)), condCtx("level" to 3)))
        assertFalse(RuleResolver.evaluateNode(ConditionNode.Lt("level", JsonPrimitive(3)), condCtx("level" to 3)))
        assertTrue(RuleResolver.evaluateNode(ConditionNode.Le("level", JsonPrimitive(3)), condCtx("level" to 3)))
        assertTrue(
            RuleResolver.evaluateNode(
                ConditionNode.In(
                    "wotype",
                    kotlinx.serialization.json.buildJsonArray {
                        add(JsonPrimitive("alarm"))
                        add(JsonPrimitive("repair"))
                    },
                ),
                condCtx("wotype" to "repair"),
            ),
        )
        assertFalse(
            RuleResolver.evaluateNode(
                ConditionNode.In("wotype", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("alarm")) }),
                condCtx("wotype" to "repair"),
            ),
        )
        assertTrue(RuleResolver.evaluateNode(ConditionNode.Contains("title", JsonPrimitive("漏水")), condCtx("title" to "管网漏水告警")))
        assertFalse(RuleResolver.evaluateNode(ConditionNode.Contains("title", JsonPrimitive("停电")), condCtx("title" to "管网漏水告警")))
    }

    @Test
    fun `叶子缺 value 恒 false 与 kx 变量槽`() {
        // value 缺省（null）：Eq/In/Contains 与数值序全 false（null 不等于任何标量）
        assertFalse(RuleResolver.evaluateNode(ConditionNode.Eq(`var` = "x", value = null), condCtx("x" to "y")))
        assertTrue(RuleResolver.evaluateNode(ConditionNode.Ne("x", null), condCtx("x" to "y")))
        assertFalse(RuleResolver.evaluateNode(ConditionNode.Gt("x", null), condCtx("x" to 1)))
        assertFalse(RuleResolver.evaluateNode(ConditionNode.In("x", null), condCtx("x" to "a")))
        assertFalse(RuleResolver.evaluateNode(ConditionNode.Contains("x", null), condCtx("x" to "abc")))
        // kx 槽与 variables 槽取值（实际值三槽链：ruleInputs → kx → variables）
        val ctx =
            dev.yidafu.kortex.dispatch.api.DispatchStepContext(
                role = dev.yidafu.kortex.dispatch.api.DispatchRole.HANDLER,
                kx = mapOf("kx:initiator" to JsonPrimitive("bob")),
                variables = mapOf("vv" to JsonPrimitive("deep")),
            )
        assertTrue(RuleResolver.evaluateNode(ConditionNode.Eq(`var` = "kx:initiator", value = JsonPrimitive("bob")), ctx))
        assertTrue(RuleResolver.evaluateNode(ConditionNode.Eq(`var` = "vv", value = JsonPrimitive("deep")), ctx))
    }

    @Test
    fun `叶子比较余臂 假值与缺位`() {
        // Ne false / Ge false / Le false / Eq 缺位（jsonScalar null 面）
        assertFalse(RuleResolver.evaluateNode(ConditionNode.Ne("wotype", JsonPrimitive("alarm")), condCtx("wotype" to "alarm")))
        assertFalse(RuleResolver.evaluateNode(ConditionNode.Ge("level", JsonPrimitive(5)), condCtx("level" to 4)))
        assertFalse(RuleResolver.evaluateNode(ConditionNode.Le("level", JsonPrimitive(3)), condCtx("level" to 4)))
        assertFalse(RuleResolver.evaluateNode(leafEq("missing", "x"), condCtx())) // 缺位 = null ≠ "x"
        assertTrue(RuleResolver.evaluateNode(ConditionNode.Ne("missing", JsonPrimitive("x")), condCtx())) // null ≠ x
        // Gt/Lt 数值侧缺位恒 false
        assertFalse(RuleResolver.evaluateNode(ConditionNode.Gt("missing", JsonPrimitive(1)), condCtx()))
        assertFalse(RuleResolver.evaluateNode(ConditionNode.Lt("missing", JsonPrimitive(1)), condCtx()))
    }

    @Test
    fun `数值比较非数值侧恒 false`() {
        assertFalse(RuleResolver.evaluateNode(ConditionNode.Gt("city", JsonPrimitive(1)), condCtx("city" to "shenzhen")))
    }

    private fun leafEq(
        varKey: String,
        value: String,
    ): ConditionNode.Leaf =
        ConditionNode.Eq(
            `var` = varKey,
            value = JsonPrimitive(value),
        )
}
