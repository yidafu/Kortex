package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.flow.core.definition.ir.BlockRefIr
import dev.yidafu.kortex.flow.core.definition.ir.FormBindingIr
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.VersionPolicyIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.ports.ConditionEvaluatorPort
import dev.yidafu.kortex.flow.core.kernel.ports.TaskFormHook
import dev.yidafu.kortex.flow.core.kernel.ports.TaskHookContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/*
 * 切片 D 内核增面单测（E18 任务表单钩子 + FL8 瞬态节点票面回退 + R13 blocks 词表回环）——
 * FakeStore 纯 JVM；真库面（store / 发布管线 / 并发 / 调度）见 it/ 目录 Testcontainers IT。
 */

/** E18：onTaskCreated seed 产物落任务行 + onTaskSubmit veto 整命令回滚 */
class TaskFormHookTest {
    private fun approvalGatewayIr() =
        irOf(
            nodes =
                listOf(
                    nodeOf("start", NodeType.START),
                    nodeOf("t1", NodeType.USER_TASK),
                    nodeOf("gw", NodeType.EXCLUSIVE_GATEWAY),
                    nodeOf("tA", NodeType.USER_TASK),
                    nodeOf("tB", NodeType.USER_TASK),
                    nodeOf("end", NodeType.END),
                ),
            edges =
                listOf(
                    edgeOf("e1", "start", "t1"),
                    edgeOf("e2", "t1", "gw"),
                    edgeOf("e3", "gw", "tA", condition = conditionOf("votesApprove")),
                    edgeOf("e4", "gw", "tB", isDefault = true),
                    edgeOf("e5", "tA", "end"),
                    edgeOf("e6", "tB", "end"),
                ),
        )

    @Test
    fun `onTaskCreated——seed 产物落任务行 seedJson 且钩子收任务上下文`() {
        val created = mutableListOf<TaskHookContext>()
        val hook =
            object : TaskFormHook {
                override fun onTaskCreated(ctx: TaskHookContext): JsonElement {
                    created.add(ctx)
                    return buildJsonObject { put("seedFor", ctx.nodeKey) }
                }
            }
        val harness = Harness(approvalGatewayIr(), taskHook = hook)
        harness.start()
        val task = harness.store.singleTask("BK-1")
        assertEquals(1, created.size)
        assertEquals("t1", created.single().nodeKey)
        assertEquals("proc", created.single().defKey)
        assertEquals(listOf("alice"), created.single().candidateUsers)
        assertEquals(task.id, created.single().taskId)
        assertNotNull(task.seedJson)
        assertEquals(
            "t1",
            task.seedJson
                ?.jsonObject
                ?.get("seedFor")
                ?.let { (it as JsonPrimitive).content },
        )
    }

    @Test
    fun `onTaskSubmit——veto 抛出整命令回滚且任务停留原状态`() {
        val submitted = mutableListOf<TaskHookContext>()
        val vetoCode = ErrorCode(40968, "TASK_FORM_HOOK_VETO")
        val hook =
            object : TaskFormHook {
                override fun onTaskSubmit(ctx: TaskHookContext) {
                    submitted.add(ctx)
                    throw KortexException(vetoCode, "钩子 veto")
                }
            }
        val harness = Harness(approvalGatewayIr(), taskHook = hook)
        harness.start()
        val task = harness.store.singleTask("BK-1")
        val ex =
            assertFailsWith<KortexException> {
                harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
            }
        assertEquals(40968, ex.errorCode.code)
        // 任务停留 CREATED（整命令回滚——聚合内存态不落库）
        assertEquals(TaskState.CREATED, harness.store.singleTask("BK-1").state)
        assertEquals(1, submitted.size)
        assertEquals("t1", submitted.single().nodeKey)
    }

    @Test
    fun `onTaskSubmit——非 veto 路径放行且完成推进`() {
        val hook =
            object : TaskFormHook {
                override fun onTaskSubmit(ctx: TaskHookContext) = Unit
            }
        val harness = Harness(linearIr(), taskHook = hook)
        harness.start()
        val task = harness.store.singleTask("BK-1")
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
        assertEquals(TaskState.COMPLETED, harness.store.singleTask("BK-1").state)
    }

    @Test
    fun `钩子缺省 null——零挂点开销路径（任务照常创建完成）`() {
        val harness = Harness(linearIr())
        assertNull(harness.deps.taskHook)
        harness.start()
        val task = harness.store.singleTask("BK-1")
        assertNull(task.seedJson)
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
        assertEquals(TaskState.COMPLETED, harness.store.singleTask("BK-1").state)
    }
}

