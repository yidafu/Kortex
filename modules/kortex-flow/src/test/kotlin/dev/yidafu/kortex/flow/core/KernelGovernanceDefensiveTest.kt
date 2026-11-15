package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.handlers.AddSignHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.RejectHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.RemoveSignHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.TransferHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.requireInst
import dev.yidafu.kortex.flow.core.kernel.command.handlers.requireTask
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceBinding
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.flow.core.kernel.engine.MiTaskBehavior
import dev.yidafu.kortex.flow.core.kernel.eval.IllegalConditionException
import dev.yidafu.kortex.flow.core.kernel.eval.UelTranslator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 行为域：治理命令防御族：终态幂等、reject/transfer 缺行、迁移预检。原文件名按「覆盖率补测第 N 轮」编号，无业务语义，已按被测面重命名。 */
class KernelGovernanceDefensiveTest {
    private fun assertCode(
        code: Int,
        block: () -> Unit,
    ) {
        val e = assertFailsWith<KortexException> { block() }
        assertEquals(code, e.errorCode.code)
    }

    private fun ctxOf(
        h: Harness,
        aggregate: ExecutionAggregate,
        command: FlowCommand,
        ir: ProcessIr = h.ir,
    ): CommandContext = CommandContext(command, ir, 1, aggregate, h.deps)

    // ---- 终态 + 幂等键空值组合臂 ----

    @Test
    fun `终态任务无幂等键直接 40966`() {
        val h = Harness(linearIr())
        seedInstance(
            h.store,
            linearIr(),
            "BK-1",
            executions = listOf(seedExecution(1001, "BK-1", "end", state = ExecutionState.COMPLETED, isActive = false)),
            insts = listOf(seedInst(2001, "BK-1", 1001, "t1", state = ActivityInstState.COMPLETED)),
            tasks = listOf(seedTask(3001, "BK-1", 2001, "t1", assignee = "alice", state = TaskState.COMPLETED)),
        )
        assertCode(40966) { h.dispatcher.dispatch(FlowCommand.TaskComplete(3001, Vote.APPROVE, null, "alice")) }
        assertCode(40966) { h.dispatcher.dispatch(FlowCommand.Reject(3001, "t1", "意见", "alice")) }
        assertCode(40966) { h.dispatcher.dispatch(FlowCommand.Transfer(3001, "bob", "alice")) }
    }

