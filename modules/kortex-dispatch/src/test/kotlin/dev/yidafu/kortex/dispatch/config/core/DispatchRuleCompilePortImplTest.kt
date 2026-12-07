package dev.yidafu.kortex.dispatch.config.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.dispatch.api.ConditionNode
import dev.yidafu.kortex.dispatch.api.DSL_OP_UNION
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.dispatch.api.DispatchDslStep
import dev.yidafu.kortex.dispatch.api.ExpressionEvaluator
import dev.yidafu.kortex.dispatch.api.NodeDispatchSpec
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatchRuleStore
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleSource
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleStatus
import dev.yidafu.kortex.dispatch.core.DispatchErrorCodes
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/*
 * 节点分派编译端口实现单测（纯 JVM——仓缝 fake 直测位）：rule_key 确定性穷举 / 指纹复用与推进 /
 * enabled 词表生命周期落点 / 校验聚合零行落库（两段式——校验段零仓写）。真实持久化与调用方事务
 * 回滚语义由 DispatchCompileIT（真 PG）实证。
 */
class DispatchRuleCompilePortImplTest {
    private val store = FakeRuleStore()
    private val evaluator = FakeEvaluator()
    private val impl = DispatchRuleCompilePortImpl(store, evaluator)

    // ---------------------------------------------------------------- rule_key 确定性

    @Test
    fun `rule_key 确定性生成 sha256 hex 前 32 位带 ff 前缀`() {
        // 固定黄金向量（2026-11-15 审查修复）：原 expectedKey() 把生产的 SHA-256 公式原样抄进测试，
        // 两边一起改错仍会绿。这里钉死离线算好的三组值（sha256("<form>:<node>") hex 前 32 位）。
        val key = DispatchRuleCompilePortImpl.ruleKeyOf("form-a", "task_1")
        assertEquals("ff:ca56f9b488826641d2c49f547a312ac1", key)
        assertEquals(key, DispatchRuleCompilePortImpl.ruleKeyOf("form-a", "task_1"))
        assertEquals(35, key.length)
        assertTrue(key.startsWith("ff:"))
        val otherForm = DispatchRuleCompilePortImpl.ruleKeyOf("form-b", "task_1")
        val otherNode = DispatchRuleCompilePortImpl.ruleKeyOf("form-a", "task_2")
        assertEquals("ff:106f67ec60e16ef43c20a79b2e04455d", otherForm, "换 formKey 必须换指纹")
        assertEquals("ff:ca53c383d4cd711092fcb15ce3fae6ae", otherNode, "换 nodeKey 必须换指纹")
        assertEquals(3, setOf(key, otherForm, otherNode).size)
    }

    @Test
    fun `工单编译键独立并复用规则内容版本`() {
        val dsl = spec(nodeKey = "workOrder")
        val node = impl.compileForRelease("form-a", listOf(nodeSpec(dsl))).single()
        val first = checkNotNull(impl.compileWorkOrderForRelease("form-a", dsl))
        val strategyOnly = checkNotNull(impl.compileWorkOrderForRelease("form-a", dsl.copy(multiPersonStrategy = "ALL")))
        val changed = dsl.copy(steps = listOf(DispatchDslStep("PERSON")))
        val second = checkNotNull(impl.compileWorkOrderForRelease("form-a", changed))
        assertEquals("ff-wo:c0ca42f8f6a5ad575369fec243e1e457", first.ruleKey)
        assertEquals(3, setOf(node.ruleKey, first.ruleKey, DispatchRuleCompilePortImpl.workOrderRuleKeyOf("form-b")).size)
        assertEquals(first.copy(multiPersonStrategy = "ALL"), strategyOnly)
        assertEquals(first.copy(ruleVersion = 2), second)
        assertEquals(listOf(1, 1, 2), store.rows.map { it.version })
    }

    @Test
    fun `工单复用仍编译条件且禁用不回刷旧版本`() {
        val dsl = spec(nodeKey = "workOrder", condition = scriptCondition("function evaluate(ctx) { return true; }"))
        impl.compileWorkOrderForRelease("form-a", dsl)
        evaluator.compileResult = "编译失败"
        val ex = assertThrows<KortexException> { impl.compileWorkOrderForRelease("form-a", dsl) }
        assertEquals(DispatchErrorCodes.DISPATCH_RULE_CONDITION_INVALID, ex.errorCode)
        evaluator.compileResult = null
        assertNull(impl.compileWorkOrderForRelease("form-a", dsl.copy(enabled = false)))
        assertEquals(3, evaluator.compiledScripts.size)
        assertEquals(DispatchRuleStatus.PUBLISHED, store.rows.single().status)
        assertEquals(0, store.casCalls)
    }

    // ---------------------------------------------------------------- 编译插入与 ref 携带

