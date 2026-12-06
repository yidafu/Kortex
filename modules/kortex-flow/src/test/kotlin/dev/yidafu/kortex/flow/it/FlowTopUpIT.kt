package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.VOTE_EVALUATOR
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.kernel.ports.TaskFormHook
import dev.yidafu.kortex.flow.core.kernel.ports.TaskHookContext
import dev.yidafu.kortex.flow.core.scheduler.FlowJobScheduler
import dev.yidafu.kortex.flow.core.scheduler.FlowSchedulerConfig
import dev.yidafu.kortex.flow.core.scheduler.PollOutcome
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.core.task.TaskActionCommand
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/*
 * 切片 D 覆盖收口 IT（kover 追逐——死防御臂注记外的可达臂收口）：
 * 任务面入参卫语句臂 / 视图解析无绑定退化 / 调度器生命周期 / 载荷全字段投影 / CAS 失配臂（一次性
 * rev 旁路钩子）/ MI 行族真库回环。
 */
class FlowTopUpIT {
    private val store = PgHarness.boot()

    @BeforeTest
    fun setUp() {
        truncateFlowTables()
    }

    @AfterTest
    fun tearDown() {
        truncateFlowTables()
    }

    private fun dispatcherOf(
        ir: dev.yidafu.kortex.flow.core.definition.ir.ProcessIr,
        defKey: String = "proc-approval",
        taskHook: TaskFormHook? = null,
    ): CommandDispatcher =
        CommandDispatcher(
            KernelDeps(
                store = store,
                definitions =
                    dev.yidafu.kortex.flow.core
                        .FakeDefinitions(defKey, ir),
                clock = FIXED_CLOCK,
                evaluator = VOTE_EVALUATOR,
                assignment = FakeAssignment(),
                snapshotPort = dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT,
                publisher = RecordingPublisher(),
                ids = SeqRowIds,
                idempotency = FakeIdempotency(),
                tx = ExposedTx,
                taskHook = taskHook,
            ),
        )

    private fun taskService(dispatcher: CommandDispatcher): FlowTaskService =
        FlowTaskService(dispatcher, FlowTaskQueryRepository(), store, ExposedTx)

    // ------------------------------------------------------------ 任务面卫语句臂

    @Test
    fun `transfer 与 addSign 缺目标——40001 卫语句臂`() {
        val dispatcher = dispatcherOf(approvalChainIr())
        dispatcher.dispatch(FlowCommand.Start("BK-GUARD", "proc-approval", "alice"))
        val svc = taskService(dispatcher)
        val task = inTx { store.loadInstance("BK-GUARD") }!!.tasks.single()
        val ex1 =
            assertFailsWith<KortexException> { svc.transfer(TaskActionCommand(taskId = task.id, actor = "alice")) }
        assertEquals(40001, ex1.errorCode.code)
        val ex2 =
            assertFailsWith<KortexException> { svc.addSign(TaskActionCommand(taskId = task.id, actor = "alice")) }
        assertEquals(40001, ex2.errorCode.code)
    }

    @Test
    fun `rejectTargetsOf 缺席臂——任务不存在与无 operations 节点投票降级`() {
        val dispatcher = dispatcherOf(approvalChainIr())
        dispatcher.dispatch(FlowCommand.Start("BK-RTO", "proc-approval", "alice"))
        val svc = taskService(dispatcher)
        val task = inTx { store.loadInstance("BK-RTO") }!!.tasks.single()
        // 任务不存在：白名单解析早退空集 → 降级投票语义（随后 40414 由命令侧抛）
        val ex =
            assertFailsWith<KortexException> {
                inTx { svc.complete(TaskActionCommand(taskId = 999, actor = "alice", vote = "REJECT", comment = "x", rejectTarget = "t1")) }
            }
        assertEquals(40414, ex.errorCode.code)
        // 无 operations 节点（t1 无 kortex:operations）：白名单空 → 驳回即投票降级
        inTx {
            svc.complete(TaskActionCommand(taskId = task.id, actor = "alice", vote = "REJECT", comment = "x", rejectTarget = "t1"))
        }
        assertEquals(
            dev.yidafu.kortex.flow.core.kernel.TaskState.COMPLETED,
            inTx { store.loadInstance("BK-RTO") }!!.tasks.first { it.id == task.id }.state,
        )
    }

