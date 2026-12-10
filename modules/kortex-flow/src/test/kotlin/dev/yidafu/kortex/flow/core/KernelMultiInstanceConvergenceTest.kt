package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.OperationsIr
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.definition.ir.TimeoutActionIr
import dev.yidafu.kortex.flow.core.definition.ir.TimeoutIr
import dev.yidafu.kortex.flow.core.definition.ir.TimerIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.WaitReason
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.handlers.BoundaryTimerFireHandler
import dev.yidafu.kortex.flow.core.kernel.engine.CancelSet
import dev.yidafu.kortex.flow.core.kernel.engine.DockOrPass
import dev.yidafu.kortex.flow.core.kernel.engine.DockResult
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.flow.core.kernel.engine.MiTaskBehavior
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeResolver
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeType
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe

/** 行为域：会签收敛族：M-OF-N、spawnNext 递产、聚合查询面。原文件名按「覆盖率补测第 N 轮」编号，无业务语义，已按被测面重命名。 */
class KernelMultiInstanceConvergenceTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // 本类子流程图比 FlowFixtures.subprocessIr 多一个 spTask 用户任务：原先是类成员遮蔽包级同名函数，迁移后改为 spec 内局部遮蔽
        fun subprocessIr(): ProcessIr =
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

        // ---- E122-124：MI 收敛时「非投票者已终结子行」过滤臂 ----

        test("MI M-OF-N 收敛取消余下实例且跳过已终结投票者") {
            val h = Harness(miIr(approvalM(3)), assignment = FakeAssignment(default = listOf("u1", "u2", "u3", "u4")))
            h.start()
            val tasks = h.store.tasksOf("BK-1").sortedBy { it.id }
            repeat(3) { i ->
                h.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[i].id, Vote.APPROVE, null, "u${i + 1}"))
            }
            h.store.root("BK-1").state shouldBe ExecutionState.COMPLETED
            val parent = h.store.instsOf("BK-1").single { it.miRole == MiRole.PARENT }
            (
                h.store.instsOf("BK-1").count {
                    it.parentInstId == parent.id &&
                        it.state == ActivityInstState.CANCELLED_BY_SHORT_CIRCUIT
                }
            ) shouldBe 1
            (h.store.instsOf("BK-1").count { it.parentInstId == parent.id && it.state == ActivityInstState.COMPLETED }) shouldBe 3
        }

        // ---- E123：收敛时无余下子行（forEach 空迭代臂）----

        test("MI-ALL 单人收敛无余下子行") {
            val h = Harness(miIr(approvalAll()), assignment = FakeAssignment(default = listOf("u1")))
            h.start()
            h.dispatcher.dispatch(
                FlowCommand.TaskComplete(
                    h.store
                        .tasksOf("BK-1")
                        .single()
                        .id,
                    Vote.APPROVE,
                    null,
                    "u1",
                ),
            )
            h.store.root("BK-1").state shouldBe ExecutionState.COMPLETED
        }

        // ---- N111：spawnNext 两条件全假组合 ----

        test("spawnNext 两条件不满足不递产") {
            val h =
                Harness(
                    miIr(ApprovalIr(ApprovalPolicyIr.ALL, sequential = true)),
                    assignment = FakeAssignment(default = listOf("u1", "u2")),
                )
            h.start()
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
            val ctx = ctxOf(h, aggregate, FlowCommand.TaskComplete(1, Vote.APPROVE, null, "u1", null))
            val parent = aggregate.instsOfNode("mi").single { it.miRole == MiRole.PARENT }
            val before = aggregate.tasks.values.size
            // nextIndex >= size 且 miActive >= 1 → 不递产（F,F）
            parent.miCompleted = parent.miTotal
            parent.miActive = 1
            MiTaskBehavior.spawnNext(ctx, h.ir.node("mi")!!, parent)
            aggregate.tasks.values.size shouldBe before
            // nextIndex < size 但 miActive >= 1 → 不递产（T,F）
            parent.miCompleted = 0
            MiTaskBehavior.spawnNext(ctx, h.ir.node("mi")!!, parent)
            aggregate.tasks.values.size shouldBe before
        }

        // ---- 聚合查询面过滤器全组合 ----

        test("聚合查询面组合探针") {
            val h = Harness(forkJoinIr())
            seedInstance(
                h.store,
                forkJoinIr(),
                "BK-1",
                executions =
                    listOf(
                        seedExecution(1001, "BK-1", "join"),
                        seedExecution(1002, "BK-1", "t2", state = ExecutionState.RUNNING),
                        seedExecution(1003, "BK-1", "join", state = ExecutionState.TERMINATED),
                    ),
                insts =
                    listOf(
                        seedInst(2001, "BK-1", 1001, "join", forkBase = 2),
                        seedInst(2002, "BK-1", 1001, "join", state = ActivityInstState.COMPLETED, forkBase = 2),
                        seedInst(2003, "BK-1", 1001, "join"),
                        seedInst(2004, "BK-1", 1002, "join", state = ActivityInstState.ACTIVE, forkBase = 2),
                        seedInst(2005, "BK-1", 8888, "t1", state = ActivityInstState.ACTIVE),
                        seedInst(2006, "BK-1", 1001, "join", state = ActivityInstState.COMPLETED),
                        seedInst(2007, "BK-1", 1001, "t1", state = ActivityInstState.ACTIVE, forkBase = 2),
                    ),
                tasks =
                    listOf(
                        seedTask(3001, "BK-1", 2001, "join"),
                        seedTask(3002, "BK-1", 2001, "join", state = TaskState.COMPLETED),
                        seedTask(3003, "BK-1", 2001, "t2"),
                        seedTask(3004, "BK-1", 2005, "t1"),
                    ),
                jobs =
                    listOf(
                        seedTimerJob(4001, "BK-1", "bd", "join"),
                        seedTimerJob(4002, "BK-1", "bd", "other"),
                    ),
            )
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
            // runningExecutionsAt：T,F（RUNNING 在别处）
            (aggregate.runningExecutionsAt("join").map { it.id }) shouldBe listOf(1001L)
            // activeJoinRecord：forkBase 空行 / COMPLETED 记账行 / 别节点 ACTIVE 记账行 均不入
            (aggregate.activeJoinRecord("join")!!.id) shouldBe 2001L
            // 查别节点键 → lambda 全量迭代（2001 T,T,F → 2002 T,F → 2003 F → 2004 T,T,F → 2005 F → 2006 T,F → 2007 T,T,T 命中）
            (aggregate.activeJoinRecord("t1")!!.id) shouldBe 2007L
            // activeTasksOfNode：别节点任务不入
            (aggregate.activeTasksOfNode("join").map { it.id }) shouldBe listOf(3001L)
            // activeJobsAttachedTo：挂接节点无活跃实例的作业不入（join 有活跃实例 2001 → 入；other 无 → 不入）
            (aggregate.activeJobsAttachedTo("join").map { it.id }) shouldBe listOf(4001L)
            // activeInScope：out-of-subtree 实例 / 终态实例 / 终态任务组合
            val set = aggregate.activeInScope(1001L)
            withClue("2005 out-of-subtree 不入集") { (set.activityInsts.none { it.id == 2005L }).shouldBeTrue() }
            withClue("COMPLETED 实例不入集") { (set.activityInsts.none { it.state == ActivityInstState.COMPLETED }).shouldBeTrue() }
            withClue("COMPLETED 任务不入集") { (set.tasks.none { it.state == TaskState.COMPLETED }).shouldBeTrue() }
            // out-of-subtree 实例（2005）的任务不入集
            withClue("out-of-subtree 实例任务不入集") { (set.tasks.none { it.id == 3004L }).shouldBeTrue() }
        }

        // ---- reject 合法性白名单命中臂（start 经瞬态历史入已经过集）----

        test("reject 白名单命中且已经过放行") {
            val whitelistIr =
                twoTaskIr().let { d ->
                    d.copy(
                        nodes =
                            d.nodes.map {
                                if (it.key ==
                                    "t2"
                                ) {
                                    it.copy(operations = OperationsIr(rejectToNodes = listOf("start")))
                                } else {
                                    it
                                }
                            },
                    )
                }
            val h = Harness(whitelistIr)
            h.start()
            h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
            val t2 = h.store.tasksOf("BK-1").first { it.nodeKey == "t2" && !it.state.isFinal }
            // start ∈ 已经过 ∧ ∈ 白名单 → 合法（正向白名单命中）
            h.dispatcher.dispatch(FlowCommand.Reject(t2.id, "start", "意见", "alice")).summary["target"] shouldBe "start"
        }

        // ---- evaluateCondition 无条件边恒真臂 ----

        test("无条件边求值恒真") {
            val h = Harness(linearIr())
            h.start()
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
            val ctx = ctxOf(h, aggregate, FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null))
            ctx.evaluateCondition(edgeOf("x", "t1", "end")).shouldBeTrue()
        }

        // ---- toDockOrPass Docked 臂 ----

        test("toDockOrPass Docked 臂直连") {
            val docked = DockResult.Docked(WaitReason.USER_TASK).toDockOrPass()
            docked shouldBe DockOrPass.Dock(WaitReason.USER_TASK)
        }

        // ---- registerHostJobs 直连臂（task?.id 空与实两态）----

        test("宿主随行作业 MI 无直挂任务臂") {
            val h = Harness(miBoundaryIr())
            h.start()
            // MI 父行无直挂任务 → 边界作业 taskId = null（task?.id 空臂）；TIMEOUT_ACTION 作业同
            (h.store.jobsOf("BK-1").all { it.taskId == null }).shouldBeTrue()
            (h.store.jobsOf("BK-1").count { it.type == JobType.TIMEOUT_ACTION }) shouldBe 1
        }

        // ---- 加签 childIndex 零臂（父行无既有子行）----

        test("加签零既有子行索引为零") {
            val h = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2")))
            seedInstance(
                h.store,
                miIr(approvalM(2)),
                "BK-1",
                executions = listOf(seedExecution(1001, "BK-1", "mi")),
                insts =
                    listOf(
                        seedInst(2001, "BK-1", 1001, "mi", miRole = MiRole.PARENT).apply {
                            miTotal = 1
                            miActive = 1
                        },
                    ),
                tasks = listOf(seedTask(3001, "BK-1", 2001, "mi", miInstId = 2001)),
            )
            val receipt = h.dispatcher.dispatch(FlowCommand.AddSign(3001, "u9", "alice"))
            receipt.summary["miTotal"] shouldBe "2" // 1 + 1
            // 新增子行 childIndex = 0（无既有子行）
            (h.store.instsOf("BK-1").count { it.parentInstId == 2001L && it.miIndex == 0 }) shouldBe 1
        }

        // ---- 迁移 join 记账映射缺失与过滤组合 ----

        test("迁移 join 记账映射缺失与终态过滤") {
            val h = Harness(forkJoinIr())
            seedInstance(
                h.store,
                forkJoinIr(),
                "BK-1",
                executions = listOf(seedExecution(1001, "BK-1", "join")),
                insts =
                    listOf(
                        seedInst(2001, "BK-1", 1001, "join", forkBase = 2),
                        seedInst(2002, "BK-1", 1001, "join", state = ActivityInstState.COMPLETED, forkBase = 2),
                        seedInst(2003, "BK-1", 1001, "join"),
                    ),
                jobs =
                    listOf(
                        seedTimerJob(4001, "BK-1", "join", "join"),
                        // DONE 作业同键挂 join：过滤臂若失效会被一并重挂到 join1
                        seedTimerJob(4002, "BK-1", "join", "join", state = JobState.DONE),
                    ),
            )
            // join 记账映射缺失（记账行在映射外）
            assertCode(42260) {
                h.dispatcher.dispatch(
                    FlowCommand.Migrate(
                        "BK-1",
                        "proc",
                        2,
                        forkJoinIr(),
                        mapOf("start" to "start", "fork" to "fork", "a" to "a", "b" to "b", "end" to "end"),
                        Harness.ACTOR,
                    ),
                )
            }
            // 原「DONE 作业不入重映射」段用恒等映射（join→join）+ 目标版 = 源 IR：重挂写入即读回同值，
            // 过滤臂与重映射臂都不可观察。现目标版把 join 改名 join1（同型 PARALLEL_GATEWAY，
            // 入边随改名保持入度 2 = forkBase——预检 join 基数一致臂过，MigrateHandler.kt:131-137），
            // 映射 join→join1 后 :44-45 重挂与 :42 终态过滤各有可失败断言。
            val joinTarget =
                irOf(
                    nodes = forkJoinIr().nodes.map { if (it.key == "join") it.copy(key = "join1") else it },
                    edges =
                        forkJoinIr().edges.map {
                            when {
                                it.target == "join" -> it.copy(target = "join1")
                                it.source == "join" -> it.copy(source = "join1")
                                else -> it
                            }
                        },
                )
            h.dispatcher.dispatch(
                FlowCommand.Migrate(
                    "BK-1",
                    "proc",
                    2,
                    joinTarget,
                    mapOf("start" to "start", "fork" to "fork", "a" to "a", "b" to "b", "join" to "join1", "end" to "end"),
                    Harness.ACTOR,
                ),
            )
            // 非终态作业随映射重挂双键（MigrateHandler.kt:44-45）
            val remapped = h.store.jobsOf("BK-1").single { it.id == 4001L }
            remapped.nodeKey shouldBe "join1"
            remapped.attachedToKey shouldBe "join1"
            // DONE 作业不入重映射（MigrateHandler.kt:42 filter）：同键也保持原挂接键
            val doneJob = h.store.jobsOf("BK-1").single { it.id == 4002L }
            doneJob.state shouldBe JobState.DONE
            doneJob.nodeKey shouldBe "join"
            doneJob.attachedToKey shouldBe "join"
        }

        // ---- hostCancelSet 组合补臂 ----

        test("hostCancelSet 子树外执行与终态组合") {
            val h = Harness(boundaryIr())
            h.start()
            seedInstance(
                h.store,
                boundaryIr(),
                "BK-X",
                executions =
                    listOf(
                        seedExecution(1001, "BK-X", "t1"),
                        seedExecution(1002, "BK-X", "t1", state = ExecutionState.TERMINATED, parentExecutionId = 1001),
                    ),
                insts =
                    listOf(
                        seedInst(2001, "BK-X", 1001, "t1"),
                        seedInst(2002, "BK-X", 1001, "t1", state = ActivityInstState.COMPLETED),
                        seedInst(2003, "BK-X", 1002, "t1"),
                    ),
                tasks =
                    listOf(
                        seedTask(3001, "BK-X", 2001, "t1"),
                        seedTask(3002, "BK-X", 2001, "t1", state = TaskState.COMPLETED),
                        seedTask(3003, "BK-X", 2003, "t1"),
                    ),
            )
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-X"), TestRowIds())
            val ctx = CommandContext(FlowCommand.Start("BK-X", "proc", Harness.ACTOR, null), h.ir, 1, aggregate, h.deps)
            val set = HostCancelSetBridge.hostCancelSet(ctx, aggregate.root(), "t1")
            // 终态执行 1002 的子树外行不入（1003 挂其下）；终态活动/任务不入
            (set.activityInsts.map { it.id }) shouldBe listOf(2001L)
            (set.tasks.map { it.id }) shouldBe listOf(3001L)
        }

        // ---- finishSubprocess 空父执行 requireNotNull 臂 ----

        test("finishSubprocess 空父执行防御") {
            val h = Harness(subprocessIr())
            h.start()
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
            val ctx = ctxOf(h, aggregate, FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null))
            val scopeExec = aggregate.executions.values.single { it.scope == ScopeType.SUBPROCESS }
            val orphan = scopeExec.copy(parentExecutionId = null)
            val ex = shouldThrow<IllegalArgumentException> { ScopeResolver.finishSubprocess(ctx, orphan) }
            withClue("实际：${ex.message}") {
                ex.message
                    .orEmpty()
                    .contains("父执行")
                    .shouldBeTrue()
            }
        }

        // ---- scopeOf 游离子执行（parent 缺失——?: -1 臂）----

        test("scopeOf 游离子流程执行回退根") {
            val h = Harness(subprocessIr())
            h.start()
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
            val ctx = ctxOf(h, aggregate, FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null))
            val stray =
                ExecutionRow(
                    id = 9999,
                    instanceId = "BK-1",
                    parentExecutionId = null,
                    businessKey = null,
                    activityId = "sp",
                    scope = ScopeType.SUBPROCESS,
                    state = ExecutionState.RUNNING,
                    isActive = true,
                    startedAt = TEST_NOW,
                )
            aggregate.executions[stray.id] = stray
            ScopeResolver.scopeOf(ctx, "sp").id shouldBe aggregate.root().id
            // 内部作用域执行终结后查询内部任务：首层无匹配 → 沿 parentKey 游走至根（walk 臂），
            // 迭代途中游离 SUBPROCESS（parent 空 → -1 臂）与终结态（isTerminal F 臂）均不入
            val innerExec = aggregate.executions.values.first { it.scope == ScopeType.SUBPROCESS && it.id != stray.id }
            innerExec.state = ExecutionState.TERMINATED
            aggregate.executions[innerExec.id] = innerExec
            ScopeResolver.scopeOf(ctx, "spTask").id shouldBe aggregate.root().id
        }
    })