    @Test
    fun `单节点编译插入版本一策略与兜底链随 ref 携带`() {
        val dsl = spec(condition = conditionTreeJson(ConditionNode.Eq(`var` = "amount", value = JsonPrimitive(10000))))
        val refs = impl.compileForRelease("form-a", listOf(nodeSpec(dsl)))
        assertEquals(1, refs.size)
        assertEquals("task_a", refs[0].nodeKey)
        assertEquals(DispatchRuleCompilePortImpl.ruleKeyOf("form-a", "task_a"), refs[0].ruleKey)
        assertEquals(1, refs[0].ruleVersion)
        assertEquals("RR", refs[0].multiPersonStrategy)
        assertEquals(listOf("REGION", "SUPERIOR"), refs[0].fallbackChain)
        assertEquals(1, store.rows.size)
        val row = store.rows[0]
        assertEquals(DispatchRuleStatus.PUBLISHED, row.status)
        assertEquals(DispatchRuleSource.CUSTOM, row.source)
        assertEquals("流程表单 form-a / 组长审批", row.name)
        assertEquals(1, row.version)
        assertNull(row.conditionScript)
        assertTrue(row.condition is ConditionNode.Eq)
        assertEquals("org", row.steps[0].dispatcher)
        assertEquals(
            "dept_ops",
            row.steps[0]
                .config
                ?.get("orgKey")
                ?.jsonPrimitive
                ?.contentOrNull,
        )
    }

    @Test
    fun `nodeName 缺席人读名回落 nodeKey`() {
        impl.compileForRelease("form-a", listOf(nodeSpec(spec(), nodeName = null)))
        assertEquals("流程表单 form-a / task_a", store.rows[0].name)
    }

    @Test
    fun `多节点批量编译各自独立取键取版本且兜底链缺席随 ref 空集`() {
        val refs =
            impl.compileForRelease(
                "form-a",
                listOf(
                    nodeSpec(spec(nodeKey = "task_1")),
                    nodeSpec(spec(nodeKey = "task_2", fallbackChain = null), nodeName = null),
                ),
            )
        assertEquals(2, refs.size)
        assertEquals("task_1", refs[0].nodeKey)
        assertEquals("task_2", refs[1].nodeKey)
        assertTrue(refs.all { it.ruleVersion == 1 })
        assertTrue(refs[0].ruleKey != refs[1].ruleKey)
        assertTrue(refs[1].fallbackChain.isEmpty())
        assertEquals(2, store.rows.size)
    }

    // ---------------------------------------------------------------- 指纹复用与版本推进

    @Test
    fun `同 spec 重发复用当前版本号零新行零 CAS`() {
        impl.compileForRelease("form-a", listOf(nodeSpec(spec())))
        val refs = impl.compileForRelease("form-a", listOf(nodeSpec(spec())))
        assertEquals(1, refs[0].ruleVersion)
        assertEquals(1, store.rows.size)
        assertEquals(0, store.casCalls)
    }

    @Test
    fun `步骤变更推进 max 加一新版本行`() {
        impl.compileForRelease("form-a", listOf(nodeSpec(spec())))
        val changed =
            spec(
                steps =
                    listOf(
                        DispatchDslStep(dispatcher = "ORG", config = buildJsonObject { put("orgKey", "dept_ops") }),
                        DispatchDslStep(
                            dispatcher = "ROLE",
                            op = DSL_OP_UNION,
                            config = buildJsonObject { put("roleKeys", buildJsonArray { add(JsonPrimitive("leader")) }) },
                        ),
                    ),
            )
        val refs = impl.compileForRelease("form-a", listOf(nodeSpec(changed)))
        assertEquals(2, refs[0].ruleVersion)
        assertEquals(2, store.rows.size)
        assertEquals("role", store.rows[1].steps[1].dispatcher)
    }

    @Test
    fun `条件树变更推进新版本行`() {
        val first = spec(condition = conditionTreeJson(ConditionNode.Eq(`var` = "amount", value = JsonPrimitive(1))))
        val second = spec(condition = conditionTreeJson(ConditionNode.Eq(`var` = "amount", value = JsonPrimitive(2))))
        impl.compileForRelease("form-a", listOf(nodeSpec(first)))
        val refs = impl.compileForRelease("form-a", listOf(nodeSpec(second)))
        assertEquals(2, refs[0].ruleVersion)
        assertEquals(2, store.rows.size)
    }

    @Test
    fun `脚本条件落 condition_script 列与树列互斥且指纹等值复用`() {
        val script = scriptCondition("function evaluate(ctx){ return true; }")
        impl.compileForRelease("form-a", listOf(nodeSpec(spec(condition = script), nodeName = null)))
        assertNull(store.rows[0].condition)
        assertEquals("function evaluate(ctx){ return true; }", store.rows[0].conditionScript)
        val refs = impl.compileForRelease("form-a", listOf(nodeSpec(spec(condition = script))))
        assertEquals(1, refs[0].ruleVersion)
        assertEquals(1, store.rows.size)
    }

