package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.OperationsIr
import dev.yidafu.kortex.flow.core.definition.ir.TimeoutActionIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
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
import dev.yidafu.kortex.flow.core.kernel.engine.DockOrPass
import dev.yidafu.kortex.flow.core.kernel.engine.DockResult
import dev.yidafu.kortex.flow.core.kernel.engine.EngineOps
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceBinding
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe

/** 行为域：调度/边界 handler 直连族与历史表落库。原文件名按「覆盖率补测第 N 轮」编号，无业务语义，已按被测面重命名。 */
class KernelSchedulerHandlersTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // ---- BoundaryTimerFire：handler 直连（gone / DONE / 未认领均可达）----

        test("边界作业 handler 直连三臂") {
            val h = Harness(boundaryIr())
            h.start()
            // gone：聚合中无此作业（handler 级回执——dispatcher 装载层之外的直连面）
            val gone = BoundaryTimerFireHandler.apply(ctxOf(h, FlowCommand.BoundaryTimerFire(999)))
            gone.summary["outcome"] shouldBe "JOB_GONE"
            // 未认领（READY ≠ LOCKED）→ 40950
            val readyJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMER }
            assertCode(40950) { BoundaryTimerFireHandler.apply(ctxOf(h, FlowCommand.BoundaryTimerFire(readyJob.id))) }
            // 宿主实例全 COMPLETED → hostInsts 空集 → SKIPPED 臂
            val inst = h.store.instsOf("BK-1").single()
            inst.state = ActivityInstState.COMPLETED
            val timerJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMER }
            timerJob.state = JobState.LOCKED
            val skipped = BoundaryTimerFireHandler.apply(ctxOf(h, FlowCommand.BoundaryTimerFire(timerJob.id)))
            skipped.summary["outcome"] shouldBe "SKIPPED"
            // DONE：已完结作业幂等回执
            timerJob.state = JobState.DONE
            val receipt = BoundaryTimerFireHandler.apply(ctxOf(h, FlowCommand.BoundaryTimerFire(timerJob.id)))
            receipt.summary["outcome"] shouldBe "ALREADY_DONE"
        }

        // ---- TimeoutAction：handler 直连（gone / DONE / 未认领 / REMIND 空 task）----

        test("超时动作 handler 直连臂") {
            val h = Harness(boundaryIr())
            h.start()
            val actionJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
            assertCode(40950) { TimeoutActionHandler.apply(ctxOf(h, FlowCommand.TimeoutAction(actionJob.id))) }
            actionJob.state = JobState.LOCKED
            // taskId 缺失 → TASK_GONE 臂
            actionJob.payload = actionJob.payload!!.copy(action = "AUTO_APPROVE", taskId = null)
            val receipt = TimeoutActionHandler.apply(ctxOf(h, FlowCommand.TimeoutAction(actionJob.id)))
            receipt.summary["outcome"] shouldBe "TASK_GONE"
        }

        // ---- TimeoutAction：分派按 TimeoutActionIr 穷尽，词表外动作无出口 ----

        test("超时动作租约失配走 STALE_LEASE 幂等出口（不动作业、不写留痕、不发事件）") {
            val h = Harness(boundaryIr())
            h.start()
            val seed = h.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
            seed.state = JobState.LOCKED
            seed.lockOwner = "worker-a"
            // 持锁人被回收后重派给 worker-b，而 worker-a 的命令才到——它不能再碰这个作业
            val ctx = ctxOf(h, FlowCommand.TimeoutAction(seed.id, leaseOwner = "worker-b"))
            val job = ctx.aggregate.job(seed.id)!!
            val receipt = TimeoutActionHandler.apply(ctx)
            receipt.summary["outcome"] shouldBe "STALE_LEASE"
            job.state shouldBe JobState.LOCKED
            val traced = ctx.aggregate.hiJobs.any { it.jobId == job.id }
            traced.shouldBeFalse()
            ctx.events.flush()
            h.publisher.types().shouldNotContain(FlowEventTypes.TIMEOUT_ACTION)
        }

        test("超时动作四个非引擎动作逐值成臂（回执 / 作业 / 留痕 / 事件四面同锚）") {
            val eventArms = listOf(TimeoutActionIr.REMIND, TimeoutActionIr.URGE, TimeoutActionIr.ESCALATE, TimeoutActionIr.TRANSFER)
            for (action in eventArms) {
                val h = Harness(boundaryIr())
                h.start()
                val seed = h.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
                seed.state = JobState.LOCKED
                seed.payload = seed.payload!!.copy(action = action.name, taskId = null)
                val ctx = ctxOf(h, FlowCommand.TimeoutAction(seed.id))
                // 装载面发副本 ⇒ 终态断言钉聚合里那行（handler 写的就是它），不钉夹具引用
                val job = ctx.aggregate.job(seed.id)!!
                val receipt = TimeoutActionHandler.apply(ctx)
                // 回执、作业终态、历史留痕三处都写这一个动作名——兜底位时代三处写的是同一条通配文本，
                // 词表外动作混进来也看不出发生过什么
                receipt.summary["action"] shouldBe action.name
                job.state shouldBe JobState.DONE
                val trace = ctx.aggregate.hiJobs.single { it.jobId == job.id }
                trace.outcome shouldBe action.name
                // 事件臂真发了 outbox 事件（把作业置 DONE 不等于宿主侧被通知过）
                ctx.events.flush()
                h.publisher.types() shouldContain FlowEventTypes.TIMEOUT_ACTION
            }
        }

        test("超时动作词表外动作显式失败——不记已处理、不发事件") {
            // 三种漂移形态：词表外新词（枚举新增值的镜像面）/ 大小写漂移 / 尾部空白。
            // 写方恒 TimeoutActionIr.name ⇒ 三者都是缺陷输入，旧 else 臂会把它们一律记成「已处理」。
            for (raw in listOf("ARCHIVE", "auto_approve", "AUTO_APPROVE ")) {
                val h = Harness(boundaryIr())
                h.start()
                val seed = h.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
                seed.state = JobState.LOCKED
                seed.payload = seed.payload!!.copy(action = raw, taskId = null)
                val ctx = ctxOf(h, FlowCommand.TimeoutAction(seed.id))
                val job = ctx.aggregate.job(seed.id)!!
                assertDefensive { TimeoutActionHandler.apply(ctx) }
                // 留痕不说谎：作业停在 LOCKED（随调度重试到死信），历史表零行，事件零发
                job.state shouldBe JobState.LOCKED
                ctx.aggregate.hiJobs
                    .any { it.jobId == job.id }
                    .shouldBeFalse()
                ctx.events.flush()
                h.publisher.types().shouldNotContain(FlowEventTypes.TIMEOUT_ACTION)
            }
        }

        // ---- Skip：handler 直连（活动实例缺失 / 终态 / 目标缺失 / 执行缺失）----

        test("skip handler 直连防御臂") {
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

        test("挂起恢复终态直连臂") {
            val h = Harness(linearIr())
            h.start()
            h.dispatcher.dispatch(FlowCommand.ForceTerminate("BK-1", "x", "admin"))
            val root = h.store.root("BK-1")
            assertCode(40950) { SuspendHandler.apply(ctxOf(h, command = FlowCommand.Suspend("BK-1", "alice"))) }
            assertCode(40950) { ResumeHandler.apply(ctxOf(h, FlowCommand.Resume("BK-1", "alice"))) }
            root.state shouldBe ExecutionState.TERMINATED
        }

        // ---- reject / transfer 组合臂 ----

        test("reject 终态任务幂等键不匹配走终态拒绝出口") {
            val h = Harness(linearIr())
            seedInstance(
                h.store,
                linearIr(),
                "BK-1",
                executions = listOf(seedExecution(1001, "BK-1", "end", state = ExecutionState.COMPLETED, isActive = false)),
                insts = listOf(seedInst(2001, "BK-1", 1001, "t1", state = ActivityInstState.COMPLETED)),
                tasks = listOf(seedTask(3001, "BK-1", 2001, "t1", assignee = "alice", state = TaskState.COMPLETED, idempotencyKey = "rk")),
            )
            // 核实：唯一断言的 40966 出自 RejectHandler 的终态出口（TaskLifecycleHandlers.kt:91-95）——
            // 终态 ∧ idemKey ≠ task.idempotencyKey → 不走回放（匹配臂 :92-94 由 KernelStateAndDefensiveTest
            // `reject 幂等回放臂` 观察）。原用例名声称的「白名单外目标」臂从未行使：命令在 :91 即返回，
            // 白名单合法性判定（:106-110）不可达 → 该声称从用例名移除；白名单臂的真实观察面见同文件
            // `reject 白名单含目标但目标未经过`（40967）。
            assertCode(40966) { h.dispatcher.dispatch(FlowCommand.Reject(3001, "t1", "意见", "alice", idemKey = "other")) }
            // 不落回放臂即不改写任务：seed 的幂等键原样保留
            val rejectedTask = h.store.tasksOf("BK-1").single { it.id == 3001L }
            rejectedTask.idempotencyKey shouldBe "rk"
        }

        test("reject 白名单含目标但目标未经过") {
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

        test("transfer 显式开启开关臂") {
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
            h.store.singleTask("BK-1").assignee shouldBe "bob"
        }

        // ---- 加签 childIndex 递增臂（零臂见 KernelMultiInstanceConvergenceTest）----

        test("加签在既有子行之上递增索引") {
            val h = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2")))
            h.start()
            val first = h.store.tasksOf("BK-1")[0]
            // 既有子行 = 2；再加签 → childIndex = 2
            val added = h.dispatcher.dispatch(FlowCommand.AddSign(first.id, "u9", "u1"))
            added.summary["miTotal"] shouldBe "3"
        }

        // ---- registerHostJobs 直连臂（边界缺 timer / MI 宿主）----

        test("宿主随行作业登记防御臂") {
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

        test("挂起恢复时已终结执行不入集") {
            val h = Harness(twoTaskIr())
            h.start()
            h.store.instance("BK-1").executions[1002] =
                seedExecution(1002, "BK-1", "t1", state = ExecutionState.TERMINATED, parentExecutionId = h.store.root("BK-1").id)
            h.dispatcher.dispatch(FlowCommand.Suspend("BK-1", "alice"))
            h.dispatcher.dispatch(FlowCommand.Resume("BK-1", "alice"))
            (
                h.store
                    .instance("BK-1")
                    .executions
                    .getValue(1002L)
                    .state
            ) shouldBe ExecutionState.TERMINATED
        }

        // ---- 迁移组合臂 ----

        test("迁移作业挂接键映射臂与终态作业过滤") {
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
                        // DEAD 作业同键挂 t1：过滤臂若失效会被一并重挂到 t1b
                        seedTimerJob(4002, "BK-1", "t1", "t1", state = JobState.DEAD),
                    ),
            )
            // 原写法目标版 = 源 IR、映射 = t1→t1 恒等：重映射臂「写入即读回同值」不可观察；
            // 现目标版把 t1 改名 t1b（同型 USER_TASK——预检停靠同型臂过，MigrateHandler.kt:98-103），
            // 映射 t1→t1b 才让 MigrateHandler.kt:44-45 的重挂与 :42 的终态过滤各有可失败断言。
            val renamedTarget = twoTaskIr().let { d -> d.copy(nodes = d.nodes.map { if (it.key == "t1") it.copy(key = "t1b") else it }) }
            h.dispatcher.dispatch(
                FlowCommand.Migrate(
                    "BK-1",
                    "proc",
                    2,
                    renamedTarget,
                    mapOf("start" to "start", "t1" to "t1b", "t2" to "t2", "end" to "end"),
                    Harness.ACTOR,
                ),
            )
            // 非终态作业随映射重挂双键（MigrateHandler.kt:44-45）
            val mapped = h.store.jobsOf("BK-1").single { it.id == 4001L }
            mapped.nodeKey shouldBe "t1b"
            mapped.attachedToKey shouldBe "t1b"
            // 终态（DEAD）作业不入重映射臂（MigrateHandler.kt:42 filter）：同键也保持原挂接键与状态
            val dead = h.store.jobsOf("BK-1").single { it.id == 4002L }
            dead.state shouldBe JobState.DEAD
            dead.nodeKey shouldBe "t1"
            dead.attachedToKey shouldBe "t1"
        }

        // ---- DockResult / waitOf 直连 ----

        test("DockResult 终结传播臂直连") {
            (
                DockResult.InstanceTerminated
                    .toDockOrPass()
            ) shouldBe (
                DockOrPass
                    .Complete(true)
            )
            EngineOps.waitOf(
                DockResult.InstanceTerminated,
            ) shouldBe "USER_TASK"
        }

        // ---- FakeStore 历史落库消费 ----

        test("历史活动与任务两表随变更集落库") {
            val h = Harness(linearIr())
            h.start()
            val task = h.store.singleTask("BK-1")
            h.dispatcher.dispatch(FlowCommand.Claim(task.id, "alice"))
            h.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, "done", "alice"))
            (
                h.store
                    .instance("BK-1")
                    .hiActivities
                    .isNotEmpty()
            ).shouldBeTrue()
            (
                h.store
                    .instance("BK-1")
                    .hiTasks
                    .isNotEmpty()
            ).shouldBeTrue()
            // 线性流程不含定时/边界节点，不产生作业——历史作业表不在此断言。
            // 旧第三断言 `hiJobs.isNotEmpty() || true` 恒真（且与线性流程事实相反），已删除。
        }

        // ---- 非新实例绑定强空（flush 组合）----

        test("非新实例 flush 绑定强空与历史追加") {
            val h = Harness(linearIr())
            h.start()
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
            aggregate.instanceBinding = InstanceBinding(h.ir, "proc", 9)
            val root = aggregate.root()
            root.startedBy = "x"
            aggregate.markDirty(root)
            aggregate.flush(h.deps.store)
            (
                h.store.appliedChanges
                    .last()
                    .newInstanceBinding == null
            ).shouldBeTrue()
        }

        test("新建行同命令脏登记互斥（flush 排除臂）") {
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
            // 新建行只进 insert 侧，不重复进 update 侧（写序去重臂）
            (change.insertTasks.map { it.id }) shouldBe listOf(task.id)
            (change.updateTasks.none { it.id == task.id }).shouldBeTrue()
            (change.insertJobs.map { it.id }) shouldBe listOf(job.id)
            (change.updateJobs.none { it.id == job.id }).shouldBeTrue()
        }
    })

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
    val e = shouldThrow<KortexException> { block() }
    e.errorCode.code shouldBe code
}

private fun assertDefensive(block: () -> Unit) {
    assertCode(FlowErrorCodes.KERNEL_DEFENSIVE.code, block)
}
