package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.ConditionIr
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr
import dev.yidafu.kortex.flow.core.definition.ir.TimerIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.WaitReason
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelConfig
import dev.yidafu.kortex.flow.core.kernel.engine.ActivityInstRow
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
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskResult
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** 直连内核组件测试（ctx 手工构造；命令面 e2e 见 KernelCommandsTest） */
class KernelEngineTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // ---- AdvanceEngine ----

        test("线性推进停靠用户任务并记录瞬态历史") {
            val h = harness(linearIr())
            val (aggregate, root) = started(h)
            root.activityId shouldBe "t1"
            aggregate.tasks.values.size shouldBe 1
            (aggregate.hiActivities.any { it.activityId == "start" && it.enteredAt == it.completedAt }).shouldBeTrue()
        }

        test("候选查询组装 startedBy 缺位收口为空串") {
            // 共享替身 FakeAssignment 只按 node.key 取候选（FlowFixtures.kt:488
            // `byNode[query.node.key] ?: default`），完全忽略 `query.initiator`——在该替身下
            // 「startedBy 缺位收口」无任何可观察面（原用例即名实不符）。
            // 就地换成本地记录端口（**不改共享替身**，避免波及其它用例）：返回值与 FakeAssignment 缺省一致，
            // 只额外记录生产组装出的 initiator。
            val seen = mutableListOf<String>()
            val probe =
                AssignmentPort { query ->
                    seen.add(query.initiator)
                    listOf("alice")
                }
            val h = harness(linearIr(), assignment = probe)
            val (aggregate, root) = rootAt(h.ir.startOf(null)!!.key)
            root.startedBy = null // I7 违例形态：START 恒写 actor，此处构造缺位以走类型收口臂
            val ctx = ctx(h, aggregate)
            AdvanceEngine.advance(ctx, root)
            root.activityId shouldBe "t1"
            aggregate.tasks.values.size shouldBe 1
            (
                aggregate.tasks.values
                    .single()
                    .candidateUsers
                    .single()
            ) shouldBe "alice"
            // 生产收口面单点：initiator = `ctx.aggregate.root().startedBy.orEmpty()`（NodeBehaviors.kt:106-110）
            // → startedBy 为 null 时组装出空串，且线性 IR 下 userTask 恰一次解析。
            seen.size shouldBe 1
            seen.single() shouldBe ""
        }

        test("抵达 end 收尾实例完成") {
            val h = harness(linearIr())
            val (aggregate, root) = started(h)
            root.activityId = "end"
            val ctx = ctx(h, aggregate)
            AdvanceEngine.advance(ctx, root) shouldBe DockResult.InstanceCompleted
            ctx.events.flush()
            root.state shouldBe ExecutionState.COMPLETED
            h.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_COMPLETED)
                .shouldBeTrue()
        }

        test("收尾时其余活跃执行触发防御出口") {
            val h = harness(forkJoinIr())
            val (aggregate, root) = started(h)
            aggregate.newChildExecution(root, ScopeType.PROCESS, "t1", TEST_NOW)
            root.activityId = "end"
            assertDefensive { AdvanceEngine.advance(ctx(h, aggregate), root) }
        }

        test("terminate end 全树终结") {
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
            AdvanceEngine.advance(ctx, root) shouldBe DockResult.InstanceTerminated
            ctx.events.flush()
            root.state shouldBe ExecutionState.TERMINATED
            h.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_TERMINATED)
                .shouldBeTrue()
        }

        test("terminateInstance 混合终态执行集下终结活跃根") {
            val h = harness(linearIr())
            val (aggregate, root) = rootAt("t1")
            val ctx = ctx(h, aggregate)
            // 预置已终结兄弟执行（混合终态输入）
            val sibling = aggregate.newChildExecution(root, ScopeType.PROCESS, "t1", TEST_NOW)
            aggregate.endExecution(sibling, ExecutionState.TERMINATED, TEST_NOW)
            ScopeResolver.terminateInstance(ctx, Trigger.FORCE_TERMINATE, FlowEventTypes.INSTANCE_TERMINATED) shouldBe
                DockResult.InstanceTerminated
            ctx.events.flush()
            root.state shouldBe ExecutionState.TERMINATED
            // 缺口登记：原用例名声称的「filter F 臂」（ScopeResolver.kt:101 `.filter { !it.isTerminal }`）无可观察面——
            // 对该兄弟行再走一次 endExecution(TERMINATED, TEST_NOW) 与跳过它在行面上逐字段同值（钉钟下 endedAt 同刻、
            // rev 不在 endExecution 内变；ExecutionAggregate.kt:392-402），差异只在私有脏行表与 flush 后的 rev。
            // 故本用例只钉可观察面：返回值 InstanceTerminated + 活跃根被执行终值 TERMINATED（ScopeResolver.kt:100-102），
            // 「过滤臂」声称已从用例名移除。
        }

        test("步数上界触发 40964") {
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
            val e = shouldThrow<KortexException> { AdvanceEngine.advance(ctx(h, aggregate), root) }
            e.errorCode.code shouldBe FlowErrorCodes.CONCURRENT_MODIFICATION.code
        }

        test("执行行缺当前活动键触发防御出口") {
            val h = harness(linearIr())
            val (aggregate, root) = started(h)
            root.activityId = null
            assertDefensive { AdvanceEngine.advance(ctx(h, aggregate), root) }
        }

        test("IR 节点缺失触发防御出口") {
            val h = harness(linearIr())
            val (aggregate, root) = started(h)
            root.activityId = "ghost"
            assertDefensive { AdvanceEngine.advance(ctx(h, aggregate), root) }
        }

        test("fork 派生子执行分别停靠") {
            val h = harness(forkJoinIr())
            val (aggregate, root) = started(h)
            root.activityId shouldBe "a"
            aggregate.executions.values.size shouldBe 2
            aggregate.tasks.values.size shouldBe 2
        }

        test("fork 子支抵达 terminate 即实例终结") {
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
            AdvanceEngine.advance(ctx(h, aggregate), root) shouldBe DockResult.InstanceTerminated
        }

        test("join 记账未满停靠满则放行并消耗等待分支") {
            val h = harness(forkJoinIr())
            val (aggregate, root) = started(h)
            val child = aggregate.executions.values.first { !it.isRoot }
            root.activityId = "join"
            val ctx = ctx(h, aggregate)
            AdvanceEngine.advance(ctx, root) shouldBe DockResult.Docked(WaitReason.JOIN)
            (aggregate.activeJoinRecord("join")!!.arrivedCount) shouldBe 1
            child.activityId = "join"
            AdvanceEngine.advance(ctx, child) shouldBe DockResult.InstanceCompleted
            root.state shouldBe ExecutionState.COMPLETED
            child.state shouldBe ExecutionState.TERMINATED
            aggregate.activeJoinRecord("join").shouldBeNull()
            val record = aggregate.instsOfNode("join").single { it.forkBase != null }
            record.state shouldBe ActivityInstState.COMPLETED
            record.arrivedCount shouldBe 0
        }

        test("排他网关首真与缺省两臂") {
            val h = harness(gatewayIr("\${fieldA == true}"))
            val (aggregate, root) = started(h)
            root.activityId shouldBe "tA"
            aggregate.tasks.values.size shouldBe 1

            val h2 = harness(gatewayIr("\${fieldA == false}"))
            val (aggregate2, root2) = started(h2)
            root2.activityId shouldBe "tB"
            (aggregate2.tasks.values.none { it.nodeKey == "tA" }).shouldBeTrue()
        }

        test("排他网关无真无默认触发防御出口") {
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

        test("中间定时捕获停靠并登记作业") {
            val h = harness(timerIr())
            val (aggregate, root) = started(h)
            root.activityId shouldBe "wait"
            val job = aggregate.jobs.values.single()
            job.state shouldBe JobState.READY
            job.dueAt shouldBe (TEST_NOW + Duration.parseIsoString("PT10M"))
        }

        test("子流程一次推进即完成实例") {
            val h = harness(subprocessIr())
            val (aggregate, root) = started(h)
            root.state shouldBe ExecutionState.COMPLETED
            aggregate.instsOfNode("sp").size shouldBe 1
            (aggregate.hiActivities.any { it.activityId == "spStart" }).shouldBeTrue()
        }

        test("子流程内任务停靠等待") {
            val ir = spTaskIr()
            val h = harness(ir)
            val (aggregate, root) = rootAt("start")
            AdvanceEngine.advance(ctx(h, aggregate), root) shouldBe DockResult.Docked(WaitReason.SUBPROCESS)
            root.activityId shouldBe "sp"
            aggregate.tasks.values.size shouldBe 1
        }

        test("子流程收尾时其余内部执行触发防御出口") {
            val h = harness(spTaskIr())
            val (aggregate, root) = rootAt("start")
            val ctx = ctx(h, aggregate)
            AdvanceEngine.advance(ctx, root)
            val scopeExec = aggregate.executions.values.first { it.scope == ScopeType.SUBPROCESS }
            val stray = aggregate.newChildExecution(scopeExec, ScopeType.SUBPROCESS, "spTask", TEST_NOW)
            // 已终结内部兄弟（filter F 臂——被 innerOthers 过滤）
            val deadStray = aggregate.newChildExecution(scopeExec, ScopeType.SUBPROCESS, "spTask", TEST_NOW)
            aggregate.endExecution(deadStray, ExecutionState.TERMINATED, TEST_NOW)
            scopeExec.activityId = "spEnd"
            assertDefensive { AdvanceEngine.advance(ctx, scopeExec) }
            stray.activityId shouldBe "spTask"
        }

        test("子流程收尾续外层推进") {
            val h = harness(spTaskIr())
            val (aggregate, root) = rootAt("start")
            val ctx = ctx(h, aggregate)
            AdvanceEngine.advance(ctx, root)
            val scopeExec = aggregate.executions.values.first { it.scope == ScopeType.SUBPROCESS }
            val anchor = aggregate.instsOfNode("sp").single()
            // 直接收尾子流程作用域（等价内部 end 到点）：锚完成 + 外层推进停靠 end
            scopeExec.activityId = "spEnd"
            val result = AdvanceEngine.advance(ctx, scopeExec)
            result shouldBe DockResult.InstanceCompleted
            anchor.state shouldBe ActivityInstState.COMPLETED
        }

        // ---- ScopeResolver ----

        test("打回目标作用域定位根与子流程") {
            val h = harness(spTaskIr(t1 = true))
            val (aggregate, root) = started(h)
            val ctx = ctx(h, aggregate)
            root.activityId shouldBe "t1"
            root.activityId = "sp"
            AdvanceEngine.advance(ctx, root)
            ScopeResolver.scopeOf(ctx, "t1").id shouldBe root.id
            val scopeExec = aggregate.executions.values.first { it.scope == ScopeType.SUBPROCESS }
            ScopeResolver.scopeOf(ctx, "spTask").id shouldBe scopeExec.id
            assertDefensive { ScopeResolver.scopeOf(ctx, "ghost") }
        }

        test("terminateInstance 强终全实例并留痕") {
            val h = harness(linearIr())
            val (aggregate, root) = started(h)
            val ctx = ctx(h, aggregate)
            ScopeResolver.terminateInstance(ctx, Trigger.FORCE_TERMINATE, FlowEventTypes.INSTANCE_TERMINATED) shouldBe
                DockResult.InstanceTerminated
            ctx.events.flush()
            root.state shouldBe ExecutionState.TERMINATED
            (aggregate.transitionLogs.any { it.trigger == Trigger.FORCE_TERMINATE }).shouldBeTrue()
            h.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_TERMINATED)
                .shouldBeTrue()
        }

        // ---- ServiceTaskBehavior（T1 serviceTask 卡——同步直执） ----

        test("服务任务同步直执推进停靠下游并留痕") {
            val executor = FakeServiceTaskExecutor()
            val h = harness(serviceTaskIr(), serviceTaskExecutor = executor)
            val (aggregate, root) = started(h)
            withClue("服务任务瞬态穿越后停靠下游 userTask") { root.activityId shouldBe "t1" }
            val svcInst =
                aggregate.activityInsts.values.single { it.activityId == "svc" }
            svcInst.state shouldBe ActivityInstState.COMPLETED
            withClue("持久活动实例 hi 单记（不与瞬态历史双记）") { (aggregate.hiActivities.count { it.activityId == "svc" }) shouldBe 1 }
            val request = executor.requests.single()
            request.defKey shouldBe "proc"
            request.nodeKey shouldBe "svc"
            request.businessKey shouldBe "BK-1"
            request.startedBy shouldBe Harness.ACTOR
            h.publisher
                .types()
                .contains(FlowEventTypes.SERVICE_EXECUTED)
                .shouldBeTrue()
            withClue("ACTIVITY_COMPLETED 保持单发") { (h.publisher.types().count { it == FlowEventTypes.ACTIVITY_COMPLETED }) shouldBe 1 }
        }

        test("服务任务成功携 outputs 留痕") {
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
            payload.jsonObject["carrier"]?.jsonPrimitive?.content shouldBe "SPI"
            payload.jsonObject["success"]?.jsonPrimitive?.booleanOrNull shouldBe true
            (
                payload.jsonObject["outputs"]
                    ?.jsonObject
                    ?.get("status")
                    ?.jsonPrimitive
                    ?.content
            ) shouldBe "ok"
        }

        test("服务任务失败 CONTINUE 不阻塞走默认出线") {
            val executor =
                FakeServiceTaskExecutor(
                    listOf(
                        ServiceTaskResult(false, error = "http-500"),
                    ),
                )
            val h = harness(serviceTaskIr(), serviceTaskExecutor = executor)
            val (_, root) = started(h)
            withClue("CONTINUE = 告警 + 沿默认出线不阻塞") { root.activityId shouldBe "t1" }
            val payload =
                h.publisher.events
                    .last { it.eventType == FlowEventTypes.SERVICE_EXECUTED }
                    .payload!!
            payload.jsonObject["success"]?.jsonPrimitive?.booleanOrNull shouldBe false
            payload.jsonObject["error"]?.jsonPrimitive?.content shouldBe "http-500"
        }

        test("服务任务失败无错误消息落兜底文案") {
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
            payload.jsonObject["error"]?.jsonPrimitive?.content shouldBe "service-task-failed"
        }

        test("服务任务直连 end 实例完成传播") {
            val h = harness(serviceTaskIr(svcEndDirect = true))
            val (aggregate, root) = rootAt("start")
            val ctx = ctx(h, aggregate)
            AdvanceEngine.advance(ctx, root) shouldBe DockResult.InstanceCompleted
            ctx.events.flush()
            root.state shouldBe ExecutionState.COMPLETED
        }

        test("服务任务出边恒一防御") {
            val ir =
                irOf(
                    nodes =
                        listOf(
                            nodeOf("start", NodeType.START),
                            nodeOf("svc", NodeType.SERVICE_TASK) {
                                copy(
                                    serviceTask =
                                        ServiceTaskIr(
                                            ServiceTaskCarrierIr.SPI,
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

        test("服务任务缺扩展防御") {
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

        test("行为防御臂逐一") {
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
                                            TimerIr("bogus"),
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
            NodeBehaviors.of(NodeType.END).enter(ctx(hEnd, aggEnd), linearIr().node("end")!!, rootEnd) shouldBe DockOrPass.Complete(false)
            NodeBehaviors.of(NodeType.END).enter(ctx(hEnd, aggEnd), linearIr().node("end")!!.copy(terminate = true), rootEnd) shouldBe
                DockOrPass.Complete(true)
        }

        // ---- EngineOps ----

        test("收敛式各策略") {
            fun parent(): ActivityInstRow =
                ActivityInstRow(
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
            EngineOps.converged(ApprovalIr(ApprovalPolicyIr.ALL), all).shouldBeFalse()
            all.miCompleted = 3
            EngineOps.converged(ApprovalIr(ApprovalPolicyIr.ALL), all).shouldBeTrue()
            all.miCompleted = 1
            all.miReject = 1
            EngineOps.converged(ApprovalIr(ApprovalPolicyIr.ALL), all).shouldBeTrue()

            val anyRow = parent()
            anyRow.miCompleted = 0
            EngineOps.converged(ApprovalIr(ApprovalPolicyIr.ANY), anyRow).shouldBeFalse()
            anyRow.miCompleted = 1
            EngineOps.converged(ApprovalIr(ApprovalPolicyIr.ANY), anyRow).shouldBeTrue()

            val m2 = parent()
            EngineOps.converged(ApprovalIr(ApprovalPolicyIr.M_OF_N, m = 2), m2).shouldBeFalse()
            m2.miCompleted = 2
            EngineOps.converged(ApprovalIr(ApprovalPolicyIr.M_OF_N, m = 2), m2).shouldBeTrue()
            m2.miCompleted = 0
            m2.miReject = 2
            EngineOps.converged(ApprovalIr(ApprovalPolicyIr.M_OF_N, m = 2), m2).shouldBeTrue()
            assertDefensive { EngineOps.converged(ApprovalIr(ApprovalPolicyIr.M_OF_N, m = null), m2) }
        }

        test("回执 outcome 与 wait 片段") {
            EngineOps.outcomeOf(null) shouldBe "DOCKED"
            EngineOps.outcomeOf(DockResult.InstanceCompleted) shouldBe "INSTANCE_COMPLETED"
            EngineOps.outcomeOf(DockResult.InstanceTerminated) shouldBe "INSTANCE_TERMINATED"
            EngineOps.outcomeOf(DockResult.Docked(WaitReason.JOIN)) shouldBe "DOCKED"
            EngineOps.waitOf(null) shouldBe "USER_TASK"
            EngineOps.waitOf(DockResult.Docked(WaitReason.JOIN)) shouldBe "JOIN"
            EngineOps.waitOf(DockResult.InstanceCompleted) shouldBe "USER_TASK"
        }

        test("cancelSet 应用取消与事件") {
            val h = harness(linearIr())
            val aggregate = ExecutionAggregate(null, TestRowIds())
            val ctx = ctx(h, aggregate)
            val root = aggregate.newRootExecution("BK-1", Harness.ACTOR, "t1", TEST_NOW)
            val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
            aggregate.newTask(inst, "t1", listOf("alice"))
            val job = aggregate.newBoundaryJob("bd", "t1", TEST_NOW, null, true)
            EngineOps.cancelSet(ctx, aggregate.activeInScope(root.id), TaskState.CANCELLED_BY_REJECT_SCOPE)
            ctx.events.flush()
            (
                ctx.aggregate.tasks.values
                    .single()
                    .state
            ) shouldBe TaskState.CANCELLED_BY_REJECT_SCOPE
            job.state shouldBe JobState.DONE
            h.publisher
                .types()
                .contains(FlowEventTypes.ACTIVITY_CANCELLED)
                .shouldBeTrue()
        }
    })

private fun harness(
    ir: ProcessIr,
    config: KernelConfig = KernelConfig(),
    assignment: AssignmentPort = FakeAssignment(),
    serviceTaskExecutor: ServiceTaskExecutorPort = FakeServiceTaskExecutor(),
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
    val e = shouldThrow<KortexException> { block() }
    e.errorCode.code shouldBe FlowErrorCodes.KERNEL_DEFENSIVE.code
}

private fun assertDefensive40950(block: () -> Unit) {
    val e = shouldThrow<KortexException> { block() }
    e.errorCode.code shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED.code
}