    @Test
    fun `条件脚本文本变更推进新版本行`() {
        val first = scriptCondition("function evaluate(ctx){ return true; }")
        val second = scriptCondition("function evaluate(ctx){ return false; }")
        impl.compileForRelease("form-a", listOf(nodeSpec(spec(condition = first))))
        val refs = impl.compileForRelease("form-a", listOf(nodeSpec(spec(condition = second))))
        assertEquals(2, refs[0].ruleVersion)
        assertEquals(2, store.rows.size)
    }

    @Test
    fun `逻辑删行仍占号新版本不复用号`() {
        impl.compileForRelease("form-a", listOf(nodeSpec(spec())))
        store.rows[0] = store.rows[0].copy(deleted = true)
        val refs = impl.compileForRelease("form-a", listOf(nodeSpec(spec())))
        assertEquals(2, refs[0].ruleVersion)
        assertEquals(2, store.rows.size)
    }

    // ---------------------------------------------------------------- enabled 词表生命周期

    @Test
    fun `enabled 词表落生命周期 停用插入与复用启用 CAS 同步`() {
        impl.compileForRelease("form-a", listOf(nodeSpec(spec(enabled = false))))
        assertEquals(DispatchRuleStatus.DISABLED, store.rows[0].status)
        val refs = impl.compileForRelease("form-a", listOf(nodeSpec(spec(enabled = true))))
        assertEquals(1, refs[0].ruleVersion)
        assertEquals(1, store.rows.size)
        assertEquals(DispatchRuleStatus.PUBLISHED, store.rows[0].status)
        assertEquals(1L, store.rows[0].versionNo)
    }

    @Test
    fun `复用状态同步 CAS 失败抛版本冲突零新行`() {
        impl.compileForRelease("form-a", listOf(nodeSpec(spec(enabled = false))))
        store.casShouldFail = true
        val ex = assertThrows<KortexException> { impl.compileForRelease("form-a", listOf(nodeSpec(spec(enabled = true)))) }
        assertEquals(ErrorCodes.VERSION_CONFLICT.code, ex.errorCode.code)
        assertEquals(1, store.rows.size)
        assertEquals(DispatchRuleStatus.DISABLED, store.rows[0].status)
    }

    // ---------------------------------------------------------------- 校验聚合零行落库

    @Test
    fun `空节点集零仓访问返回空集`() {
        assertTrue(impl.compileForRelease("form-a", emptyList()).isEmpty())
        assertTrue(store.rows.isEmpty())
        assertEquals(0, store.listVersionsCalls)
    }

