package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.definition.ir.TimerIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.CommandGuard
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.handlers.BoundaryTimerFireHandler
import dev.yidafu.kortex.flow.core.kernel.engine.AdvanceEngine
import dev.yidafu.kortex.flow.core.kernel.engine.CancelSet
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeResolver
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeType
import dev.yidafu.kortex.flow.core.kernel.ports.DefinitionSnapshotPort
import dev.yidafu.kortex.flow.core.kernel.ports.PublishedDefinition
import dev.yidafu.kortex.flow.core.kernel.ports.RowIdSequence
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** 行为域：聚合推进边界族：join/fork 组合、迁移作业挂接映射、MI 减签收敛、宿主取消集。原文件名按「覆盖率补测第 N 轮」编号，无业务语义，已按被测面重命名。 */
class KernelAggregateEdgeCasesTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("join 放行后接 fork 双出边组合") {
            val ir =
                irOf(
                    nodes =
                        listOf(
                            nodeOf("start", NodeType.START),
                            nodeOf("a", NodeType.USER_TASK),
                            nodeOf("b", NodeType.USER_TASK),
                            nodeOf("join", NodeType.PARALLEL_GATEWAY),
                            nodeOf("tA", NodeType.USER_TASK),
                            nodeOf("tB", NodeType.USER_TASK),
                            nodeOf("end", NodeType.END),
                        ),
                    edges =
                        listOf(
                            edgeOf("e1", "start", "a"),
                            edgeOf("e2", "start", "b"),
                            edgeOf("e3", "a", "join"),
                            edgeOf("e4", "b", "join"),
                            edgeOf("e5", "join", "tA"),
                            edgeOf("e6", "join", "tB"),
                            edgeOf("e7", "tA", "end"),
                            edgeOf("e8", "tB", "end"),
                        ),
                )
            val h = Harness(ir)
            val aggregate = ExecutionAggregate(null, TestRowIds())
            val ctx = CommandContext(FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null), ir, 1, aggregate, h.deps)
            val root = aggregate.newRootExecution("BK-1", Harness.ACTOR, "start", TEST_NOW)
            AdvanceEngine.advance(ctx, root)
            val child = aggregate.executions.values.first { !it.isRoot }
            root.activityId = "join"
            AdvanceEngine.advance(ctx, root)
            child.activityId = "join"
            AdvanceEngine.advance(ctx, child)
            // 放行 join → 双出边 fork → tA / tB 各停靠（join+fork 组合形态）
            aggregate.executions.values.size shouldBe 3
            (
                aggregate.executions.values
                    .filter { !it.isTerminal }
                    .mapNotNull { it.activityId }
                    .toSet()
            ) shouldBe setOf("tA", "tB")
            // a/b 两张在途任务 + tA/tB 两张新建任务并存（并行重入合法——无 (instance, activity) UQ）
            aggregate.tasks.values.size shouldBe 4
        }

        test("迁移作业挂接键回退臂与全量重映射") {
            val h = Harness(twoTaskIr())
            seedInstance(
                h.store,
                twoTaskIr(),
                "BK-1",
                executions = listOf(seedExecution(1001, "BK-1", "t1")),
                insts = listOf(seedInst(2001, "BK-1", 1001, "t1")),
                tasks = listOf(seedTask(3001, "BK-1", 2001, "t1")),
                jobs = listOf(seedTimerJob(4001, "BK-1", "bd", "t1")),
            )
            // 作业节点 bd 不在映射 → 键保持（回退臂）；t1 在映射 → 重映射
            val receipt =
                h.dispatcher.dispatch(
                    FlowCommand.Migrate(
                        "BK-1",
                        "proc",
                        2,
                        twoTaskIr(),
                        mapOf("start" to "start", "t1" to "t2", "t2" to "t2", "end" to "end"),
                        Harness.ACTOR,
                    ),
                )
            receipt.trigger shouldBe "MIGRATE"
            h.store.root("BK-1").activityId shouldBe "t2"
            val job = h.store.jobsOf("BK-1").single()
            job.nodeKey shouldBe "bd"
            job.attachedToKey shouldBe "t2"
        }

        test("MI-ALL 减签触发收敛（voter 为空臂）") {
            val h = Harness(miIr(approvalAll()), assignment = FakeAssignment(default = listOf("u1", "u2", "u3")))
            h.start()
            val tasks = h.store.tasksOf("BK-1").sortedBy { it.id }
            h.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[0].id, Vote.APPROVE, null, "u1"))
            h.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[1].id, Vote.APPROVE, null, "u2"))
            // 会签三席均由 FakeAssignment 生成，前两票完成后第三席仍未决——旧断言
            // `assertEquals("DOCKED", "DOCKED")` 是恒等字面量，改为校验真实席位基数。
            tasks.size shouldBe 3
            // 减签未决子任务：total 3→2，completed 2==2 → 收敛 → 实例完成（advanceMi voter=null 臂）
            val pending = h.store.tasksOf("BK-1").first { !it.state.isFinal }
            h.dispatcher.dispatch(FlowCommand.RemoveSign(pending.id, "u3"))
            h.store.root("BK-1").state shouldBe ExecutionState.COMPLETED
        }

        test("registerHostJobs MI 宿主无直挂任务") {
            val miBoundary =
                irOf(
                    nodes =
                        listOf(
                            nodeOf("start", NodeType.START),
                            nodeOf("mi", NodeType.MI_TASK) {
                                copy(approval = ApprovalIr(ApprovalPolicyIr.ALL))
                            },
                            nodeOf("bd", NodeType.BOUNDARY_TIMER) {
                                copy(
                                    attachedTo = "mi",
                                    cancelActivity = true,
                                    timer =
                                        TimerIr("PT1H"),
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
            val h = Harness(miBoundary, assignment = FakeAssignment(default = listOf("u1", "u2")))
            h.start()
            // MI 父行无直挂任务 → 边界作业 taskId = null（task?.id 空臂）
            val boundaryJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMER }
            boundaryJob.taskId shouldBe null
            boundaryJob.state shouldBe JobState.READY
        }

        test("hostCancelSet 直测——异节点活动与终态任务与 DEAD 作业") {
            val h = Harness(boundaryIr())
            h.start()
            // 高段行 id 计数器（避开已装载种子行 id 段）
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), SeedRowIds(5000))
            val hostExec = aggregate.root()
            // 非中断支子执行停靠 bdEnd（合法共存形态）+ 异节点活动实例 + 终态活动/任务 + DEAD 作业
            val branchExec = aggregate.newChildExecution(hostExec, ScopeType.PROCESS, "bdEnd", TEST_NOW)
            aggregate.newActivityInst(branchExec, "bdEnd", TEST_NOW)
            val hostInst = aggregate.instsOfNode("t1").single()
            val doneInst = aggregate.newActivityInst(hostExec, "t1", TEST_NOW)
            doneInst.state = ActivityInstState.COMPLETED
            val activeTask = aggregate.newTask(hostInst, "t1", listOf("alice"))
            val doneTask = aggregate.newTask(doneInst, "t1", listOf("alice"))
            doneTask.state = TaskState.COMPLETED
            val firedJob = aggregate.newBoundaryJob("bd", "t1", TEST_NOW, null, true)
            firedJob.state = JobState.LOCKED
            val deadJob = aggregate.newBoundaryJob("bd", "t1", TEST_NOW, null, true)
            deadJob.state = JobState.DEAD
            aggregate.newBoundaryJob("bdOther", "other", TEST_NOW, null, true)

            val set = BoundaryTimerHostCancelSetBridge.hostCancelSet(ctxOf(h, aggregate), hostExec, "t1")
            (set.activityInsts.map { it.id }) shouldBe listOf(hostInst.id)
            // 宿主在途任务 = 原任务 + 直测新建；COMPLETED 任务与 bdEnd 异节点任务不入集
            val originalTaskId = h.store.singleTask("BK-1").id
            (set.tasks.map { it.id }) shouldBe listOf(originalTaskId, activeTask.id)
            // 宿主挂接作业 = 原边界定时 + 原超时动作 + 直测新建；DEAD 与异节点作业不入集
            val originalJobs =
                h.store
                    .jobsOf("BK-1")
                    .map { it.id }
                    .sorted()
            (set.jobs.map { it.id }.sorted()) shouldBe (originalJobs + listOf(firedJob.id))
        }

        test("terminate 后 scopeOf 沿 parentKey 链走空回根") {
            val h = Harness(spTaskTerminated())
            seedInstance(
                h.store,
                spTaskTerminated(),
                "BK-1",
                executions = listOf(seedExecution(1001, "BK-1", "sp", state = ExecutionState.TERMINATED, isActive = false)),
                insts = listOf(seedInst(2001, "BK-1", 1001, "sp", state = ActivityInstState.COMPLETED)),
            )
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
            val ctx = CommandContext(FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null), h.ir, 1, aggregate, h.deps)
            // 目标作用域执行已 TERMINATED → 沿 parentKey 链走空 → 根执行
            ScopeResolver.scopeOf(ctx, "spTask").id shouldBe aggregate.root().id
        }

        test("守卫直测——定义缺失与任务缺失与签收身份臂") {
            val h = Harness(linearIr())
            h.start()

            fun ctxOf(
                command: FlowCommand,
                definitions: DefinitionSnapshotPort = h.deps.definitions,
            ): CommandContext {
                val snapshot = requireNotNull(h.store.loadInstance("BK-1"))
                val aggregate = ExecutionAggregate(snapshot, TestRowIds())
                val deps = h.deps.copy(definitions = definitions)
                return CommandContext(command, h.ir, 1, aggregate, deps)
            }
            val missingDef =
                object : DefinitionSnapshotPort {
                    override fun latestPublished(key: String): PublishedDefinition? = null
                }
            assertCode(40412) {
                CommandGuard.check(
                    FlowCommand.Start("BK-2", "proc", Harness.ACTOR, null),
                    ctxOf(FlowCommand.Start("BK-2", "proc", Harness.ACTOR, null), missingDef),
                )
            }
            assertCode(40414) { CommandGuard.check(FlowCommand.Claim(9999, "alice", null), ctxOf(FlowCommand.Claim(9999, "alice", null))) }
            val task = h.store.singleTask("BK-1")
            // 已签收任务 → 守卫直通（40965 归 handler）
            val claimed = task.copy(assignee = "alice", state = TaskState.CLAIMED)
            val claimedCtxCtx =
                ctxOf(FlowCommand.Claim(task.id, "alice", null)).let { ctx ->
                    CommandContext(ctx.command, ctx.ir, ctx.defVersion, ctx.aggregate.also { it.tasks[task.id] = claimed }, h.deps)
                }
            CommandGuard.check(FlowCommand.Claim(task.id, "alice", null), claimedCtxCtx)
            // 空候选待签收任务 → 守卫直通（候选空不构成身份拒绝）
            val openCtx =
                ctxOf(FlowCommand.Claim(task.id, "anyone", null)).let { ctx ->
                    CommandContext(
                        ctx.command,
                        ctx.ir,
                        ctx.defVersion,
                        ctx.aggregate.also {
                            it.tasks[task.id] =
                                task.copy(candidateUsers = emptyList())
                        },
                        h.deps,
                    )
                }
            CommandGuard.check(FlowCommand.Claim(task.id, "anyone", null), openCtx)
        }

        test("fork 子支终结传播经非 Docked 判定") {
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
            val h = Harness(ir)
            val aggregate = ExecutionAggregate(null, TestRowIds())
            val ctx = CommandContext(FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null), ir, 1, aggregate, h.deps)
            val root = aggregate.newRootExecution("BK-1", Harness.ACTOR, "start", TEST_NOW)
            AdvanceEngine.advance(ctx, root)
            root.state shouldBe ExecutionState.TERMINATED
        }
    })

private fun assertCode(
    code: Int,
    block: () -> Unit,
) {
    val e = shouldThrow<KortexException> { block() }
    e.errorCode.code shouldBe code
}

private fun ctxOf(
    h: Harness,
    aggregate: ExecutionAggregate,
): CommandContext = CommandContext(FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null), h.ir, 1, aggregate, h.deps)

/** 高段起始行 id 计数器（装载态聚合直测专用） */
private class SeedRowIds(
    private var n: Long,
) : RowIdSequence {
    override fun next(): Long = ++n
}

/** hostCancelSet 直测桥（internal 可见） */
private object BoundaryTimerHostCancelSetBridge {
    fun hostCancelSet(
        ctx: CommandContext,
        exec: ExecutionRow,
        hostKey: String,
    ): CancelSet =
        BoundaryTimerFireHandler
            .hostCancelSet(ctx, exec, hostKey)
}

private fun spTaskTerminated(): ProcessIr =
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
