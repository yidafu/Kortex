package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.ConditionIr
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.WaitReason
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelConfig
import dev.yidafu.kortex.flow.core.kernel.engine.AdvanceEngine
import dev.yidafu.kortex.flow.core.kernel.engine.DockOrPass
import dev.yidafu.kortex.flow.core.kernel.engine.DockResult
import dev.yidafu.kortex.flow.core.kernel.engine.EngineOps
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.flow.core.kernel.engine.NodeBehaviors
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeResolver
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeType
import dev.yidafu.kortex.flow.core.kernel.ports.AssignmentPort
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** 直连内核组件测试（ctx 手工构造；命令面 e2e 见 KernelCommandsTest） */
class KernelEngineTest {
    private fun harness(
        ir: ProcessIr,
        config: KernelConfig = KernelConfig(),
        assignment: AssignmentPort = FakeAssignment(),
        serviceTaskExecutor: dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort = FakeServiceTaskExecutor(),
    ): Harness = Harness(ir, config = config, assignment = assignment, serviceTaskExecutor = serviceTaskExecutor)

    private fun ctx(
        h: Harness,
        aggregate: ExecutionAggregate,
        command: FlowCommand = FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null),
    ): CommandContext = CommandContext(command, h.ir, 1, aggregate, h.deps)

    private fun rootAt(
        nodeKey: String,
        aggregate: ExecutionAggregate = ExecutionAggregate(null, TestRowIds()),
    ): Pair<ExecutionAggregate, ExecutionRow> {
        val root = aggregate.newRootExecution("BK-1", Harness.ACTOR, nodeKey, TEST_NOW)
        return aggregate to root
    }

    private fun started(h: Harness): Pair<ExecutionAggregate, ExecutionRow> {
        val (aggregate, root) = rootAt(h.ir.startOf(null)!!.key)
        val ctx = ctx(h, aggregate)
        AdvanceEngine.advance(ctx, root)
        ctx.events.flush()
        return aggregate to root
    }

    // ---- AdvanceEngine ----

    @Test
    fun `线性推进停靠用户任务并记录瞬态历史`() {
        val h = harness(linearIr())
        val (aggregate, root) = started(h)
        assertEquals("t1", root.activityId)
        assertEquals(1, aggregate.tasks.values.size)
        assertTrue(aggregate.hiActivities.any { it.activityId == "start" && it.enteredAt == it.completedAt })
    }

    @Test
    fun `候选查询组装 startedBy 缺位空串收口`() {
        val h = harness(linearIr())
        val (aggregate, root) = rootAt(h.ir.startOf(null)!!.key)
        root.startedBy = null // START 恒写 actor 的类型收口臂——缺位形态走 orEmpty 空串
        val ctx = ctx(h, aggregate)
        AdvanceEngine.advance(ctx, root)
        assertEquals("t1", root.activityId)
        assertEquals(1, aggregate.tasks.values.size)
        assertEquals(
            "alice",
            aggregate.tasks.values
                .single()
                .candidateUsers
                .single(),
        )
    }

    @Test
    fun `抵达 end 收尾实例完成`() {
        val h = harness(linearIr())
        val (aggregate, root) = started(h)
        root.activityId = "end"
        val ctx = ctx(h, aggregate)
        assertEquals(DockResult.InstanceCompleted, AdvanceEngine.advance(ctx, root))
        ctx.events.flush()
        assertEquals(dev.yidafu.kortex.flow.core.kernel.ExecutionState.COMPLETED, root.state)
        assertTrue(h.publisher.types().contains(FlowEventTypes.INSTANCE_COMPLETED))
    }

    @Test
    fun `收尾时其余活跃执行触发防御出口`() {
        val h = harness(forkJoinIr())
        val (aggregate, root) = started(h)
        aggregate.newChildExecution(root, ScopeType.PROCESS, "t1", TEST_NOW)
        root.activityId = "end"
        assertDefensive { AdvanceEngine.advance(ctx(h, aggregate), root) }
    }

    @Test
    fun `terminate end 全树终结`() {
        val ir =
            irOf(
                nodes =
                    listOf(
                        nodeOf("start", NodeType.START),
                        nodeOf("end", NodeType.END) { copy(terminate = true) },
                    ),
                edges = listOf(edgeOf("e1", "start", "end")),
            )
        val h = harness(ir)
        val (aggregate, root) = rootAt("start")
        val ctx = ctx(h, aggregate)
        assertEquals(DockResult.InstanceTerminated, AdvanceEngine.advance(ctx, root))
        ctx.events.flush()
        assertEquals(dev.yidafu.kortex.flow.core.kernel.ExecutionState.TERMINATED, root.state)
        assertTrue(h.publisher.types().contains(FlowEventTypes.INSTANCE_TERMINATED))
    }

    @Test
    fun `terminateInstance 预置已终结兄弟执行过滤臂`() {
        val h = harness(linearIr())
        val (aggregate, root) = rootAt("t1")
        val ctx = ctx(h, aggregate)
        // 预置已终结兄弟执行（filter F 臂——不再重复终值）
        val sibling = aggregate.newChildExecution(root, dev.yidafu.kortex.flow.core.kernel.engine.ScopeType.PROCESS, "t1", TEST_NOW)
        aggregate.endExecution(sibling, dev.yidafu.kortex.flow.core.kernel.ExecutionState.TERMINATED, TEST_NOW)
        assertEquals(
            DockResult.InstanceTerminated,
            ScopeResolver.terminateInstance(ctx, Trigger.FORCE_TERMINATE, FlowEventTypes.INSTANCE_TERMINATED),
        )
        ctx.events.flush()
        assertEquals(dev.yidafu.kortex.flow.core.kernel.ExecutionState.TERMINATED, root.state)
    }

    @Test
    fun `步数上界触发 40964`() {
        val chain =
            irOf(
                nodes =
                    listOf(
                        nodeOf("start", NodeType.START),
                        nodeOf("g1", NodeType.PARALLEL_GATEWAY),
                        nodeOf("g2", NodeType.PARALLEL_GATEWAY),
                        nodeOf("g3", NodeType.PARALLEL_GATEWAY),
                        nodeOf("end", NodeType.END),
                    ),
                edges =
                    listOf(
                        edgeOf("e1", "start", "g1"),
                        edgeOf("e2", "g1", "g2"),
                        edgeOf("e3", "g2", "g3"),
                        edgeOf("e4", "g3", "end"),
                    ),
            )
        val h = harness(chain, KernelConfig(maxAdvanceSteps = 2))
        val (aggregate, root) = rootAt("g1")
        val e = assertFailsWith<KortexException> { AdvanceEngine.advance(ctx(h, aggregate), root) }
        assertEquals(FlowErrorCodes.CONCURRENT_MODIFICATION.code, e.errorCode.code)
    }

    @Test
    fun `执行行缺当前活动键触发防御出口`() {
        val h = harness(linearIr())
        val (aggregate, root) = started(h)
        root.activityId = null
        assertDefensive { AdvanceEngine.advance(ctx(h, aggregate), root) }
    }

    @Test
    fun `IR 节点缺失触发防御出口`() {
        val h = harness(linearIr())
        val (aggregate, root) = started(h)
        root.activityId = "ghost"
        assertDefensive { AdvanceEngine.advance(ctx(h, aggregate), root) }
    }

    @Test
    fun `fork 派生子执行分别停靠`() {
        val h = harness(forkJoinIr())
        val (aggregate, root) = started(h)
        assertEquals("a", root.activityId)
        assertEquals(2, aggregate.executions.values.size)
        assertEquals(2, aggregate.tasks.values.size)
    }

    @Test
    fun `fork 子支抵达 terminate 即实例终结`() {
        val ir =
            irOf(
                nodes =
                    listOf(
                        nodeOf("start", NodeType.START),
                        nodeOf("fork", NodeType.PARALLEL_GATEWAY),
                        nodeOf("t1", NodeType.USER_TASK),
                        nodeOf("endTerm", NodeType.END) { copy(terminate = true) },
                    ),
                edges =
                    listOf(
                        edgeOf("e1", "start", "fork"),
                        edgeOf("e2", "fork", "t1"),
                        edgeOf("e3", "fork", "endTerm"),
                    ),
            )
        val h = harness(ir)
        val (aggregate, root) = rootAt("start")
        assertEquals(DockResult.InstanceTerminated, AdvanceEngine.advance(ctx(h, aggregate), root))
    }

    @Test
    fun `join 记账未满停靠满则放行并消耗等待分支`() {
        val h = harness(forkJoinIr())
        val (aggregate, root) = started(h)
        val child = aggregate.executions.values.first { !it.isRoot }
        root.activityId = "join"
        val ctx = ctx(h, aggregate)
        assertEquals(DockResult.Docked(WaitReason.JOIN), AdvanceEngine.advance(ctx, root))
        assertEquals(1, aggregate.activeJoinRecord("join")!!.arrivedCount)
        child.activityId = "join"
        assertEquals(DockResult.InstanceCompleted, AdvanceEngine.advance(ctx, child))
        assertEquals(dev.yidafu.kortex.flow.core.kernel.ExecutionState.COMPLETED, root.state)
        assertEquals(dev.yidafu.kortex.flow.core.kernel.ExecutionState.TERMINATED, child.state)
        assertNull(aggregate.activeJoinRecord("join"))
        val record = aggregate.instsOfNode("join").single { it.forkBase != null }
        assertEquals(dev.yidafu.kortex.flow.core.kernel.ActivityInstState.COMPLETED, record.state)
        assertEquals(0, record.arrivedCount)
    }

    @Test
    fun `排他网关首真与缺省两臂`() {
        val h = harness(gatewayIr("\${fieldA == true}"))
        val (aggregate, root) = started(h)
        assertEquals("tA", root.activityId)
        assertEquals(1, aggregate.tasks.values.size)

        val h2 = harness(gatewayIr("\${fieldA == false}"))
        val (aggregate2, root2) = started(h2)
        assertEquals("tB", root2.activityId)
        assertTrue(aggregate2.tasks.values.none { it.nodeKey == "tA" })
    }

    @Test
    fun `排他网关无真无默认触发防御出口`() {
        val ir =
            irOf(
                nodes =
                    listOf(
                        nodeOf("start", NodeType.START),
                        nodeOf("gw", NodeType.EXCLUSIVE_GATEWAY),
                        nodeOf("tA", NodeType.USER_TASK),
                        nodeOf("end", NodeType.END),
                    ),
                edges =
                    listOf(
                        edgeOf("e1", "start", "gw"),
                        edgeOf("e2", "gw", "tA", condition = ConditionIr(source = "\${fieldA == false}")),
                        edgeOf("e3", "tA", "end"),
                    ),
            )
        val h = harness(ir)
        val (aggregate, root) = rootAt("gw")
        assertDefensive { AdvanceEngine.advance(ctx(h, aggregate), root) }
    }

    @Test
    fun `中间定时捕获停靠并登记作业`() {
        val h = harness(timerIr())
        val (aggregate, root) = started(h)
        assertEquals("wait", root.activityId)
        val job = aggregate.jobs.values.single()
        assertEquals(JobState.READY, job.state)
        assertEquals(TEST_NOW + Duration.parseIsoString("PT10M"), job.dueAt)
    }

    @Test
    fun `子流程一次推进即完成实例`() {
        val h = harness(subprocessIr())
        val (aggregate, root) = started(h)
        assertEquals(dev.yidafu.kortex.flow.core.kernel.ExecutionState.COMPLETED, root.state)
        assertEquals(1, aggregate.instsOfNode("sp").size)
        assertTrue(aggregate.hiActivities.any { it.activityId == "spStart" })
    }

    @Test
    fun `子流程内任务停靠等待`() {
        val ir = spTaskIr()
        val h = harness(ir)
        val (aggregate, root) = rootAt("start")
        assertEquals(DockResult.Docked(WaitReason.SUBPROCESS), AdvanceEngine.advance(ctx(h, aggregate), root))
        assertEquals("sp", root.activityId)
        assertEquals(1, aggregate.tasks.values.size)
    }

    @Test
    fun `子流程收尾时其余内部执行触发防御出口`() {
        val h = harness(spTaskIr())
        val (aggregate, root) = rootAt("start")
        val ctx = ctx(h, aggregate)
        AdvanceEngine.advance(ctx, root)
        val scopeExec = aggregate.executions.values.first { it.scope == ScopeType.SUBPROCESS }
        val stray = aggregate.newChildExecution(scopeExec, ScopeType.SUBPROCESS, "spTask", TEST_NOW)
        // 已终结内部兄弟（filter F 臂——被 innerOthers 过滤）
        val deadStray = aggregate.newChildExecution(scopeExec, ScopeType.SUBPROCESS, "spTask", TEST_NOW)
        aggregate.endExecution(deadStray, dev.yidafu.kortex.flow.core.kernel.ExecutionState.TERMINATED, TEST_NOW)
        scopeExec.activityId = "spEnd"
        assertDefensive { AdvanceEngine.advance(ctx, scopeExec) }
        assertEquals("spTask", stray.activityId)
    }

    @Test
    fun `子流程收尾续外层推进`() {
        val h = harness(spTaskIr())
        val (aggregate, root) = rootAt("start")
        val ctx = ctx(h, aggregate)
        AdvanceEngine.advance(ctx, root)
        val scopeExec = aggregate.executions.values.first { it.scope == ScopeType.SUBPROCESS }
        val anchor = aggregate.instsOfNode("sp").single()
        // 直接收尾子流程作用域（等价内部 end 到点）：锚完成 + 外层推进停靠 end
        scopeExec.activityId = "spEnd"
        val result = AdvanceEngine.advance(ctx, scopeExec)
        assertEquals(DockResult.InstanceCompleted, result)
        assertEquals(dev.yidafu.kortex.flow.core.kernel.ActivityInstState.COMPLETED, anchor.state)
    }

    // ---- ScopeResolver ----

    @Test
    fun `打回目标作用域定位根与子流程`() {
        val h = harness(spTaskIr(t1 = true))
        val (aggregate, root) = started(h)
        val ctx = ctx(h, aggregate)
        assertEquals("t1", root.activityId)
        root.activityId = "sp"
        AdvanceEngine.advance(ctx, root)
        assertEquals(root.id, ScopeResolver.scopeOf(ctx, "t1").id)
        val scopeExec = aggregate.executions.values.first { it.scope == ScopeType.SUBPROCESS }
        assertEquals(scopeExec.id, ScopeResolver.scopeOf(ctx, "spTask").id)
        assertDefensive { ScopeResolver.scopeOf(ctx, "ghost") }
    }

    @Test
    fun `terminateInstance 强终全实例并留痕`() {
        val h = harness(linearIr())
        val (aggregate, root) = started(h)
        val ctx = ctx(h, aggregate)
        assertEquals(
            DockResult.InstanceTerminated,
            ScopeResolver.terminateInstance(ctx, Trigger.FORCE_TERMINATE, FlowEventTypes.INSTANCE_TERMINATED),
        )
        ctx.events.flush()
        assertEquals(dev.yidafu.kortex.flow.core.kernel.ExecutionState.TERMINATED, root.state)
        assertTrue(aggregate.transitionLogs.any { it.trigger == Trigger.FORCE_TERMINATE })
        assertTrue(h.publisher.types().contains(FlowEventTypes.INSTANCE_TERMINATED))
    }

    // ---- ServiceTaskBehavior（T1 serviceTask 卡——同步直执） ----

    @Test
    fun `服务任务同步直执推进停靠下游并留痕`() {
        val executor = FakeServiceTaskExecutor()
        val h = harness(serviceTaskIr(), serviceTaskExecutor = executor)
        val (aggregate, root) = started(h)
        assertEquals("t1", root.activityId, "服务任务瞬态穿越后停靠下游 userTask")
        val svcInst =
            aggregate.activityInsts.values.single { it.activityId == "svc" }
        assertEquals(dev.yidafu.kortex.flow.core.kernel.ActivityInstState.COMPLETED, svcInst.state)
        assertEquals(1, aggregate.hiActivities.count { it.activityId == "svc" }, "持久活动实例 hi 单记（不与瞬态历史双记）")
        val request = executor.requests.single()
        assertEquals("proc", request.defKey)
        assertEquals("svc", request.nodeKey)
        assertEquals("BK-1", request.businessKey)
        assertEquals(Harness.ACTOR, request.startedBy)
        assertTrue(h.publisher.types().contains(FlowEventTypes.SERVICE_EXECUTED))
        assertEquals(1, h.publisher.types().count { it == FlowEventTypes.ACTIVITY_COMPLETED }, "ACTIVITY_COMPLETED 保持单发")
    }

    @Test
    fun `服务任务成功携 outputs 留痕`() {
        val executor =
            FakeServiceTaskExecutor(
                listOf(
                    ServiceTaskResult(
                        success = true,
                        outputs = buildJsonObject { put("status", "ok") },
                    ),
                ),
            )
        val h = harness(serviceTaskIr(), serviceTaskExecutor = executor)
        started(h)
        val payload =
            h.publisher.events
                .last { it.eventType == FlowEventTypes.SERVICE_EXECUTED }
                .payload!!
        assertEquals("SPI", payload.jsonObject["carrier"]?.jsonPrimitive?.content)
        assertEquals(true, payload.jsonObject["success"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(
            "ok",
            payload.jsonObject["outputs"]
                ?.jsonObject
                ?.get("status")
                ?.jsonPrimitive
                ?.content,
        )
    }

    @Test
    fun `服务任务失败 CONTINUE 不阻塞走默认出线`() {
        val executor =
            FakeServiceTaskExecutor(
                listOf(
                    ServiceTaskResult(false, error = "http-500"),
                ),
            )
        val h = harness(serviceTaskIr(), serviceTaskExecutor = executor)
        val (_, root) = started(h)
        assertEquals("t1", root.activityId, "CONTINUE = 告警 + 沿默认出线不阻塞")
        val payload =
            h.publisher.events
                .last { it.eventType == FlowEventTypes.SERVICE_EXECUTED }
                .payload!!
        assertEquals(false, payload.jsonObject["success"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("http-500", payload.jsonObject["error"]?.jsonPrimitive?.content)
    }

    @Test
    fun `服务任务失败无错误消息落兜底文案`() {
        val executor =
            FakeServiceTaskExecutor(
                listOf(
                    ServiceTaskResult(false),
                ),
            )
        val h = harness(serviceTaskIr(), serviceTaskExecutor = executor)
        started(h)
        val payload =
            h.publisher.events
                .last { it.eventType == FlowEventTypes.SERVICE_EXECUTED }
                .payload!!
        assertEquals("service-task-failed", payload.jsonObject["error"]?.jsonPrimitive?.content)
    }

    @Test
    fun `服务任务直连 end 实例完成传播`() {
        val h = harness(serviceTaskIr(svcEndDirect = true))
        val (aggregate, root) = rootAt("start")
        val ctx = ctx(h, aggregate)
        assertEquals(DockResult.InstanceCompleted, AdvanceEngine.advance(ctx, root))
        ctx.events.flush()
        assertEquals(dev.yidafu.kortex.flow.core.kernel.ExecutionState.COMPLETED, root.state)
    }

    @Test
    fun `服务任务出边恒一防御`() {
        val ir =
            irOf(
                nodes =
                    listOf(
                        nodeOf("start", NodeType.START),
                        nodeOf("svc", NodeType.SERVICE_TASK) {
                            copy(
                                serviceTask =
                                    dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr(
                                        dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr.SPI,
                                        spiTypeKey = "noop",
                                    ),
                            )
                        },
                        nodeOf("t1", NodeType.USER_TASK),
                        nodeOf("t2", NodeType.USER_TASK),
                        nodeOf("end", NodeType.END),
                    ),
                edges =
                    listOf(
                        edgeOf("e1", "start", "svc"),
                        edgeOf("e2", "svc", "t1"),
                        edgeOf("e3", "svc", "t2"),
                        edgeOf("e4", "t1", "end"),
                        edgeOf("e5", "t2", "end"),
                    ),
            )
        val h = harness(ir)
        val (aggregate, root) = rootAt("start")
        assertDefensive { AdvanceEngine.advance(ctx(h, aggregate), root) }
    }

    @Test
    fun `服务任务缺扩展防御`() {
        val ir =
            irOf(
                nodes =
                    listOf(
                        nodeOf("start", NodeType.START),
                        nodeOf("svc", NodeType.SERVICE_TASK),
                        nodeOf("end", NodeType.END),
                    ),
                edges = listOf(edgeOf("e1", "start", "svc"), edgeOf("e2", "svc", "end")),
            )
        val h = harness(ir)
        val (aggregate, root) = rootAt("start")
        assertDefensive { AdvanceEngine.advance(ctx(h, aggregate), root) }
    }

    // ---- NodeBehaviors 防御臂 ----

    @Test
    fun `行为防御臂逐一`() {
        // 每臂独立聚合（防御臂抛出时可能已落行——timer 非法时长在实例创建后抛，残行不得跨臂可见）
        val emptyIr = irOf(nodes = listOf(nodeOf("start", NodeType.START), nodeOf("end", NodeType.END)), edges = emptyList())
        val h2 = Harness(emptyIr)
        val (agg2, root2) = rootAt("start")
        assertDefensive { NodeBehaviors.of(NodeType.START).enter(ctx(h2, agg2), emptyIr.node("start")!!, root2) }

        val h3 = harness(linearIr(), assignment = FakeAssignment(default = emptyList()))
        val (agg3, root3) = rootAt("start")
        assertDefensive40950 { NodeBehaviors.of(NodeType.USER_TASK).enter(ctx(h3, agg3), h3.ir.node("t1")!!, root3) }

        val miNoApproval =
            miIr(approvalAll()).let { d ->
                d.copy(
                    nodes =
                        d.nodes.map {
                            if (it.key ==
                                "mi"
                            ) {
                                it.copy(approval = null)
                            } else {
                                it
                            }
                        },
                )
            }
        val h4 = Harness(miNoApproval)
        val (agg4, root4) = rootAt("start")
        assertDefensive { NodeBehaviors.of(NodeType.MI_TASK).enter(ctx(h4, agg4), miNoApproval.node("mi")!!, root4) }

        val h5 = harness(miIr(approvalAll()), assignment = FakeAssignment(default = emptyList()))
        val (agg5, root5) = rootAt("start")
        assertDefensive40950 { NodeBehaviors.of(NodeType.MI_TASK).enter(ctx(h5, agg5), h5.ir.node("mi")!!, root5) }

        val timerNoDur = timerIr().let { d -> d.copy(nodes = d.nodes.map { if (it.key == "wait") it.copy(timer = null) else it }) }
        val h6 = Harness(timerNoDur)
        val (agg6, root6) = rootAt("start")
        assertDefensive { NodeBehaviors.of(NodeType.INTERMEDIATE_TIMER).enter(ctx(h6, agg6), timerNoDur.node("wait")!!, root6) }

        val timerBadDur =
            timerIr().let { d ->
                d.copy(
                    nodes =
                        d.nodes.map {
                            if (it.key ==
                                "wait"
                            ) {
                                it.copy(
                                    timer =
                                        dev.yidafu.kortex.flow.core.definition.ir
                                            .TimerIr("bogus"),
                                )
                            } else {
                                it
                            }
                        },
                )
            }
        val h7 = Harness(timerBadDur)
        val (agg7, root7) = rootAt("start")
        assertDefensive { NodeBehaviors.of(NodeType.INTERMEDIATE_TIMER).enter(ctx(h7, agg7), timerBadDur.node("wait")!!, root7) }

        val h8 = harness(boundaryIr())
        val (agg8, root8) = rootAt("start")
        assertDefensive { NodeBehaviors.of(NodeType.BOUNDARY_TIMER).enter(ctx(h8, agg8), h8.ir.node("bd")!!, root8) }

        val spNoStart = subprocessIr().let { d -> d.copy(nodes = d.nodes.filter { it.key != "spStart" }) }
        val h9 = Harness(spNoStart)
        val (agg9, root9) = rootAt("start")
        assertDefensive { NodeBehaviors.of(NodeType.SUBPROCESS).enter(ctx(h9, agg9), spNoStart.node("sp")!!, root9) }

        val gwNoOut =
            irOf(
                nodes = listOf(nodeOf("start", NodeType.START), nodeOf("g", NodeType.PARALLEL_GATEWAY), nodeOf("end", NodeType.END)),
                edges = listOf(edgeOf("e1", "start", "g")),
            )
        val h10 = Harness(gwNoOut)
        val (agg10, root10) = rootAt("start")
        assertDefensive { NodeBehaviors.of(NodeType.PARALLEL_GATEWAY).enter(ctx(h10, agg10), gwNoOut.node("g")!!, root10) }

        val hEnd = harness(linearIr())
        val (aggEnd, rootEnd) = rootAt("start")
        assertEquals(
            DockOrPass.Complete(false),
            NodeBehaviors.of(NodeType.END).enter(ctx(hEnd, aggEnd), linearIr().node("end")!!, rootEnd),
        )
        assertEquals(
            DockOrPass.Complete(true),
            NodeBehaviors.of(NodeType.END).enter(ctx(hEnd, aggEnd), linearIr().node("end")!!.copy(terminate = true), rootEnd),
        )
    }

    // ---- EngineOps ----

    @Test
    fun `收敛式各策略`() {
        fun parent(): dev.yidafu.kortex.flow.core.kernel.engine.ActivityInstRow =
            dev.yidafu.kortex.flow.core.kernel.engine
                .ActivityInstRow(
                    id = 1,
                    instanceId = "BK-1",
                    executionId = 1,
                    activityId = "mi",
                    miRole = MiRole.PARENT,
                    enteredAt = TEST_NOW,
                ).apply {
                    miTotal = 3
                    miCompleted = 1
                    miReject = 0
                    miActive = 2
                }

        val all = parent()
        assertFalse(EngineOps.converged(ApprovalIr(ApprovalPolicyIr.ALL), all))
        all.miCompleted = 3
        assertTrue(EngineOps.converged(ApprovalIr(ApprovalPolicyIr.ALL), all))
        all.miCompleted = 1
        all.miReject = 1
        assertTrue(EngineOps.converged(ApprovalIr(ApprovalPolicyIr.ALL), all))

        val anyRow = parent()
        anyRow.miCompleted = 0
        assertFalse(EngineOps.converged(ApprovalIr(ApprovalPolicyIr.ANY), anyRow))
        anyRow.miCompleted = 1
        assertTrue(EngineOps.converged(ApprovalIr(ApprovalPolicyIr.ANY), anyRow))

        val m2 = parent()
        assertFalse(EngineOps.converged(ApprovalIr(ApprovalPolicyIr.M_OF_N, m = 2), m2))
        m2.miCompleted = 2
        assertTrue(EngineOps.converged(ApprovalIr(ApprovalPolicyIr.M_OF_N, m = 2), m2))
        m2.miCompleted = 0
        m2.miReject = 2
        assertTrue(EngineOps.converged(ApprovalIr(ApprovalPolicyIr.M_OF_N, m = 2), m2))
        assertDefensive { EngineOps.converged(ApprovalIr(ApprovalPolicyIr.M_OF_N, m = null), m2) }
    }

    @Test
    fun `回执 outcome 与 wait 片段`() {
        assertEquals("DOCKED", EngineOps.outcomeOf(null))
        assertEquals("INSTANCE_COMPLETED", EngineOps.outcomeOf(DockResult.InstanceCompleted))
        assertEquals("INSTANCE_TERMINATED", EngineOps.outcomeOf(DockResult.InstanceTerminated))
        assertEquals("DOCKED", EngineOps.outcomeOf(DockResult.Docked(WaitReason.JOIN)))
        assertEquals("USER_TASK", EngineOps.waitOf(null))
        assertEquals("JOIN", EngineOps.waitOf(DockResult.Docked(WaitReason.JOIN)))
        assertEquals("USER_TASK", EngineOps.waitOf(DockResult.InstanceCompleted))
    }

    @Test
    fun `cancelSet 应用取消与事件`() {
        val h = harness(linearIr())
        val aggregate = ExecutionAggregate(null, TestRowIds())
        val ctx = ctx(h, aggregate)
        val root = aggregate.newRootExecution("BK-1", Harness.ACTOR, "t1", TEST_NOW)
        val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
        aggregate.newTask(inst, "t1", listOf("alice"))
        val job = aggregate.newBoundaryJob("bd", "t1", TEST_NOW, null, true)
        EngineOps.cancelSet(ctx, aggregate.activeInScope(root.id), TaskState.CANCELLED_BY_REJECT_SCOPE)
        ctx.events.flush()
        assertEquals(
            TaskState.CANCELLED_BY_REJECT_SCOPE,
            ctx.aggregate.tasks.values
                .single()
                .state,
        )
        assertEquals(JobState.DONE, job.state)
        assertTrue(h.publisher.types().contains(FlowEventTypes.ACTIVITY_CANCELLED))
    }

    private fun spTaskIr(t1: Boolean = false): ProcessIr =
        irOf(
            nodes =
                buildList {
                    add(nodeOf("start", NodeType.START))
                    if (t1) add(nodeOf("t1", NodeType.USER_TASK))
                    add(nodeOf("sp", NodeType.SUBPROCESS))
                    add(nodeOf("spStart", NodeType.START, parentKey = "sp"))
                    add(nodeOf("spTask", NodeType.USER_TASK, parentKey = "sp"))
                    add(nodeOf("spEnd", NodeType.END, parentKey = "sp"))
                    add(nodeOf("end", NodeType.END))
                },
            edges =
                buildList {
                    if (t1) add(edgeOf("e0", "start", "t1"))
                    add(edgeOf(if (t1) "e1" else "e1x", if (t1) "t1" else "start", "sp"))
                    add(edgeOf("se1", "spStart", "spTask"))
                    add(edgeOf("se2", "spTask", "spEnd"))
                    add(edgeOf("e2", "sp", "end"))
                },
        )

    private fun assertDefensive(block: () -> Unit) {
        val e = assertFailsWith<KortexException> { block() }
        assertEquals(FlowErrorCodes.KERNEL_DEFENSIVE.code, e.errorCode.code)
    }

    private fun assertDefensive40950(block: () -> Unit) {
        val e = assertFailsWith<KortexException> { block() }
        assertEquals(FlowErrorCodes.OPERATION_NOT_ALLOWED.code, e.errorCode.code)
    }
}