    @Test
    fun `多节点任一失败全群聚合抛出零行落库`() {
        val good = nodeSpec(spec(nodeKey = "task_ok"))
        val badParse = NodeDispatchSpec(nodeKey = "task_bad", nodeName = null, specJson = "{not-json")
        val noSteps = nodeSpec(spec(nodeKey = "task_empty", steps = emptyList()))
        val ex = assertThrows<KortexException> { impl.compileForRelease("form-a", listOf(good, badParse, noSteps)) }
        assertEquals(DispatchErrorCodes.DISPATCH_RULE_CONDITION_INVALID.code, ex.errorCode.code)
        assertTrue(ex.message!!.contains("解析失败"))
        assertTrue(ex.message!!.contains("无分派配置"))
        assertEquals(2, ex.issues.orEmpty().size)
        assertTrue(ex.issues.orEmpty().all { it.field == "nodeDispatch" })
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `免配置类步骤 config 缺省与 JSON null 均合法——安全转型落 null（非空 object 一期降级解除）`() {
        val absent = spec(steps = listOf(DispatchDslStep(dispatcher = "INITIATOR_SUPERIOR")))
        val jsonNull =
            NodeDispatchSpec(
                nodeKey = "task_b",
                nodeName = null,
                specJson =
                    """{"nodeKey":"task_b","steps":[{"dispatcher":"ACTIVE","op":"REPLACE","runIf":"ALWAYS","config":null}]}""",
            )
        val refs = impl.compileForRelease("form-a", listOf(nodeSpec(absent), jsonNull))
        assertEquals(2, refs.size)
        assertEquals(
            listOf("initiator-superior", "active"),
            store.rows.flatMap { row -> row.steps.map { it.dispatcher } },
        )
        assertTrue(store.rows.all { row -> row.steps.all { it.config == null } })
    }

    @Test
    fun `config 非 object（数组形态）校验聚合拒且零行落库`() {
        val arrayConfig =
            spec(
                steps = listOf(DispatchDslStep(dispatcher = "ORG", config = buildJsonArray { add("dept_ops") })),
            )
        val ex = assertThrows<KortexException> { impl.compileForRelease("form-a", listOf(nodeSpec(arrayConfig))) }
        assertTrue(ex.message!!.contains("config 须为 object"))
        assertTrue(
            ex.issues
                .orEmpty()
                .single()
                .message
                .contains("config 须为 object"),
        )
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `脚本编译失败臂聚合为问题且零行落库`() {
        evaluator.compileResult = "boom"
        val script = "function evaluate(ctx){ return true; }"
        val ex =
            assertThrows<KortexException> {
                impl.compileForRelease("form-a", listOf(nodeSpec(spec(condition = scriptCondition(script)))))
            }
        assertTrue(ex.message!!.contains("脚本编译失败：boom"))
        assertEquals(listOf(script), evaluator.compiledScripts)
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `script 值非标量形态硬错就地聚合为 issue`() {
        val malformed = buildJsonObject { put("script", buildJsonObject { put("nested", 1) }) }
        val ex = assertThrows<KortexException> { impl.compileForRelease("form-a", listOf(nodeSpec(spec(condition = malformed)))) }
        assertTrue(ex.message!!.contains("条件形态非法"))
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `条件载体非 object 形态硬错聚合为 issue`() {
        val ex =
            assertThrows<KortexException> {
                impl.compileForRelease("form-a", listOf(nodeSpec(spec(condition = JsonPrimitive("not-a-condition")))))
            }
        assertTrue(ex.message!!.contains("条件形态非法"))
        assertTrue(store.rows.isEmpty())
    }

    // ---------------------------------------------------------------- fixture

    private fun spec(
        nodeKey: String = "task_a",
        steps: List<DispatchDslStep> =
            listOf(DispatchDslStep(dispatcher = "ORG", config = buildJsonObject { put("orgKey", "dept_ops") })),
        multiPersonStrategy: String? = "RR",
        fallbackChain: List<String>? = listOf("REGION", "SUPERIOR"),
        condition: JsonElement? = null,
        enabled: Boolean = true,
    ): DispatchDslSpec =
        DispatchDslSpec(
            nodeKey = nodeKey,
            steps = steps,
            multiPersonStrategy = multiPersonStrategy,
            fallbackChain = fallbackChain,
            condition = condition,
            enabled = enabled,
        )

    private fun nodeSpec(
        dsl: DispatchDslSpec,
        nodeName: String? = "组长审批",
    ): NodeDispatchSpec =
        NodeDispatchSpec(
            nodeKey = dsl.nodeKey,
            nodeName = nodeName,
            specJson = KJson.default.encodeToString(DispatchDslSpec.serializer(), dsl),
        )

    private fun conditionTreeJson(node: ConditionNode): JsonElement = KJson.default.encodeToJsonElement(ConditionNode.serializer(), node)

    private fun scriptCondition(script: String): JsonElement = buildJsonObject { put("script", script) }

    /** 仓缝 fake（指纹复用/推进/CAS 失败编排臂直测位——真实持久化由 IT 实证） */
    private class FakeRuleStore : DispatchRuleStore {
        val rows = mutableListOf<DispatchRuleRow>()
        var casShouldFail = false
        var casCalls = 0
        var listVersionsCalls = 0

        override fun listVersions(ruleKey: String): List<DispatchRuleRow> {
            listVersionsCalls += 1
            return rows.filter { it.ruleKey == ruleKey && !it.deleted }.sortedByDescending { it.version }
        }

        override fun maxVersionIncludingDeleted(ruleKey: String): Int =
            rows
                .filter { it.ruleKey == ruleKey }
                .maxOfOrNull { it.version }
                ?: 0

        override fun insert(row: DispatchRuleRow): Long {
            rows += row.copy(id = (rows.size + 1).toLong())
            return rows.size.toLong()
        }

        override fun casTransition(
            id: Long,
            expectedVersionNo: Long,
            newStatus: DispatchRuleStatus,
            actor: String,
            now: OffsetDateTime,
        ): Boolean {
            casCalls += 1
            if (casShouldFail) return false
            val index = rows.indexOfFirst { it.id == id }
            if (index < 0 || rows[index].versionNo != expectedVersionNo) return false
            rows[index] = rows[index].copy(status = newStatus, versionNo = expectedVersionNo + 1, updateBy = actor, updateTime = now)
            return true
        }
    }

    /** 求值面 fake（编译臂直测位——compileResult 非 null 即编译失败注入） */
    private class FakeEvaluator : ExpressionEvaluator {
        var compileResult: String? = null
        val compiledScripts = mutableListOf<String>()

        override fun evaluate(
            script: String,
            entryFunction: String,
            variables: Map<String, Any?>,
        ): Any? = null

        override fun compile(
            script: String,
            entryFunction: String,
        ): String? {
            compiledScripts += script
            return compileResult
        }
    }
}
