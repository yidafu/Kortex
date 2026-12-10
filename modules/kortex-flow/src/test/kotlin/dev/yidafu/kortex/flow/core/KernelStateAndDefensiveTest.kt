package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.definition.ir.TimeoutActionIr
import dev.yidafu.kortex.flow.core.definition.ir.TimeoutIr
import dev.yidafu.kortex.flow.core.definition.ir.TimerIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.WaitReason
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.handlers.AddSignHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.ClaimHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.RemoveSignHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.TaskCompleteHandler
import dev.yidafu.kortex.flow.core.kernel.engine.ActivityInstRow
import dev.yidafu.kortex.flow.core.kernel.engine.AdvanceEngine
import dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet
import dev.yidafu.kortex.flow.core.kernel.engine.DockResult
import dev.yidafu.kortex.flow.core.kernel.engine.EngineOps
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow
import dev.yidafu.kortex.flow.core.kernel.engine.HiActivityRow
import dev.yidafu.kortex.flow.core.kernel.engine.HiJobRow
import dev.yidafu.kortex.flow.core.kernel.engine.HiTaskRow
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceBinding
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.flow.core.kernel.engine.MiTaskBehavior
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeResolver
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeType
import dev.yidafu.kortex.flow.core.kernel.engine.TransitionLogRow
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

/**
 * 内核态属性、变更集与 handler 防御臂的行为契约（2026-11-15 审查重写口径）：
 * 枚举终态语义走固定黄金向量、变更集 isEmpty 逐字段、handler 防御出口锚错误码。
 * 文件名曾按「覆盖率补测第 N 轮」编号，现按被测面命名；断言不以覆盖率命中为目标。
 */
class KernelStateAndDefensiveTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // ---- 枚举属性分支 ----

        test("内核态枚举属性全分支") {
            // 固定黄金向量（2026-11-15 审查修复）：原断言直接照抄生产实现
            // `name.startsWith("CANCELLED_")` / `this == COMPLETED || isCancelled`，实现改错测试也跟着绿。
            // 这里逐常量写死业务口径，并锁定枚举全集（新增取消分码必须显式登记才不红）。
            withClue("执行行状态词表只增不改") {
                (ExecutionState.entries.map { it.name }) shouldBe
                    listOf("RUNNING", "SUSPENDED", "COMPLETED", "TERMINATED")
            }
            val taskExpected =
                mapOf(
                    TaskState.CREATED to (false to false),
                    TaskState.CLAIMED to (false to false),
                    TaskState.COMPLETED to (false to true),
                    TaskState.CANCELLED_BY_SHORT_CIRCUIT to (true to true),
                    TaskState.CANCELLED_BY_REJECT_SCOPE to (true to true),
                    TaskState.CANCELLED_BY_TIMEOUT to (true to true),
                    TaskState.CANCELLED_BY_TERMINATE to (true to true),
                    TaskState.CANCELLED_BY_SKIP to (true to true),
                    TaskState.CANCELLED_BY_MIGRATE to (true to true),
                )
            withClue("TaskState 全集必须与黄金向量一一对应") { taskExpected.keys shouldBe TaskState.entries.toSet() }
            taskExpected.forEach { (state, expected) ->
                withClue("${state.name}.isCancelled") { state.isCancelled shouldBe expected.first }
                withClue("${state.name}.isFinal") { state.isFinal shouldBe expected.second }
            }

            val activityExpected =
                mapOf(
                    ActivityInstState.ACTIVE to (false to false),
                    ActivityInstState.COMPLETED to (false to true),
                    ActivityInstState.READY to (false to false),
                    ActivityInstState.CANCELLED_BY_SHORT_CIRCUIT to (true to true),
                    ActivityInstState.CANCELLED_BY_REJECT_SCOPE to (true to true),
                    ActivityInstState.CANCELLED_BY_TIMEOUT to (true to true),
                    ActivityInstState.CANCELLED_BY_TERMINATE to (true to true),
                    ActivityInstState.CANCELLED_BY_SKIP to (true to true),
                    ActivityInstState.CANCELLED_BY_MIGRATE to (true to true),
                )
            withClue("ActivityInstState 全集必须与黄金向量一一对应") { activityExpected.keys shouldBe ActivityInstState.entries.toSet() }
            activityExpected.forEach { (state, expected) ->
                withClue("${state.name}.isCancelled") { state.isCancelled shouldBe expected.first }
                withClue("${state.name}.isFinal") { state.isFinal shouldBe expected.second }
            }
        }

        // ---- 变更集 isEmpty 全场景（&& 链逐字段深入）----

        test("变更集空判定逐字段") {
            val exec = seedExecution(1, "BK-1", "t1")
            val inst = seedInst(1, "BK-1", 1, "t1")
            val task = seedTask(1, "BK-1", 1, "t1")
            val job = seedTimerJob(1, "BK-1", "bd", "t1")
            AggregateChangeSet().isEmpty.shouldBeTrue()
            AggregateChangeSet(insertActivityInsts = listOf(inst)).isEmpty.shouldBeFalse()
            AggregateChangeSet(updateActivityInsts = listOf(inst)).isEmpty.shouldBeFalse()
            AggregateChangeSet(insertExecutions = listOf(exec)).isEmpty.shouldBeFalse()
            AggregateChangeSet(updateExecutions = listOf(exec)).isEmpty.shouldBeFalse()
            AggregateChangeSet(insertTasks = listOf(task)).isEmpty.shouldBeFalse()
            AggregateChangeSet(updateTasks = listOf(task)).isEmpty.shouldBeFalse()
            AggregateChangeSet(insertJobs = listOf(job)).isEmpty.shouldBeFalse()
            AggregateChangeSet(updateJobs = listOf(job)).isEmpty.shouldBeFalse()
            AggregateChangeSet(
                transitionLogs =
                    listOf(
                        TransitionLogRow(
                            "BK-1",
                            "BK-1",
                            Trigger.START,
                            null,
                            null,
                            jsonObject(),
                            TEST_NOW,
                        ),
                        TransitionLogRow(
                            "BK-1",
                            "BK-1",
                            Trigger.CLAIM,
                            null,
                            null,
                            jsonObject(),
                            TEST_NOW,
                        ),
                    ),
            ).isEmpty.shouldBeFalse()
            AggregateChangeSet(
                hiActivities =
                    listOf(
                        HiActivityRow("BK-1", "t1", 1, TEST_NOW, TEST_NOW, null),
                    ),
            ).isEmpty.shouldBeFalse()
            AggregateChangeSet(
                hiTasks =
                    listOf(
                        HiTaskRow("BK-1", "t1", 1, null, Vote.APPROVE, "c", TEST_NOW),
                    ),
            ).isEmpty.shouldBeFalse()
            AggregateChangeSet(
                hiJobs =
                    listOf(
                        HiJobRow("BK-1", 1, "t1", "FIRED", TEST_NOW),
                    ),
            ).isEmpty.shouldBeFalse()
            AggregateChangeSet(newInstanceBinding = InstanceBinding(linearIr(), "proc", 1)).isEmpty.shouldBeFalse()
            AggregateChangeSet(migratedIr = linearIr()).isEmpty.shouldBeFalse()
        }

        // ---- 直连 handler 防御臂（dispatcher 装载面拦截面外）----

        test("handler 防御臂——聚合行缺失族") {
            val h = Harness(linearIr())
            seedInstance(
                h.store,
                linearIr(),
                "BK-1",
                executions = listOf(seedExecution(1001, "BK-1", "t1")),
                insts = listOf(seedInst(2001, "BK-1", 1001, "t1")),
                tasks = listOf(seedTask(3001, "BK-1", 2001, "t1")),
            )

            fun fresh(): ExecutionAggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())

            assertDefensiveCode {
                ClaimHandler.apply(
                    CommandContext(FlowCommand.Claim(9999, "alice", null), linearIr(), 1, fresh(), h.deps),
                )
            }
            assertDefensiveCode {
                TaskCompleteHandler.apply(
                    CommandContext(FlowCommand.TaskComplete(9999, Vote.APPROVE, null, "alice", null), linearIr(), 1, fresh(), h.deps),
                )
            }
            // 任务挂接活动实例缺失（行替换——activityInstId 为归属锚不可变）
            val orphanInstTask = requireNotNull(fresh().tasks[3001]).copy(activityInstId = 8888)
            val agg1 = fresh().also { it.tasks[3001] = orphanInstTask }
            assertDefensiveCode {
                TaskCompleteHandler.apply(
                    CommandContext(FlowCommand.TaskComplete(3001, Vote.APPROVE, null, "alice", null), linearIr(), 1, agg1, h.deps),
                )
            }
            // 活动实例挂接执行缺失
            val orphanExecInst = requireNotNull(fresh().activityInsts[2001]).copy(executionId = 7777)
            val agg2 = fresh().also { it.activityInsts[2001] = orphanExecInst }
            assertDefensiveCode {
                TaskCompleteHandler.apply(
                    CommandContext(FlowCommand.TaskComplete(3001, Vote.APPROVE, null, "alice", null), linearIr(), 1, agg2, h.deps),
                )
            }
            // 停靠活动无出边（V1 拦截面外）
            val noOutIr =
                irOf(
                    nodes = listOf(nodeOf("start", NodeType.START), nodeOf("t1", NodeType.USER_TASK), nodeOf("end", NodeType.END)),
                    edges = listOf(edgeOf("e1", "start", "t1")),
                )
            assertDefensiveCode {
                TaskCompleteHandler.apply(
                    CommandContext(FlowCommand.TaskComplete(3001, Vote.APPROVE, null, "alice", null), noOutIr, 1, fresh(), h.deps),
                )
            }
            // 加签：MI 父行缺失（miInstId 指向不存在实例——40950 仅限会签守卫后置）
            val addSignTask = requireNotNull(fresh().tasks[3001]).copy(miInstId = 8888)
            val aggAdd = fresh().also { it.tasks[3001] = addSignTask }
            assertDefensiveCode {
                AddSignHandler.apply(
                    CommandContext(FlowCommand.AddSign(3001, "u9", "alice", null), linearIr(), 1, aggAdd, h.deps),
                )
            }
            // 减签：活动实例缺失（miInstId 在而挂接实例不在）
            val removeSignTask = fresh().tasks.getValue(3001).copy(miInstId = 8888, activityInstId = 9999)
            val aggRemove = fresh().also { it.tasks[3001] = removeSignTask }
            assertDefensiveCode {
                RemoveSignHandler.apply(CommandContext(FlowCommand.RemoveSign(3001, "alice", null), linearIr(), 1, aggRemove, h.deps))
            }
        }

        test("加签减签终态拒绝与减签收敛完成实例") {
            val h = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2")))
            h.start()
            val first = h.store.tasksOf("BK-1")[0]
            h.dispatcher.dispatch(FlowCommand.TaskComplete(first.id, Vote.APPROVE, null, "u1", idemKey = "done"))
            assertCode(40966) { h.dispatcher.dispatch(FlowCommand.AddSign(first.id, "u9", "u1", idemKey = "done")) }
            assertCode(40966) { h.dispatcher.dispatch(FlowCommand.RemoveSign(first.id, "u1", idemKey = "done")) }
            val pending = h.store.tasksOf("BK-1").first { !it.state.isFinal }
            h.dispatcher.dispatch(FlowCommand.AddSign(pending.id, "u9", "u1"))
            val pending2 = h.store.tasksOf("BK-1").first { !it.state.isFinal && it.candidateUsers == listOf("u9") }
            val receipt = h.dispatcher.dispatch(FlowCommand.RemoveSign(pending2.id, "u1"))
            // miTotal 期望值逐笔可算：M_OF_N(2) 停靠时 miTotal = assignees.size = 2
            // （NodeBehaviors.kt:164），AddSign `parent.miTotal += 1` → 3（SignHandlers.kt:37），
            // RemoveSign `parent.miTotal = (parent.miTotal - 1).coerceAtLeast(0)` → 2（SignHandlers.kt:81），
            // 回执 summary 取 `parent.miTotal.toString()`（SignHandlers.kt:94）。
            receipt.summary["miTotal"] shouldBe "2"
        }

        test("reject 幂等回放臂") {
            val h = Harness(linearIr())
            seedInstance(
                h.store,
                linearIr(),
                "BK-1",
                executions = listOf(seedExecution(1001, "BK-1", "end", state = ExecutionState.COMPLETED, isActive = false)),
                insts = listOf(seedInst(2001, "BK-1", 1001, "t1", state = ActivityInstState.COMPLETED)),
                tasks = listOf(seedTask(3001, "BK-1", 2001, "t1", assignee = "alice", state = TaskState.COMPLETED, idempotencyKey = "rk")),
            )
            val replay = h.dispatcher.dispatch(FlowCommand.Reject(3001, "t1", "意见", "alice", idemKey = "rk"))
            replay.summary["replay"] shouldBe "true"
        }

        test("advanceMi 直连防御与未收敛臂") {
            val h = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2")))
            h.start()
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
            val ctx = CommandContext(FlowCommand.TaskComplete(1, Vote.APPROVE, null, "u1", null), h.ir, 1, aggregate, h.deps)
            val parent = aggregate.instsOfNode("mi").single { it.miRole == MiRole.PARENT }

            // 父行节点缺失
            val ghostParent = parent.copy(id = 9001)
            ghostParent.activityId = "ghost"
            assertDefensiveCode { EngineOps.advanceMi(ctx, ghostParent, Vote.APPROVE, null) }
            // MI 节点缺 approval（换用无 approval 声明的 IR 上下文）
            val noApprovalIr =
                miIr(approvalM(2)).let { d ->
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
            val noApprovalCtx =
                CommandContext(FlowCommand.TaskComplete(1, Vote.APPROVE, null, "u1", null), noApprovalIr, 1, aggregate, h.deps)
            assertDefensiveCode { EngineOps.advanceMi(noApprovalCtx, parent, Vote.APPROVE, null) }
            // 父行挂接执行缺失（凑收敛计数以抵达推进臂——M_OF_N(2) approve 达 m）
            val orphanParent = parent.copy(executionId = 7777).apply { miCompleted = 2 }
            assertDefensiveCode { EngineOps.advanceMi(ctx, orphanParent, Vote.APPROVE, null) }
            // 未收敛（approved 1 < m 2）→ 返回 null，Docked 保持
            EngineOps.advanceMi(ctx, parent, Vote.APPROVE, parent).shouldBeNull()
            // 顺序递产不递产臂：nextIndex ≥ size（miActive 0/1 两态）→ 均不新增任务
            val seqAggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
            val seqCtx = CommandContext(FlowCommand.TaskComplete(1, Vote.APPROVE, null, "u1", null), h.ir, 1, seqAggregate, h.deps)
            val seqParent = seqAggregate.instsOfNode("mi").single { it.miRole == MiRole.PARENT }
            val tasksBefore = seqAggregate.tasks.values.size
            seqParent.miCompleted = seqParent.miTotal
            MiTaskSpawnBridge.spawnNext(seqCtx, noApprovalIr, seqParent)
            seqParent.miActive = 1
            MiTaskSpawnBridge.spawnNext(seqCtx, h.ir, seqParent)
            withClue("nextIndex ≥ size 两态均不递产") { seqAggregate.tasks.values.size shouldBe tasksBefore }
            EngineOps.converged(ApprovalIr(ApprovalPolicyIr.M_OF_N, m = 2), parent.copy(miCompleted = 0)).shouldBeFalse()
        }

        test("registerHostJobs 组合臂") {
            val withTimeoutNoTimer =
                linearIr().let { d ->
                    d.copy(
                        nodes =
                            d.nodes.map {
                                if (it.key ==
                                    "t1"
                                ) {
                                    it.copy(timeout = TimeoutIr(actions = listOf(TimeoutActionIr.REMIND)))
                                } else {
                                    it
                                }
                            },
                    )
                }
            val h = Harness(withTimeoutNoTimer)
            h.start()
            h.store
                .jobsOf("BK-1")
                .isEmpty()
                .shouldBeTrue()

            val emptyActions =
                linearIr().let { d ->
                    d.copy(
                        nodes =
                            d.nodes.map {
                                if (it.key ==
                                    "t1"
                                ) {
                                    it.copy(
                                        timeout = TimeoutIr(actions = emptyList()),
                                        timer =
                                            TimerIr("PT1H"),
                                    )
                                } else {
                                    it
                                }
                            },
                    )
                }
            val h2 = Harness(emptyActions)
            h2.start()
            h2.store
                .jobsOf("BK-1")
                .isEmpty()
                .shouldBeTrue()

            val both =
                linearIr().let { d ->
                    d.copy(
                        nodes =
                            d.nodes.map {
                                if (it.key ==
                                    "t1"
                                ) {
                                    it.copy(
                                        timeout = TimeoutIr(actions = listOf(TimeoutActionIr.REMIND, TimeoutActionIr.URGE)),
                                        timer =
                                            TimerIr("PT1H"),
                                    )
                                } else {
                                    it
                                }
                            },
                    )
                }
            val h3 = Harness(both)
            h3.start()
            (h3.store.jobsOf("BK-1").count { it.type == JobType.TIMEOUT_ACTION }) shouldBe 2
        }

        // ---- 作用域 / 推进边界 ----

        test("scopeOf 两级子流程与游离子执行") {
            val twoLevel =
                irOf(
                    nodes =
                        listOf(
                            nodeOf("start", NodeType.START),
                            nodeOf("sp", NodeType.SUBPROCESS),
                            nodeOf("spStart", NodeType.START, parentKey = "sp"),
                            nodeOf("spInner", NodeType.SUBPROCESS, parentKey = "sp"),
                            nodeOf("innerStart", NodeType.START, parentKey = "spInner"),
                            nodeOf("innerTask", NodeType.USER_TASK, parentKey = "spInner"),
                            nodeOf("innerEnd", NodeType.END, parentKey = "spInner"),
                            nodeOf("spEnd", NodeType.END, parentKey = "sp"),
                            nodeOf("end", NodeType.END),
                        ),
                    edges =
                        listOf(
                            edgeOf("e1", "start", "sp"),
                            edgeOf("se1", "spStart", "spInner"),
                            edgeOf("ie1", "innerStart", "innerTask"),
                            edgeOf("ie2", "innerTask", "innerEnd"),
                            edgeOf("se2", "spInner", "spEnd"),
                            edgeOf("e2", "sp", "end"),
                        ),
                )
            val h = Harness(twoLevel)
            h.start()
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
            val ctx = CommandContext(FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null), twoLevel, 1, aggregate, h.deps)
            val root = aggregate.root()
            root.activityId = "sp"
            AdvanceEngine.advance(ctx, root)
            val innerScope = ScopeResolver.scopeOf(ctx, "innerTask")
            innerScope.scope shouldBe ScopeType.SUBPROCESS
            (aggregate.execution(innerScope.parentExecutionId!!)!!.activityId) shouldBe "spInner"
            ScopeResolver.scopeOf(ctx, "sp").id shouldBe root.id
            // 游离 SUBPROCESS 执行（parent 缺失——巡检违例路径的防御读取）
            val stray =
                ExecutionRow(
                    id = 9999,
                    instanceId = "BK-1",
                    parentExecutionId = null,
                    businessKey = null,
                    activityId = "innerTask",
                    scope = ScopeType.SUBPROCESS,
                    state = ExecutionState.RUNNING,
                    isActive = true,
                    startedAt = TEST_NOW,
                )
            aggregate.executions[stray.id] = stray
            ScopeResolver.scopeOf(ctx, "innerTask").id shouldBe innerScope.id
            aggregate.executions.remove(stray.id)
        }

        test("join 循环重入再记账") {
            val h = Harness(forkJoinIr())
            val (aggregate, root) = KernelEngineStartedBridge.started(h)
            val child = aggregate.executions.values.first { !it.isRoot }
            val ctx = CommandContext(FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null), h.ir, 1, aggregate, h.deps)
            root.activityId = "join"
            AdvanceEngine.advance(ctx, root)
            child.activityId = "join"
            AdvanceEngine.advance(ctx, child)
            val released = aggregate.instsOfNode("join").single { it.forkBase != null }
            released.state shouldBe ActivityInstState.COMPLETED
            released.arrivedCount shouldBe 0
            // 回退环再入：旧记账行已 COMPLETED，新活跃记账行重建
            val reentrant = aggregate.newChildExecution(root, ScopeType.PROCESS, "join", TEST_NOW)
            AdvanceEngine.advance(ctx, reentrant) shouldBe DockResult.Docked(WaitReason.JOIN)
            (aggregate.activeJoinRecord("join")!!.arrivedCount) shouldBe 1
        }

        test("子流程内 terminate 传播实例终结") {
            val ir =
                irOf(
                    nodes =
                        listOf(
                            nodeOf("start", NodeType.START),
                            nodeOf("sp", NodeType.SUBPROCESS),
                            nodeOf("spStart", NodeType.START, parentKey = "sp"),
                            nodeOf("spEnd", NodeType.END, parentKey = "sp") { copy(terminate = true) },
                            nodeOf("end", NodeType.END),
                        ),
                    edges =
                        listOf(
                            edgeOf("e1", "start", "sp"),
                            edgeOf("se1", "spStart", "spEnd"),
                            edgeOf("e2", "sp", "end"),
                        ),
                )
            val h = Harness(ir)
            val (_, root) = KernelEngineStartedBridge.started(h)
            root.state shouldBe ExecutionState.TERMINATED
        }

        test("子流程收尾防御臂三连") {
            val ir = spDockIr()
            val h = Harness(ir)
            val aggregate = ExecutionAggregate(null, TestRowIds())
            val ctx = CommandContext(FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null), ir, 1, aggregate, h.deps)
            val root = aggregate.newRootExecution("BK-1", Harness.ACTOR, "start", TEST_NOW)
            AdvanceEngine.advance(ctx, root)
            val scopeExec = aggregate.executions.values.single { it.scope == ScopeType.SUBPROCESS }
            // 父执行缺失
            val orphan = scopeExec.copy(parentExecutionId = 7777)
            assertDefensiveCode { ScopeResolver.finishSubprocess(ctx, orphan) }
            // 父执行缺锚活动
            val parent = aggregate.execution(scopeExec.parentExecutionId!!)!!
            val saved = parent.activityId
            parent.activityId = null
            assertDefensiveCode { ScopeResolver.finishSubprocess(ctx, scopeExec) }
            parent.activityId = saved
            // 锚活动实例终态（S72 T,F 臂——挂接匹配但已终态）
            aggregate.instsOfNode("sp").single().state = ActivityInstState.COMPLETED
            assertDefensiveCode { ScopeResolver.finishSubprocess(ctx, scopeExec) }
            // 锚活动实例缺失
            aggregate.activityInsts.remove(aggregate.instsOfNode("sp").single().id)
            assertDefensiveCode { ScopeResolver.finishSubprocess(ctx, scopeExec) }
        }

        // ---- START 防御 / 求值防御 / 聚合防御 ----

        test("start 缺 startEvent 防御") {
            val noStart = irOf(nodes = listOf(nodeOf("end", NodeType.END)), edges = emptyList())
            val h = Harness(noStart)
            assertDefensiveCode { h.start() }
        }

        test("条件语法运行期残余防御") {
            val h = Harness(gatewayIr("\${a contains b}"))
            assertDefensiveCode { h.start() }
        }

        test("聚合防御——businessKey 缺失与子树查空") {
            val aggregate = ExecutionAggregate(null, TestRowIds())
            val orphanRoot =
                ExecutionRow(
                    id = 1,
                    instanceId = "BK-1",
                    parentExecutionId = null,
                    businessKey = null,
                    activityId = "t1",
                    scope = ScopeType.PROCESS,
                    state = ExecutionState.RUNNING,
                    isActive = true,
                    startedAt = TEST_NOW,
                )
            aggregate.executions[1] = orphanRoot
            shouldThrow<IllegalArgumentException> { aggregate.businessKey() }
            aggregate.executionsInSubtree(999).isEmpty().shouldBeTrue()
            aggregate.isNewInstance.shouldBeTrue()
            // 「写入 migratedIr / instanceBinding 后读回同名属性」= set 后 get 自证：二者均为无加工 var
            // （ExecutionAggregate.kt:44 `var migratedIr` / :47 `var instanceBinding`），断言不经被测系统加工 → 删除。
            // 缺口登记：migratedIr 的唯一加工面是 flush 随变更集交出（ExecutionAggregate.kt:276），
            // 本聚合零脏行、无可落库面，不在本用例观察。
            // instanceBinding 有可断加工面：releaseId 取值链 = instanceBinding?.releaseId ?: 装载快照 releaseId
            // （ExecutionAggregate.kt:38-41）——未置绑定为 null，置入后随绑定交出。
            aggregate.releaseId.shouldBeNull()
            aggregate.instanceBinding = InstanceBinding(linearIr(), "proc", 1, "rel-7")
            aggregate.releaseId shouldBe "rel-7"
        }

        // ---- 调度器防御 ----

        test("超时动作任务缺失与边界无出边防御") {
            val h = Harness(boundaryIr())
            h.start()
            val actionJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
            actionJob.payload = actionJob.payload!!.copy(action = "AUTO_APPROVE", taskId = 9999)
            actionJob.state = JobState.LOCKED
            h.dispatcher.dispatch(FlowCommand.TimeoutAction(actionJob.id)).summary["outcome"] shouldBe "TASK_GONE"

            val boundaryNoOut =
                irOf(
                    nodes =
                        listOf(
                            nodeOf("start", NodeType.START),
                            nodeOf("t1", NodeType.USER_TASK),
                            nodeOf("bd", NodeType.BOUNDARY_TIMER) {
                                copy(
                                    attachedTo = "t1",
                                    cancelActivity = true,
                                    timer =
                                        TimerIr("PT1H"),
                                )
                            },
                            nodeOf("end", NodeType.END),
                        ),
                    edges = listOf(edgeOf("e1", "start", "t1"), edgeOf("e2", "t1", "end")),
                )
            val h2 = Harness(boundaryNoOut)
            h2.start()
            assertDefensiveCode { h2.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(h2.store.lockJob("BK-1").id)) }
        }

        test("边界宿主锚缺失与作业终态过滤") {
            val h = Harness(boundaryIr())
            h.start()
            val inst = h.store.instsOf("BK-1").single()
            inst.miRole = MiRole.CHILD
            val timerJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMER }
            timerJob.state = JobState.LOCKED
            assertDefensiveCode { h.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(timerJob.id)) }
            inst.miRole = null
            timerJob.state = JobState.DEAD
            // 原此处 `assertTrue(instsOf(...).none { it.miRole == CHILD && false })` 是恒假谓词 → 恒真断言，已删。
            // 无可证替代：miRole 是本用例自己写回 null 的（写入即读出 = 自证，无生产加工面）；
            // 作业终态过滤的真实观察面在下方 cancelSetProbe（ExecutionAggregate.activeInScope 的 DEAD 过滤臂）。
            // 作用域过滤：DEAD 作业与异节点挂接作业
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
            val root = aggregate.root()
            val deadJob = aggregate.newBoundaryJob("bd", "t1", TEST_NOW, null, true)
            deadJob.state = JobState.DEAD
            aggregate.cancelSetProbe(root.id)
        }

        // ---- 迁移预检补臂 ----

        test("迁移预检活动实例映射缺失与执行缺活动防御") {
            val h = Harness(twoTaskIr())
            seedInstance(
                h.store,
                twoTaskIr(),
                "BK-1",
                executions = listOf(seedExecution(1001, "BK-1", "t1")),
                insts = listOf(seedInst(2001, "BK-1", 1001, "t1"), seedInst(2002, "BK-1", 1001, "t2")),
            )
            // 实例映射缺失（t2 无映射——预检 BLOCKING）
            assertCode(42260) {
                h.dispatcher.dispatch(
                    FlowCommand.Migrate(
                        "BK-1",
                        "proc",
                        2,
                        twoTaskIr(),
                        mapOf("start" to "start", "t1" to "t1", "end" to "end"),
                        Harness.ACTOR,
                    ),
                )
            }
            // 非终态执行缺当前活动（I7 违例路径——防御出口）
            h.store
                .instance("BK-1")
                .executions
                .getValue(1001)
                .activityId = null
            assertCode(50001) {
                h.dispatcher.dispatch(
                    FlowCommand.Migrate(
                        "BK-1",
                        "proc",
                        2,
                        twoTaskIr(),
                        mapOf("start" to "start", "t1" to "t1", "t2" to "t2", "end" to "end"),
                        Harness.ACTOR,
                    ),
                )
            }
        }
    })