/** 投影感知求值替身：解析 `task.votes[0] == 'APPROVE'` 形比较（UEL 翻译后子集，测试面直译） */
internal val VOTE_EVALUATOR: ConditionEvaluatorPort =
    ConditionEvaluatorPort { source, projection ->
        val match = Regex("(\\w+)\\.(\\w+)\\s*\\[\\s*0\\s*]\\s*==\\s*'(\\w+)'").find(source) ?: return@ConditionEvaluatorPort false
        val (section, key, expected) = match.destructured
        val sectionObj = projection[section] as? JsonObject ?: return@ConditionEvaluatorPort false
        val arr = sectionObj[key] as? JsonArray ?: return@ConditionEvaluatorPort false
        (arr.firstOrNull() as? JsonPrimitive)?.content == expected
    }

/** FL8 瞬态节点票面回退：网关求值 `task.votes` 回退实例级已完成票面（§2.5.8⑥ 增补） */
class GatewayVoteFallbackTest {
    private fun gatewayHarness(): Harness = Harness(gatewayIrOf(), evaluator = VOTE_EVALUATOR)

    /** start → t1（投票点）→ gw →（票面条件）tA /（默认）tB → end——网关求值发生在 t1 完成推进后 */
    private fun gatewayIrOf() =
        irOf(
            nodes =
                listOf(
                    nodeOf("start", NodeType.START),
                    nodeOf("t1", NodeType.USER_TASK),
                    nodeOf("gw", NodeType.EXCLUSIVE_GATEWAY),
                    nodeOf("tA", NodeType.USER_TASK),
                    nodeOf("tB", NodeType.USER_TASK),
                    nodeOf("end", NodeType.END),
                ),
            edges =
                listOf(
                    edgeOf("e0", "start", "t1"),
                    edgeOf("e1", "t1", "gw"),
                    edgeOf("e2", "gw", "tA", condition = conditionOf("\${task.votes[0] == 'APPROVE'}")),
                    edgeOf("e3", "gw", "tB", isDefault = true),
                    edgeOf("e4", "tA", "end"),
                    edgeOf("e5", "tB", "end"),
                ),
        )

    @Test
    fun `网关条件读实例级票面——APPROVE 走真值边`() {
        val approving = gatewayHarness()
        approving.start()
        approving.dispatcher.dispatch(FlowCommand.TaskComplete(approving.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
        assertTrue(approving.store.instsOf("BK-1").any { it.activityId == "tA" && it.state == ActivityInstState.ACTIVE })
    }

    @Test
    fun `网关条件读实例级票面——REJECT 走默认边`() {
        val rejecting = gatewayHarness()
        rejecting.start()
        rejecting.dispatcher.dispatch(FlowCommand.TaskComplete(rejecting.store.singleTask("BK-1").id, Vote.REJECT, "不同意", "alice"))
        assertTrue(rejecting.store.instsOf("BK-1").any { it.activityId == "tB" && it.state == ActivityInstState.ACTIVE })
    }
}

/** FormBindingIr blocks 字段序列化回环（R13 词表载体；kover 排除面外的行为证词） */
class BlockRefIrTest {
    @Test
    fun `blocks 序列化回环——editable 两态保真`() {
        val binding =
            FormBindingIr(
                formKey = "f1",
                versionPolicy = VersionPolicyIr.FOLLOW_LATEST,
                blocks = listOf(BlockRefIr("apply-info"), BlockRefIr("approval-opinion", editable = true)),
            )
        val json = KJson.default.encodeToJsonElement(FormBindingIr.serializer(), binding)
        val back = KJson.default.decodeFromJsonElement(FormBindingIr.serializer(), json)
        assertEquals(binding, back)
        assertEquals(2, back.blocks.size)
        assertTrue(back.blocks[1].editable)
    }
}

/** INSTANCE_COMPLETED 事件发射锚（审批桥决策面事件源——事件词表接线位） */
class InstanceCompletedEventAnchorTest {
    @Test
    fun `实例完成发射 instance completed 事件`() {
        val harness = Harness(linearIr())
        harness.start()
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(harness.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
        assertTrue(harness.publisher.types().contains(FlowEventTypes.INSTANCE_COMPLETED))
    }
}
