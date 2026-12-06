package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.OperationsIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.handlers.BoundaryTimerFireHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.ResumeHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.SkipHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.SuspendHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.TimeoutActionHandler
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceBinding
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 行为域：调度/边界 handler 直连族与历史表落库。原文件名按「覆盖率补测第 N 轮」编号，无业务语义，已按被测面重命名。 */
class KernelSchedulerHandlersTest {
    private fun ctxOf(
        h: Harness,
        command: FlowCommand,
        businessKey: String = "BK-1",
        aggregate: ExecutionAggregate? = null,
    ): CommandContext {
        val snapshot = h.store.loadInstance(businessKey)!!
        return CommandContext(command, snapshot.ir, snapshot.version, aggregate ?: ExecutionAggregate(snapshot, TestRowIds()), h.deps)
    }

    private fun assertCode(
        code: Int,
        block: () -> Unit,
    ) {
        val e = assertFailsWith<KortexException> { block() }
        assertEquals(code, e.errorCode.code)
    }

    private fun assertDefensive(block: () -> Unit) {
        assertCode(FlowErrorCodes.KERNEL_DEFENSIVE.code, block)
    }

    // ---- BoundaryTimerFire：handler 直连（gone / DONE / 未认领均可达）----

    @Test
    fun `边界作业 handler 直连三臂`() {
        val h = Harness(boundaryIr())
        h.start()
        // gone：聚合中无此作业（handler 级回执——dispatcher 装载层之外的直连面）
        val gone = BoundaryTimerFireHandler.apply(ctxOf(h, FlowCommand.BoundaryTimerFire(999)))
        assertEquals("JOB_GONE", gone.summary["outcome"])
        // 未认领（READY ≠ LOCKED）→ 40950
        val readyJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMER }
        assertCode(40950) { BoundaryTimerFireHandler.apply(ctxOf(h, FlowCommand.BoundaryTimerFire(readyJob.id))) }
        // 宿主实例全 COMPLETED → hostInsts 空集 → SKIPPED 臂
        val inst = h.store.instsOf("BK-1").single()
        inst.state = dev.yidafu.kortex.flow.core.kernel.ActivityInstState.COMPLETED
        val timerJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMER }
        timerJob.state = JobState.LOCKED
        val skipped = BoundaryTimerFireHandler.apply(ctxOf(h, FlowCommand.BoundaryTimerFire(timerJob.id)))
        assertEquals("SKIPPED", skipped.summary["outcome"])
        // DONE：已完结作业幂等回执
        timerJob.state = JobState.DONE
        val receipt = BoundaryTimerFireHandler.apply(ctxOf(h, FlowCommand.BoundaryTimerFire(timerJob.id)))
        assertEquals("ALREADY_DONE", receipt.summary["outcome"])
    }

    // ---- TimeoutAction：handler 直连（gone / DONE / 未认领 / REMIND 空 task）----

    @Test
    fun `超时动作 handler 直连臂`() {
        val h = Harness(boundaryIr())
        h.start()
        val actionJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
        assertCode(40950) { TimeoutActionHandler.apply(ctxOf(h, FlowCommand.TimeoutAction(actionJob.id))) }
        actionJob.state = JobState.LOCKED
        // taskId 缺失 → TASK_GONE 臂
        actionJob.payload = actionJob.payload!!.copy(action = "AUTO_APPROVE", taskId = null)
        val receipt = TimeoutActionHandler.apply(ctxOf(h, FlowCommand.TimeoutAction(actionJob.id)))
        assertEquals("TASK_GONE", receipt.summary["outcome"])
    }

    // ---- Skip：handler 直连（活动实例缺失 / 终态 / 目标缺失 / 执行缺失）----

    @Test
    fun `skip handler 直连防御臂`() {
        val h = Harness(twoTaskIr())
        seedInstance(
            h.store,
            twoTaskIr(),
            "BK-1",
            executions = listOf(seedExecution(1001, "BK-1", "t1")),
            insts =
                listOf(
                    seedInst(2001, "BK-1", 1001, "t1"),
                    seedInst(2002, "BK-1", 1001, "t1", state = ActivityInstState.COMPLETED),
                    seedInst(2003, "BK-1", 7777, "t1"),
                ),
            tasks = listOf(seedTask(3001, "BK-1", 2001, "t1")),
        )
        // 活动实例不存在（直连面——dispatcher 装载层先拦，此处 handler 自身防御）
        assertCode(40950) {
            SkipHandler.apply(
                ctxOf(
                    h,
                    FlowCommand.Skip(9999, "t2", "x", "admin"),
                    aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds()),
                ),
            )
        }
        // 终态活动实例
        val finalAgg = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
        assertCode(40966) { SkipHandler.apply(ctxOf(h, FlowCommand.Skip(2002, "t2", "x", "admin"), aggregate = finalAgg)) }
        // 目标节点缺失（V1 拦截面外）
        val ghostAgg = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
        assertDefensive { SkipHandler.apply(ctxOf(h, FlowCommand.Skip(2001, "ghost", "x", "admin"), aggregate = ghostAgg)) }
        // 挂接执行缺失（I7 违例路径）
        val orphanExecAgg = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
        assertDefensive { SkipHandler.apply(ctxOf(h, FlowCommand.Skip(2003, "t2", "x", "admin"), aggregate = orphanExecAgg)) }
    }

    // ---- 挂起 / 恢复 handler 直连（终态臂）----

    @Test
    fun `挂起恢复终态直连臂`() {
        val h = Harness(linearIr())
        h.start()
        h.dispatcher.dispatch(FlowCommand.ForceTerminate("BK-1", "x", "admin"))
        val root = h.store.root("BK-1")
        assertCode(40950) { SuspendHandler.apply(ctxOf(h, command = FlowCommand.Suspend("BK-1", "alice"))) }
        assertCode(40950) { ResumeHandler.apply(ctxOf(h, FlowCommand.Resume("BK-1", "alice"))) }
        assertEquals(ExecutionState.TERMINATED, root.state)
    }

    // ---- reject / transfer 组合臂 ----

    @Test
    fun `reject 幂等键不匹配与白名单外目标`() {
        val h = Harness(linearIr())
        seedInstance(
            h.store,
            linearIr(),
            "BK-1",
            executions = listOf(seedExecution(1001, "BK-1", "end", state = ExecutionState.COMPLETED, isActive = false)),
            insts = listOf(seedInst(2001, "BK-1", 1001, "t1", state = ActivityInstState.COMPLETED)),
            tasks = listOf(seedTask(3001, "BK-1", 2001, "t1", assignee = "alice", state = TaskState.COMPLETED, idempotencyKey = "rk")),
        )
        assertCode(40966) { h.dispatcher.dispatch(FlowCommand.Reject(3001, "t1", "意见", "alice", idemKey = "other")) }
    }

    @Test
    fun `reject 白名单含目标但目标未经过`() {
        val whitelistIr =
            twoTaskIr().let { d ->
                d.copy(
                    nodes =
                        d.nodes.map {
                            if (it.key ==
                                "t2"
                            ) {
                                it.copy(operations = OperationsIr(rejectToNodes = listOf("end")))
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
        // end ∈ 白名单 ∧ ∉ 已经过集（尚未到过）→ 仍拒——合法性「已过」支独立失败臂（白名单支已满足）
        assertCode(40967) { h.dispatcher.dispatch(FlowCommand.Reject(t2.id, "end", "意见", "alice")) }
    }

    @Test
    fun `transfer 显式开启开关臂`() {
        val explicitOps =
            linearIr().let { d ->
                d.copy(
                    nodes =
                        d.nodes.map {
                            if (it.key ==
                                "t1"
                            ) {
                                it.copy(operations = OperationsIr(rejectEnabled = true, transferEnabled = true))
                            } else {
                                it
                            }
                        },
                )
            }
        val h = Harness(explicitOps)
        h.start()
        val task = h.store.singleTask("BK-1")
        h.dispatcher.dispatch(FlowCommand.Transfer(task.id, "bob", "alice"))
        assertEquals("bob", h.store.singleTask("BK-1").assignee)
    }

    // ---- 加签 childIndex 递增臂（零臂见 KernelMultiInstanceConvergenceTest）----

    @Test
    fun `加签在既有子行之上递增索引`() {
        val h = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2")))
        h.start()
        val first = h.store.tasksOf("BK-1")[0]
        // 既有子行 = 2；再加签 → childIndex = 2
        val added = h.dispatcher.dispatch(FlowCommand.AddSign(first.id, "u9", "u1"))
        assertEquals("3", added.summary["miTotal"])
    }

    // ---- registerHostJobs 直连臂（边界缺 timer / MI 宿主）----

    @Test
    fun `宿主随行作业登记防御臂`() {
        val badBoundary =
            irOf(
                nodes =
                    listOf(
                        nodeOf("start", NodeType.START),
                        nodeOf("t1", NodeType.USER_TASK),
                        nodeOf("bd", NodeType.BOUNDARY_TIMER) { copy(attachedTo = "t1") },
                        nodeOf("end", NodeType.END),
                    ),
                edges = listOf(edgeOf("e1", "start", "t1"), edgeOf("e2", "t1", "end")),
            )
        val h = Harness(badBoundary)
        assertDefensive { h.start() }
    }

    // ---- 挂起 / 恢复对已终结执行行的过滤臂 ----

    @Test
    fun `挂起恢复时已终结执行不入集`() {
        val h = Harness(twoTaskIr())
        h.start()
        h.store.instance("BK-1").executions[1002] =
            seedExecution(1002, "BK-1", "t1", state = ExecutionState.TERMINATED, parentExecutionId = h.store.root("BK-1").id)
        h.dispatcher.dispatch(FlowCommand.Suspend("BK-1", "alice"))
        h.dispatcher.dispatch(FlowCommand.Resume("BK-1", "alice"))
        assertEquals(
            ExecutionState.TERMINATED,
            h.store
                .instance("BK-1")
                .executions
                .getValue(1002L)
                .state,
        )
    }

    // ---- 迁移组合臂 ----

    @Test
    fun `迁移作业挂接键映射臂与终态作业过滤`() {
        val h = Harness(twoTaskIr())
        seedInstance(
            h.store,
            twoTaskIr(),
            "BK-1",
            executions = listOf(seedExecution(1001, "BK-1", "t1")),
            insts = listOf(seedInst(2001, "BK-1", 1001, "t1")),
            jobs =
                listOf(
                    seedTimerJob(4001, "BK-1", "t1", "t1"),
                    seedTimerJob(4002, "BK-1", "bd", "bd", state = JobState.DEAD),
                ),
        )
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
        val mapped = h.store.jobsOf("BK-1").single { it.id == 4001L }
        assertEquals("t1", mapped.nodeKey)
        assertEquals("t1", mapped.attachedToKey)
        assertEquals(
            JobState.DEAD,
            h.store
                .jobsOf("BK-1")
                .single { it.id == 4002L }
                .state,
        )
    }

    // ---- DockResult / waitOf 直连 ----

    @Test
    fun `DockResult 终结传播臂直连`() {
        assertEquals(
            dev.yidafu.kortex.flow.core.kernel.engine.DockOrPass
                .Complete(true),
            dev.yidafu.kortex.flow.core.kernel.engine.DockResult.InstanceTerminated
                .toDockOrPass(),
        )
        assertEquals(
            "USER_TASK",
            dev.yidafu.kortex.flow.core.kernel.engine.EngineOps.waitOf(
                dev.yidafu.kortex.flow.core.kernel.engine.DockResult.InstanceTerminated,
            ),
        )
    }

    // ---- FakeStore 历史落库消费 ----

    @Test
    fun `历史活动与任务两表随变更集落库`() {
        val h = Harness(linearIr())
        h.start()
        val task = h.store.singleTask("BK-1")
        h.dispatcher.dispatch(FlowCommand.Claim(task.id, "alice"))
        h.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, "done", "alice"))
        assertTrue(
            h.store
                .instance("BK-1")
                .hiActivities
                .isNotEmpty(),
        )
        assertTrue(
            h.store
                .instance("BK-1")
                .hiTasks
                .isNotEmpty(),
        )
        // 线性流程不含定时/边界节点，不产生作业——历史作业表不在此断言。
        // 旧第三断言 `hiJobs.isNotEmpty() || true` 恒真（且与线性流程事实相反），已删除。
    }

    // ---- 非新实例绑定强空（flush 组合）----

    @Test
    fun `非新实例 flush 绑定强空与历史追加`() {
        val h = Harness(linearIr())
        h.start()
        val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
        aggregate.instanceBinding = InstanceBinding(h.ir, "proc", 9)
        val root = aggregate.root()
        root.startedBy = "x"
        aggregate.markDirty(root)
        aggregate.flush(h.deps.store)
        assertTrue(
            h.store.appliedChanges
                .last()
                .newInstanceBinding == null,
        )
    }

    @Test
    fun `新建行同命令脏登记互斥（flush 排除臂）`() {
        val h = Harness(linearIr())
        seedInstance(
            h.store,
            linearIr(),
            "BK-1",
            executions = listOf(seedExecution(1001, "BK-1", "t1")),
            insts = listOf(seedInst(2001, "BK-1", 1001, "t1")),
        )
        val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
        val inst = aggregate.instsOfNode("t1").single()
        val task = aggregate.newTask(inst, "t1", listOf("alice"))
        aggregate.markDirty(task)
        val job = aggregate.newIntermediateJob("wait2", TEST_NOW)
        aggregate.markDirty(job)
        aggregate.flush(h.deps.store)
        val change = h.store.appliedChanges.last()
        // 新建行只进 insert 侧，不重复进 update 侧（§2.5.6 写序去重臂）
        assertEquals(listOf(task.id), change.insertTasks.map { it.id })
        assertTrue(change.updateTasks.none { it.id == task.id })
        assertEquals(listOf(job.id), change.insertJobs.map { it.id })
        assertTrue(change.updateJobs.none { it.id == job.id })
    }
}