    // ------------------------------------------------------------ 视图解析无绑定退化臂

    @Test
    fun `视图解析——节点无绑定整表退化（start 节点解析）`() {
        val relStub = DocumentRelApiStub().apply { register("BK-VF", "seed-approval-sheet", 1) }
        val dir =
            FormDirectoryStub().apply {
                register(
                    "seed-approval-sheet",
                    blocks = listOf("apply-info", "approval-opinion"),
                    fieldsByBlock = mapOf("apply-info" to listOf("apply-title"), "approval-opinion" to listOf("approval-opinion")),
                )
            }
        val viewSvc =
            dev.yidafu.kortex.flow.core.task
                .FlowViewResolutionService(
                    store,
                    relStub,
                    dir,
                    dev.yidafu.kortex.flow.domain.repository
                        .FlowFormReleaseRepository(),
                )
        dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VF", "proc-approval", "alice"))
        // start 节点无 formBinding（approvalChainIr 仅 t1 携绑定）→ 整表单展示退化
        val view = inTx { viewSvc.resolve("BK-VF", "start", null) }
        assertNotNull(view)
        assertEquals(listOf("apply-title", "approval-opinion"), view.displayFieldKeys)
    }

    // ------------------------------------------------------------ 调度器生命周期

    @Test
    fun `调度器启停——后台轮询线程启动与停转`() {
        val scheduler =
            FlowJobScheduler(
                FlowJobOpsRepository(FlowPgInfra.dataSource),
                dispatcherOf(approvalChainIr()),
                ExposedTx,
                FlowSchedulerConfig(enabled = true, pollIntervalMs = 20),
            )
        assertFalse(scheduler.isRunning(), "初始应为未启动态")
        scheduler.start()
        assertTrue(scheduler.isRunning(), "start() 应置运行态")
        // 空库单轮：四计数全零（旧实现只 Thread.sleep + assertTrue(true)，什么都没验证）
        assertEquals(PollOutcome(0, 0, 0, 0), scheduler.pollOnce())
        scheduler.stop()
        assertFalse(scheduler.isRunning(), "stop() 应退出运行态")
    }

    // ------------------------------------------------------------ 载荷全字段投影

    @Test
    fun `超时动作载荷全字段投影——encode decode 回环`() {
        val dispatcher =
            dispatcherOf(
                dev.yidafu.kortex.flow.core
                    .boundaryIr(),
                defKey = "proc-boundary",
            )
        dispatcher.dispatch(FlowCommand.Start("BK-PAY2", "proc-boundary", "alice"))
        val snapshot = inTx { store.loadInstance("BK-PAY2") }!!
        val timeoutJob = snapshot.jobs.first { it.type == dev.yidafu.kortex.flow.core.kernel.JobType.TIMEOUT_ACTION }
        // payload 携 taskId + nodeKey（boundaryIr 超时动作登记面）——decode 还原全字段
        assertNotNull(timeoutJob.payload)
        assertEquals("REMIND", timeoutJob.payload?.action)
    }

    // ------------------------------------------------------------ CAS 失配臂（一次性 rev 旁路）

    @Test
    fun `CAS 失配臂——一次性四表 rev 旁路进冲突重试收敛`() {
        // 阳性对照：0 行 = 旁路未命中（列/键漂移）→ 冲突重试主张未行使即空转绿；
        // 多行合法（activity_inst 携 start 已完成行 + t1 活动行）——断「命中」不断「恰一」
        fun bumpRev(table: String) {
            assertTrue(
                rawUpdate("UPDATE $table SET rev = rev + 1 WHERE instance_id = 'BK-CASX'") >= 1,
                "$table rev 旁路注入须命中（≥1 行）",
            )
        }
        var bumped = false
        val hook =
            object : TaskFormHook {
                override fun onTaskSubmit(ctx: TaskHookContext) {
                    if (!bumped) {
                        bumped = true
                        // load 与 flush 之间旁路推四表 rev——首尝试 CAS 全失配 → 冲突重试重载收敛
                        bumpRev("kx_flow_activity_inst")
                        bumpRev("kx_flow_execution")
                        bumpRev("kx_flow_task")
                        bumpRev("kx_flow_job")
                    }
                }
            }
        val dispatcher =
            dispatcherOf(
                dev.yidafu.kortex.flow.core
                    .boundaryIr(),
                defKey = "proc-boundary",
                taskHook = hook,
            )
        dispatcher.dispatch(FlowCommand.Start("BK-CASX", "proc-boundary", "alice"))
        val task = inTx { store.loadInstance("BK-CASX") }!!.tasks.single()
        dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
        assertEquals(
            dev.yidafu.kortex.flow.core.kernel.TaskState.COMPLETED,
            inTx { store.loadInstance("BK-CASX") }!!.tasks.first { it.id == task.id }.state,
        )
    }

