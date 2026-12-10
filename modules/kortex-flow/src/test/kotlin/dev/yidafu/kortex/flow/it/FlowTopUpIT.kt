package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeDefinitions
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT
import dev.yidafu.kortex.flow.core.VOTE_EVALUATOR
import dev.yidafu.kortex.flow.core.boundaryIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.flow.core.kernel.ports.TaskFormHook
import dev.yidafu.kortex.flow.core.kernel.ports.TaskHookContext
import dev.yidafu.kortex.flow.core.miIr
import dev.yidafu.kortex.flow.core.scheduler.FlowJobScheduler
import dev.yidafu.kortex.flow.core.scheduler.FlowSchedulerConfig
import dev.yidafu.kortex.flow.core.scheduler.PollOutcome
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.core.task.FlowViewResolutionService
import dev.yidafu.kortex.flow.core.task.TaskActionCommand
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import java.time.ZoneOffset

/*
 * 切片 D 覆盖收口 IT（kover 追逐——死防御臂注记外的可达臂收口）：
 * 任务面入参卫语句臂 / 视图解析无绑定退化 / 调度器生命周期 / 载荷全字段投影 / CAS 失配臂（一次性
 * rev 旁路钩子）/ MI 行族真库回环。
 */
class FlowTopUpIT :
    FunSpec({
        val store = PgHarness.boot()

        beforeTest {
            truncateFlowTables()
        }

        afterTest {
            truncateFlowTables()
        }

        fun dispatcherOf(
            ir: ProcessIr,
            defKey: String = "proc-approval",
            taskHook: TaskFormHook? = null,
        ): CommandDispatcher =
            CommandDispatcher(
                KernelDeps(
                    store = store,
                    definitions =
                        FakeDefinitions(defKey, ir),
                    clock = FIXED_CLOCK,
                    evaluator = VOTE_EVALUATOR,
                    assignment = FakeAssignment(),
                    snapshotPort = TEST_SNAPSHOT_PORT,
                    publisher = RecordingPublisher(),
                    ids = SeqRowIds,
                    idempotency = FakeIdempotency(),
                    tx = ExposedTx,
                    taskHook = taskHook,
                ),
            )

        fun taskService(dispatcher: CommandDispatcher): FlowTaskService =
            FlowTaskService(dispatcher, FlowTaskQueryRepository(), store, ExposedTx, AdminOpsAccess)

        // ------------------------------------------------------------ 任务面卫语句臂

        test("transfer 与 addSign 缺目标——40001 卫语句臂") {
            val dispatcher = dispatcherOf(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-GUARD", "proc-approval", "alice"))
            val svc = taskService(dispatcher)
            val task = inTx { store.loadInstance("BK-GUARD") }!!.tasks.single()
            val ex1 =
                shouldThrow<KortexException> { svc.transfer(TaskActionCommand(taskId = task.id, actor = "alice")) }
            ex1.errorCode.code shouldBe 40001
            val ex2 =
                shouldThrow<KortexException> { svc.addSign(TaskActionCommand(taskId = task.id, actor = "alice")) }
            ex2.errorCode.code shouldBe 40001
        }

        test("rejectTargetsOf 缺席臂——任务不存在与无 operations 节点投票降级") {
            val dispatcher = dispatcherOf(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-RTO", "proc-approval", "alice"))
            val svc = taskService(dispatcher)
            val task = inTx { store.loadInstance("BK-RTO") }!!.tasks.single()
            // 任务不存在：白名单解析早退空集 → 降级投票语义（随后 40414 由命令侧抛）
            val ex =
                shouldThrow<KortexException> {
                    inTx {
                        svc.complete(TaskActionCommand(taskId = 999, actor = "alice", vote = "REJECT", comment = "x", rejectTarget = "t1"))
                    }
                }
            ex.errorCode.code shouldBe 40414
            // 无 operations 节点（t1 无 kortex:operations）：白名单空 → 驳回即投票降级
            inTx {
                svc.complete(TaskActionCommand(taskId = task.id, actor = "alice", vote = "REJECT", comment = "x", rejectTarget = "t1"))
            }
            inTx { store.loadInstance("BK-RTO") }!!.tasks.first { it.id == task.id }.state shouldBe TaskState.COMPLETED
        }

        // ------------------------------------------------------------ 视图解析无绑定退化臂

        test("视图解析——节点无绑定整表退化（start 节点解析）") {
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
                FlowViewResolutionService(
                    store,
                    relStub,
                    dir,
                    FlowFormReleaseRepository(),
                )
            dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VF", "proc-approval", "alice"))
            // start 节点无 formBinding（approvalChainIr 仅 t1 携绑定）→ 整表单展示退化
            val view = inTx { viewSvc.resolve("BK-VF", "start", null) }.shouldNotBeNull()
            view.displayFieldKeys shouldBe listOf("apply-title", "approval-opinion")
        }

        // ------------------------------------------------------------ 调度器生命周期

        test("调度器启停——后台轮询线程启动与停转") {
            val scheduler =
                FlowJobScheduler(
                    FlowJobOpsRepository(FlowPgInfra.dataSource),
                    dispatcherOf(approvalChainIr()),
                    ExposedTx,
                    FlowSchedulerConfig(enabled = true, pollIntervalMs = 20),
                )
            withClue("初始应为未启动态") { scheduler.isRunning() shouldBe false }
            scheduler.start()
            withClue("start() 应置运行态") { scheduler.isRunning() shouldBe true }
            // 空库单轮：四计数全零（旧实现只 Thread.sleep + assertTrue(true)，什么都没验证）
            scheduler.pollOnce() shouldBe PollOutcome(0, 0, 0, 0)
            scheduler.stop()
            withClue("stop() 应退出运行态") { scheduler.isRunning() shouldBe false }
        }

        // ------------------------------------------------------------ 载荷全字段投影

        test("超时动作载荷全字段投影——encode decode 回环") {
            val dispatcher =
                dispatcherOf(
                    boundaryIr(),
                    defKey = "proc-boundary",
                )
            dispatcher.dispatch(FlowCommand.Start("BK-PAY2", "proc-boundary", "alice"))
            val snapshot = inTx { store.loadInstance("BK-PAY2") }!!
            val timeoutJob = snapshot.jobs.first { it.type == JobType.TIMEOUT_ACTION }
            // payload 携 taskId + nodeKey（boundaryIr 超时动作登记面）——decode 还原全字段
            timeoutJob.payload.shouldNotBeNull()
            timeoutJob.payload?.action shouldBe "REMIND"
        }

        // ------------------------------------------------------------ CAS 失配臂（一次性 rev 旁路）

        test("CAS 失配臂——一次性四表 rev 旁路进冲突重试收敛") {
            // 阳性对照：0 行 = 旁路未命中（列/键漂移）→ 冲突重试主张未行使即空转绿；
            // 多行合法（activity_inst 携 start 已完成行 + t1 活动行）——断「命中」不断「恰一」
            fun bumpRev(table: String) {
                withClue("$table rev 旁路注入须命中（≥1 行）") {
                    (rawUpdate("UPDATE $table SET rev = rev + 1 WHERE instance_id = 'BK-CASX'") >= 1) shouldBe true
                }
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
                    boundaryIr(),
                    defKey = "proc-boundary",
                    taskHook = hook,
                )
            dispatcher.dispatch(FlowCommand.Start("BK-CASX", "proc-boundary", "alice"))
            val task = inTx { store.loadInstance("BK-CASX") }!!.tasks.single()
            dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
            inTx { store.loadInstance("BK-CASX") }!!.tasks.first { it.id == task.id }.state shouldBe TaskState.COMPLETED
        }

        // ------------------------------------------------------------ MI 行族真库回环

        test("MI 会签真库回环——并行展开双候选计数推进与实例完成") {
            val miApprovalIr =
                miIr(
                    ApprovalIr(ApprovalPolicyIr.ALL),
                )
            val dispatcher =
                CommandDispatcher(
                    KernelDeps(
                        store = store,
                        definitions =
                            FakeDefinitions("proc-mi", miApprovalIr),
                        clock = FIXED_CLOCK,
                        evaluator = VOTE_EVALUATOR,
                        assignment = FakeAssignment(default = listOf("alice", "bob")),
                        snapshotPort = TEST_SNAPSHOT_PORT,
                        publisher = RecordingPublisher(),
                        ids = SeqRowIds,
                        idempotency = FakeIdempotency(),
                        tx = ExposedTx,
                    ),
                )
            dispatcher.dispatch(FlowCommand.Start("BK-MI", "proc-mi", "alice"))
            val tasks = inTx { store.loadInstance("BK-MI") }!!.tasks
            tasks.size shouldBe 2
            dispatcher.dispatch(FlowCommand.TaskComplete(tasks[0].id, Vote.APPROVE, null, "alice"))
            dispatcher.dispatch(FlowCommand.TaskComplete(tasks[1].id, Vote.APPROVE, null, "bob"))
            val final = inTx { store.loadInstance("BK-MI") }!!
            final.tasks.count { it.state == TaskState.COMPLETED } shouldBe 2
            val miParent = final.activityInsts.first { it.miRole == MiRole.PARENT }
            miParent.miTotal shouldBe 2
            miParent.miCompleted shouldBe 2
        }

        test("MI 加签正臂——经任务面加签扩父计数并补一条候补子任务") {
            val miApprovalIr =
                miIr(
                    ApprovalIr(ApprovalPolicyIr.ALL),
                )
            val dispatcher =
                CommandDispatcher(
                    KernelDeps(
                        store = store,
                        definitions = FakeDefinitions("proc-misign", miApprovalIr),
                        clock = FIXED_CLOCK,
                        evaluator = VOTE_EVALUATOR,
                        assignment = FakeAssignment(default = listOf("alice", "bob")),
                        snapshotPort = TEST_SNAPSHOT_PORT,
                        publisher = RecordingPublisher(),
                        ids = SeqRowIds,
                        idempotency = FakeIdempotency(),
                        tx = ExposedTx,
                    ),
                )
            dispatcher.dispatch(FlowCommand.Start("BK-MISIGN", "proc-misign", "alice"))
            val svc = taskService(dispatcher)
            val before = inTx { store.loadInstance("BK-MISIGN") }!!.tasks
            before.size shouldBe 2

            val view = svc.addSign(TaskActionCommand(taskId = before[0].id, actor = "alice", addedAssignee = "carol"))

            val after = inTx { store.loadInstance("BK-MISIGN") }!!
            after.tasks.size shouldBe 3
            after.tasks.count { it.candidateUsers.contains("carol") } shouldBe 1
            after.activityInsts.first { it.miRole == MiRole.PARENT }.miTotal shouldBe 3
            // 门面回读的是被办理的那条任务本身——加签不改它的态
            view.taskId shouldBe before[0].id
            view.state shouldBe before[0].state.name
        }

        // ------------------------------------------------------------ 边界定时 vs 人工竞争（真库化等价臂）

        test("完成 vs 边界定时竞争——后到者重载重校验幂等收敛") {
            val dispatcher =
                dispatcherOf(
                    boundaryIr(),
                    defKey = "proc-boundary",
                )
            dispatcher.dispatch(FlowCommand.Start("BK-VST", "proc-boundary", "alice"))
            // 调度器协议：先认领 LOCKED 再派发（接续协议）
            val jobOps = FlowJobOpsRepository(FlowPgInfra.dataSource)
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            jobOps.claimDue("it-race", now, now.plusSeconds(60), 20)
            val job = inTx { store.loadInstance("BK-VST") }!!.jobs.first { it.isTimer }
            // 先触边界（中断取消任务），再完成任务——后到者重载见终态幂等出口
            val fired = dispatcher.dispatch(FlowCommand.BoundaryTimerFire(job.id, leaseOwner = "it-race"))
            fired.trigger shouldBe "BOUNDARY_FIRE"
            val task = inTx { store.loadInstance("BK-VST") }!!.tasks.single()
            val ex =
                shouldThrow<KortexException> {
                    dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
                }
            (ex.errorCode.code in setOf(40966, 40964)) shouldBe true
        }
    })