    @Test
    fun `reject 与 transfer 的任务节点缺失防御`() {
        val h = Harness(linearIr())
        seedInstance(
            h.store,
            linearIr(),
            "BK-1",
            executions = listOf(seedExecution(1001, "BK-1", "t1")),
            insts = listOf(seedInst(2001, "BK-1", 1001, "t1")),
            tasks = listOf(seedTask(3001, "BK-1", 2001, "ghost")),
        )
        assertDefensive {
            RejectHandler.apply(
                ctxOf(h, ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds()), FlowCommand.Reject(3001, "t1", "意见", "alice")),
            )
        }
        assertDefensive {
            TransferHandler.apply(
                ctxOf(h, ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds()), FlowCommand.Transfer(3001, "bob", "alice")),
            )
        }
    }

    @Test
    fun `reject 作用域内兄弟执行一并终结`() {
        val h = Harness(twoTaskIr())
        h.start()
        h.store.instance("BK-1").executions[1002] =
            seedExecution(1002, "BK-1", "t1", parentExecutionId = h.store.root("BK-1").id)
        h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
        val t2 = h.store.tasksOf("BK-1").first { it.nodeKey == "t2" && !it.state.isFinal }
        h.dispatcher.dispatch(FlowCommand.Reject(t2.id, "t1", "打回", "alice"))
        assertEquals(
            ExecutionState.TERMINATED,
            h.store
                .instance("BK-1")
                .executions
                .getValue(1002L)
                .state,
        )
    }

    // ---- 迁移回退臂与预检补臂 ----

    @Test
    fun `迁移终态执行共存与作业双键回退`() {
        val h = Harness(twoTaskIr())
        seedInstance(
            h.store,
            twoTaskIr(),
            "BK-1",
            executions =
                listOf(
                    seedExecution(1001, "BK-1", "t1"),
                    seedExecution(1002, "BK-1", "end", state = ExecutionState.TERMINATED, isActive = false),
                ),
            jobs =
                listOf(
                    seedTimerJob(4001, "BK-1", "bd", "bd"),
                    seedTimerJob(4002, "BK-1", "bd", "bd", state = JobState.DONE),
                ),
        )
        val receipt =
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
        assertEquals("MIGRATE", receipt.trigger)
        val job = h.store.jobsOf("BK-1").single { it.id == 4001L }
        assertEquals("bd", job.nodeKey)
        assertEquals("bd", job.attachedToKey)
    }

    @Test
    fun `迁移预检 join 记账映射缺失与源节点缺失防御`() {
        val h = Harness(forkJoinIr())
        seedInstance(
            h.store,
            forkJoinIr(),
            "BK-1",
            executions = listOf(seedExecution(1001, "BK-1", "join")),
            insts = listOf(seedInst(2001, "BK-1", 1001, "join", forkBase = 2)),
        )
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
        h.store
            .instance("BK-1")
            .executions
            .getValue(1001)
            .activityId = "ghost"
        assertCode(50001) {
            h.dispatcher.dispatch(
                FlowCommand.Migrate(
                    "BK-1",
                    "proc",
                    2,
                    forkJoinIr(),
                    mapOf("start" to "start", "fork" to "fork", "a" to "a", "b" to "b", "join" to "join", "end" to "end", "ghost" to "a"),
                    Harness.ACTOR,
                ),
            )
        }
    }

    // ---- 挂起 / 恢复过滤空集臂 ----

    @Test
    fun `挂起恢复作业过滤空集`() {
        val h = Harness(linearIr())
        seedInstance(
            h.store,
            linearIr(),
            "BK-1",
            executions = listOf(seedExecution(1001, "BK-1", "t1")),
            insts = listOf(seedInst(2001, "BK-1", 1001, "t1")),
            tasks = listOf(seedTask(3001, "BK-1", 2001, "t1")),
            jobs = listOf(seedTimerJob(4001, "BK-1", "bd", "t1").apply { state = JobState.DONE }),
        )
        h.dispatcher.dispatch(FlowCommand.Suspend("BK-1", "alice"))
        assertEquals(ExecutionState.SUSPENDED, h.store.root("BK-1").state)
        assertTrue(h.store.jobsOf("BK-1").all { it.state == JobState.DONE })
        h.dispatcher.dispatch(FlowCommand.Resume("BK-1", "alice"))
        assertEquals(ExecutionState.RUNNING, h.store.root("BK-1").state)
    }

    // ---- 加减签防御（父行节点缺失 / 父行执行缺失）----

    @Test
    fun `加减签父行节点缺失防御臂`() {
        val h = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2")))
        seedInstance(
            h.store,
            miIr(approvalM(2)),
            "BK-1",
            executions = listOf(seedExecution(1001, "BK-1", "mi")),
            insts = listOf(seedInst(2001, "BK-1", 1001, "ghost", miRole = MiRole.PARENT)),
            tasks = listOf(seedTask(3001, "BK-1", 2001, "ghost", miInstId = 2001)),
        )
        assertDefensive {
            AddSignHandler.apply(
                ctxOf(h, ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds()), FlowCommand.AddSign(3001, "u9", "alice", null)),
            )
        }
        assertDefensive {
            RemoveSignHandler.apply(
                ctxOf(h, ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds()), FlowCommand.RemoveSign(3001, "alice", null)),
            )
        }
    }

    @Test
    fun `加签父行执行缺失防御臂`() {
        val h = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2")))
        seedInstance(
            h.store,
            miIr(approvalM(2)),
            "BK-1",
            executions = listOf(seedExecution(1001, "BK-1", "mi")),
            insts = listOf(seedInst(2001, "BK-1", 7777, "mi", miRole = MiRole.PARENT)),
            tasks = listOf(seedTask(3001, "BK-1", 2001, "mi", miInstId = 2001)),
        )
        assertDefensive {
            AddSignHandler.apply(
                ctxOf(h, ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds()), FlowCommand.AddSign(3001, "u9", "alice", null)),
            )
        }
    }

    @Test
    fun `spawnNext 父行执行缺失防御`() {
        val h =
            Harness(miIr(ApprovalIr(ApprovalPolicyIr.ALL, sequential = true)), assignment = FakeAssignment(default = listOf("u1", "u2")))
        h.start()
        val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
        val ctx = ctxOf(h, aggregate, FlowCommand.TaskComplete(1, Vote.APPROVE, null, "u1", null))
        val parent = aggregate.instsOfNode("mi").single { it.miRole == MiRole.PARENT }
        val orphan =
            parent.copy(executionId = 7777).apply {
                miCompleted = 0
                miActive = 0
            }
        assertDefensive { MiTaskBehavior.spawnNext(ctx, h.ir.node("mi")!!, orphan) }
    }

    @Test
    fun `requireTask 与 requireInst 直连`() {
        val h = Harness(linearIr())
        h.start()
        val ctx = ctxOf(h, ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds()), FlowCommand.Claim(9999, "alice", null))
        assertDefensive { requireTask(ctx, 9999) }
        assertDefensive { requireInst(ctx, 9999) }
    }

    // ---- 求值包裹臂 ----

    @Test
    fun `UEL 未闭合包裹拒收`() {
        val unclosed = assertFailsWith<IllegalConditionException> { UelTranslator.translate("\${a == true") }
        assertTrue(unclosed.message.orEmpty().contains("包裹形态"), "实际：${unclosed.message}")
        assertTrue(unclosed.message.orEmpty().contains("a == true"), "异常须回显源条件")
        val stray = assertFailsWith<IllegalConditionException> { UelTranslator.translate("x} tail") }
        assertTrue(stray.message.orEmpty().contains("包裹形态"), "实际：${stray.message}")
        assertTrue(stray.message.orEmpty().contains("x} tail"), "异常须回显源条件")
    }

    // ---- 聚合查询面过滤组合臂 ----

    @Test
    fun `聚合查询面过滤组合`() {
        val h = Harness(linearIr())
        seedInstance(
            h.store,
            linearIr(),
            "BK-1",
            executions =
                listOf(
                    seedExecution(1001, "BK-1", "t1"),
                    seedExecution(1002, "BK-1", "t1", state = ExecutionState.TERMINATED),
                ),
            insts = listOf(seedInst(2001, "BK-1", 1001, "t1")),
            tasks =
                listOf(
                    seedTask(3001, "BK-1", 2001, "t1"),
                    seedTask(3002, "BK-1", 2001, "t1", state = TaskState.COMPLETED),
                ),
            jobs =
                listOf(
                    seedTimerJob(4001, "BK-1", "bd", "t1"),
                    seedTimerJob(4002, "BK-1", "bd", "t1", state = JobState.DEAD),
                    seedTimerJob(4003, "BK-1", "other", "other"),
                ),
        )
        val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
        // 终态执行（仍携活动键）不入停靠查询
        assertEquals(listOf(1001L), aggregate.runningExecutionsAt("t1").map { it.id })
        // 终态任务不入活动任务查询
        assertEquals(listOf(3001L), aggregate.activeTasksOfNode("t1").map { it.id })
        // DEAD / 异节点作业不入挂接查询
        assertEquals(listOf(4001L), aggregate.activeJobsAttachedTo("t1").map { it.id })
        // 作用域作业：any-false（挂接节点无活跃实例）臂
        val cancelSet = aggregate.activeInScope(1001L)
        assertTrue(cancelSet.jobs.none { it.attachedToKey == "other" })
    }

    // ---- flush 绑定非新实例强空臂 ----

    @Test
    fun `非新实例不落新实例绑定`() {
        val h = Harness(linearIr())
        seedInstance(
            h.store,
            linearIr(),
            "BK-1",
            executions = listOf(seedExecution(1001, "BK-1", "t1")),
        )
        val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
        aggregate.instanceBinding = InstanceBinding(linearIr(), "proc", 9)
        aggregate.root().startedBy = "reassign"
        aggregate.markDirty(aggregate.root())
        aggregate.flush(h.deps.store)
        assertTrue(
            h.store.appliedChanges
                .single()
                .newInstanceBinding == null,
        )
    }

    private fun assertDefensive(block: () -> Unit) {
        val e = assertFailsWith<KortexException> { block() }
        assertEquals(FlowErrorCodes.KERNEL_DEFENSIVE.code, e.errorCode.code)
    }
}