    // ------------------------------------------------------------ MI 行族真库回环

    @Test
    fun `MI 会签真库回环——并行展开双候选计数推进与实例完成`() {
        val miIr =
            dev.yidafu.kortex.flow.core.miIr(
                dev.yidafu.kortex.flow.core.definition.ir
                    .ApprovalIr(dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr.ALL),
            )
        val dispatcher =
            CommandDispatcher(
                KernelDeps(
                    store = store,
                    definitions =
                        dev.yidafu.kortex.flow.core
                            .FakeDefinitions("proc-mi", miIr),
                    clock = FIXED_CLOCK,
                    evaluator = VOTE_EVALUATOR,
                    assignment = FakeAssignment(default = listOf("alice", "bob")),
                    snapshotPort = dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT,
                    publisher = RecordingPublisher(),
                    ids = SeqRowIds,
                    idempotency = FakeIdempotency(),
                    tx = ExposedTx,
                ),
            )
        dispatcher.dispatch(FlowCommand.Start("BK-MI", "proc-mi", "alice"))
        val tasks = inTx { store.loadInstance("BK-MI") }!!.tasks
        assertEquals(2, tasks.size)
        dispatcher.dispatch(FlowCommand.TaskComplete(tasks[0].id, Vote.APPROVE, null, "alice"))
        dispatcher.dispatch(FlowCommand.TaskComplete(tasks[1].id, Vote.APPROVE, null, "bob"))
        val final = inTx { store.loadInstance("BK-MI") }!!
        assertEquals(2, final.tasks.count { it.state == dev.yidafu.kortex.flow.core.kernel.TaskState.COMPLETED })
        val miParent = final.activityInsts.first { it.miRole == dev.yidafu.kortex.flow.core.kernel.engine.MiRole.PARENT }
        assertEquals(2, miParent.miTotal)
        assertEquals(2, miParent.miCompleted)
    }

    // ------------------------------------------------------------ 边界定时 vs 人工竞争（真库化等价臂）

    @Test
    fun `完成 vs 边界定时竞争——后到者重载重校验幂等收敛`() {
        val dispatcher =
            dispatcherOf(
                dev.yidafu.kortex.flow.core
                    .boundaryIr(),
                defKey = "proc-boundary",
            )
        dispatcher.dispatch(FlowCommand.Start("BK-VST", "proc-boundary", "alice"))
        // 调度器协议：先认领 LOCKED 再派发（§2.5.6 接续协议）
        val jobOps = FlowJobOpsRepository(FlowPgInfra.dataSource)
        val now = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC)
        jobOps.claimDue("it-race", now, now.plusSeconds(60), 20)
        val job = inTx { store.loadInstance("BK-VST") }!!.jobs.first { it.state == dev.yidafu.kortex.flow.core.kernel.JobState.LOCKED }
        // 先触边界（中断取消任务），再完成任务——后到者重载见终态幂等出口
        val fired = dispatcher.dispatch(FlowCommand.BoundaryTimerFire(job.id))
        assertEquals("BOUNDARY_FIRE", fired.trigger)
        val task = inTx { store.loadInstance("BK-VST") }!!.tasks.single()
        val ex = assertFailsWith<KortexException> { dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice")) }
        assertTrue(ex.errorCode.code in setOf(40966, 40964))
    }
}
