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
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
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
class TaskFormHookTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("onTaskCreated——seed 产物落任务行 seedJson 且钩子收任务上下文") {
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
            created.size shouldBe 1
            created.single().nodeKey shouldBe "t1"
            created.single().defKey shouldBe "proc"
            created.single().candidateUsers shouldBe listOf("alice")
            created.single().taskId shouldBe task.id
            task.seedJson.shouldNotBeNull()
            (
                task.seedJson
                    ?.jsonObject
                    ?.get("seedFor")
                    ?.let { (it as JsonPrimitive).content }
            ) shouldBe "t1"
        }

        test("onTaskSubmit——veto 抛出整命令回滚且任务停留原状态") {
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
                shouldThrow<KortexException> {
                    harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
                }
            ex.errorCode.code shouldBe 40968
            // 任务停留 CREATED（整命令回滚——聚合内存态不落库）
            harness.store.singleTask("BK-1").state shouldBe TaskState.CREATED
            submitted.size shouldBe 1
            submitted.single().nodeKey shouldBe "t1"
        }

        test("onTaskSubmit——非 veto 路径放行且完成推进") {
            val hook =
                object : TaskFormHook {
                    override fun onTaskSubmit(ctx: TaskHookContext) = Unit
                }
            val harness = Harness(linearIr(), taskHook = hook)
            harness.start()
            val task = harness.store.singleTask("BK-1")
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
            harness.store.singleTask("BK-1").state shouldBe TaskState.COMPLETED
        }

        test("钩子缺省——无 seedJson 写入且任务照常完成") {
            val harness = Harness(linearIr())
            // 原 `assertNull(harness.deps.taskHook)` 读回的是替身自己传入的缺省值（KernelDeps 端口束 data class
            // ——CommandDispatcher.kt:59 `val taskHook: TaskFormHook? = null`），无生产参与 → 删。
            // 真实观察面 = 下方 seedJson 为空：生产仅在钩子非空时写 seed（NodeBehaviors.kt:130-140），
            // 钩子缺省即无写入；「零挂点开销」是性能声称，无断言可支撑，已从用例名移除。
            harness.start()
            val task = harness.store.singleTask("BK-1")
            task.seedJson.shouldBeNull()
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
            harness.store.singleTask("BK-1").state shouldBe TaskState.COMPLETED
        }
    })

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

/** 投影感知求值替身：解析 `task.votes[0] == 'APPROVE'` 形比较（UEL 翻译后子集，测试面直译） */
internal val VOTE_EVALUATOR: ConditionEvaluatorPort =
    ConditionEvaluatorPort { source, projection ->
        val match = Regex("(\\w+)\\.(\\w+)\\s*\\[\\s*0\\s*]\\s*==\\s*'(\\w+)'").find(source) ?: return@ConditionEvaluatorPort false
        val (section, key, expected) = match.destructured
        val sectionObj = projection[section] as? JsonObject ?: return@ConditionEvaluatorPort false
        val arr = sectionObj[key] as? JsonArray ?: return@ConditionEvaluatorPort false
        (arr.firstOrNull() as? JsonPrimitive)?.content == expected
    }

/** FL8 瞬态节点票面回退：网关求值 `task.votes` 回退实例级已完成票面 */
class GatewayVoteFallbackTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("网关条件读实例级票面——APPROVE 走真值边") {
            val approving = gatewayHarness()
            approving.start()
            approving.dispatcher.dispatch(FlowCommand.TaskComplete(approving.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
            (approving.store.instsOf("BK-1").any { it.activityId == "tA" && it.state == ActivityInstState.ACTIVE }).shouldBeTrue()
        }

        test("网关条件读实例级票面——REJECT 走默认边") {
            val rejecting = gatewayHarness()
            rejecting.start()
            rejecting.dispatcher.dispatch(FlowCommand.TaskComplete(rejecting.store.singleTask("BK-1").id, Vote.REJECT, "不同意", "alice"))
            (rejecting.store.instsOf("BK-1").any { it.activityId == "tB" && it.state == ActivityInstState.ACTIVE }).shouldBeTrue()
        }
    })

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

/** FormBindingIr blocks 字段序列化回环（R13 词表载体；kover 排除面外的行为证词） */
class BlockRefIrTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("blocks 序列化回环——editable 两态保真") {
            val binding =
                FormBindingIr(
                    formKey = "f1",
                    versionPolicy = VersionPolicyIr.FOLLOW_LATEST,
                    blocks = listOf(BlockRefIr("apply-info"), BlockRefIr("approval-opinion", editable = true)),
                )
            val json = KJson.default.encodeToJsonElement(FormBindingIr.serializer(), binding)
            val back = KJson.default.decodeFromJsonElement(FormBindingIr.serializer(), json)
            back shouldBe binding
            back.blocks.size shouldBe 2
            back.blocks[1].editable.shouldBeTrue()
        }
    })

/** INSTANCE_COMPLETED 事件发射锚（审批桥决策面事件源——事件词表接线位） */
class InstanceCompletedEventAnchorTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("实例完成发射 instance completed 事件") {
            val harness = Harness(linearIr())
            harness.start()
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(harness.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
            harness.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_COMPLETED)
                .shouldBeTrue()
        }
    })