/** 子流程停靠构图（内部含任务，推进一次即停靠 SUBPROCESS） */
private fun spDockIr(): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("sp", NodeType.SUBPROCESS),
                nodeOf("spStart", NodeType.START, parentKey = "sp"),
                nodeOf("spTask", NodeType.USER_TASK, parentKey = "sp"),
                nodeOf("spEnd", NodeType.END, parentKey = "sp"),
                nodeOf("end", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e1", "start", "sp"),
                edgeOf("se1", "spStart", "spTask"),
                edgeOf("se2", "spTask", "spEnd"),
                edgeOf("e2", "sp", "end"),
            ),
    )

// ---- helpers ----

private fun assertDefensiveCode(block: () -> Unit) {
    val e = shouldThrow<KortexException> { block() }
    e.errorCode.code shouldBe FlowErrorCodes.KERNEL_DEFENSIVE.code
}

private fun assertCode(
    code: Int,
    block: () -> Unit,
) {
    val e = shouldThrow<KortexException> { block() }
    e.errorCode.code shouldBe code
}

/** spawnNext 桥（object 方法直调） */
private object MiTaskSpawnBridge {
    fun spawnNext(
        ctx: CommandContext,
        ir: ProcessIr,
        parent: ActivityInstRow,
    ) {
        val node = ir.node(parent.activityId)!!
        MiTaskBehavior
            .spawnNext(ctx, node, parent)
    }
}