private fun ctxOf(
    h: Harness,
    aggregate: ExecutionAggregate,
    command: FlowCommand,
): CommandContext = CommandContext(command, h.ir, 1, aggregate, h.deps)

private fun assertCode(
    code: Int,
    block: () -> Unit,
) {
    val e = shouldThrow<KortexException> { block() }
    e.errorCode.code shouldBe code
}

private fun miBoundaryIr(): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("mi", NodeType.MI_TASK) {
                    copy(
                        approval = ApprovalIr(ApprovalPolicyIr.ALL),
                        timer =
                            TimerIr("PT1H"),
                        timeout =
                            TimeoutIr(
                                actions = listOf(TimeoutActionIr.URGE),
                            ),
                    )
                },
                nodeOf("bd", NodeType.BOUNDARY_TIMER) {
                    copy(
                        attachedTo = "mi",
                        cancelActivity = false,
                        timer =
                            TimerIr("PT2H"),
                    )
                },
                nodeOf("end", NodeType.END),
                nodeOf("bdEnd", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e1", "start", "mi"),
                edgeOf("e2", "mi", "end"),
                edgeOf("be1", "bd", "bdEnd"),
            ),
    )

/** hostCancelSet 直测桥 */
private object HostCancelSetBridge {
    fun hostCancelSet(
        ctx: CommandContext,
        exec: ExecutionRow,
        hostKey: String,
    ): CancelSet =
        BoundaryTimerFireHandler
            .hostCancelSet(ctx, exec, hostKey)
}
