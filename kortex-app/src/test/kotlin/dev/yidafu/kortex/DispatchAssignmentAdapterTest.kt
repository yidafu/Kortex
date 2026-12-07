package dev.yidafu.kortex

import dev.yidafu.kortex.assembly.flow.DispatchAssignmentAdapter
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.flow.api.NodeRuleRef
import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.kernel.ports.AssignmentQuery
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test

/*
 * 候选直取触发组装单测（S1 候选直取接线——不启 Spring，纯口径锚点）：
 * 主锚 = `ruleInputs` 必须只带 FL8 投影的 `form` 段（DSL 变量是裸字段键）。整段 {form,task,env}
 * 直传会让条件与字段型分派器恒取不到值——运行期表现是"条件不命中 → 兜底链接管 → 派给发起人
 * 上级"，静默错派且无异常（三域交互 G1 合围缺口，本类补入口口径断言）。
 */
class DispatchAssignmentAdapterTest {
    private fun query(projection: JsonObject): AssignmentQuery =
        AssignmentQuery(
            node = IrNode(key = "Activity_1", type = NodeType.USER_TASK),
            projection = projection,
            instanceId = "wo-1",
            releaseId = "rel-1",
            defKey = "remote-meter-alarm-flow",
            defVersion = 3,
            initiator = "alice",
        )

    @Test
    fun `ruleInputs 只带 form 段扁平字段不带 task 与 env 包封`() {
        val projection =
            buildJsonObject {
                put(
                    "form",
                    buildJsonObject {
                        put("warn_level", "HIGH")
                        put("caliber", 15)
                    },
                )
                put("task", buildJsonObject { put("total", 2) })
                put("env", buildJsonObject { put("nodeKey", "Activity_1") })
            }

        val trigger = DispatchAssignmentAdapter.triggerOf(query(projection), NodeRuleRef("ff:rule", 2))

        assertEquals(
            buildJsonObject {
                put("warn_level", "HIGH")
                put("caliber", 15)
            },
            trigger.ruleInputs,
        )
        assertTrue("task" !in trigger.ruleInputs)
        assertTrue("env" !in trigger.ruleInputs)
    }

    @Test
    fun `触发携带钉版引用与作者声明面且为候选直取`() {
        val ref =
            NodeRuleRef(
                ruleKey = "ff:rule",
                ruleVersion = 7,
                multiPersonStrategy = "ALL",
                fallbackChain = listOf("SUPERIOR", "REGION"),
            )

        val trigger = DispatchAssignmentAdapter.triggerOf(query(JsonObject(emptyMap())), ref)

        assertEquals(listOf("ff:rule"), trigger.ruleKeys)
        assertEquals(mapOf("ff:rule" to 7), trigger.ruleVersionPins)
        assertEquals(listOf("SUPERIOR", "REGION"), trigger.fallbackChain)
        assertEquals("ALL", trigger.multiPersonStrategyOverride)
        assertTrue(trigger.candidateOnly)
        assertEquals(DispatchTriggerType.TASK_CREATED, trigger.triggerType)
        assertEquals("wo-1", trigger.businessKey)
        assertEquals("alice", trigger.initiator.username)
    }

    @Test
    fun `投影缺 form 段时 ruleInputs 为空对象`() {
        val trigger =
            DispatchAssignmentAdapter.triggerOf(
                query(buildJsonObject { put("env", buildJsonObject { put("nodeKey", "Activity_1") }) }),
                NodeRuleRef("ff:rule", 1),
            )

        assertEquals(JsonObject(emptyMap()), trigger.ruleInputs)
    }
}