/** started 桥（复用 KernelEngineTest 私有助手语义） */
private object KernelEngineStartedBridge {
    fun started(h: Harness): Pair<ExecutionAggregate, ExecutionRow> {
        val aggregate = ExecutionAggregate(null, TestRowIds())
        val ctx = CommandContext(FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null), h.ir, 1, aggregate, h.deps)
        val root = aggregate.newRootExecution("BK-1", Harness.ACTOR, h.ir.startOf(null)!!.key, TEST_NOW)
        AdvanceEngine.advance(ctx, root)
        ctx.events.flush()
        return aggregate to root
    }
}

/** activeInScope 探针（作用域过滤语义 —— 四个集合都只收活跃对象） */
private fun ExecutionAggregate.cancelSetProbe(scopeId: Long) {
    val set = activeInScope(scopeId)
    withClue("作用域作业集排除 DEAD") { set.jobs.none { it.state == JobState.DEAD }.shouldBeTrue() }
    withClue("activeInScope 只收非终态活动实例") { set.activityInsts.none { it.state.isFinal }.shouldBeTrue() }
    withClue("activeInScope 只收非终态任务") { set.tasks.none { it.state.isFinal }.shouldBeTrue() }
    withClue("activeInScope 只收非终态执行行") { set.executions.none { it.isTerminal }.shouldBeTrue() }
}
