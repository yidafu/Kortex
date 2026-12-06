package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.OperationsIr
import dev.yidafu.kortex.flow.core.definition.ir.RejectModeIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.CommandGuard
import dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.intake.api.IdempotencyBegin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.encodeToJsonElement

/** 命令面全量 e2e（§2.5.1 命令目录逐一：happy + 异常分支 + 幂等 + 重试） */
class KernelCommandsTest {
    // ---- START ----

    @Test
    fun `start 线性停靠并留痕`() {
        val h = Harness(linearIr())
        val receipt = h.start()
        assertEquals(Trigger.START.name, receipt.trigger)
        assertEquals("DOCKED", receipt.summary["outcome"])
        assertEquals("USER_TASK", receipt.summary["wait"])
        assertEquals("t1", h.store.root("BK-1").activityId)
        assertEquals(1, h.store.tasksOf("BK-1").size)
        assertTrue(h.publisher.types().contains(FlowEventTypes.INSTANCE_STARTED))
    }

    @Test
    fun `start 直抵 end 即实例完成`() {
        val ir =
            irOf(
                nodes = listOf(nodeOf("start", NodeType.START), nodeOf("end", NodeType.END)),
                edges = listOf(edgeOf("e1", "start", "end")),
            )
        assertEquals("INSTANCE_COMPLETED", Harness(ir).start().summary["outcome"])
    }

    @Test
    fun `start 定义缺失与挂起与重复发起`() {
        val h = Harness(linearIr())
        assertCode(40412) { h.dispatcher.dispatch(FlowCommand.Start("BK-9", "nope", Harness.ACTOR, null)) }
        h.definitions.suspended = true
        assertCode(40951) { h.start("BK-9") }
        h.definitions.suspended = false
        h.start("BK-9")
        assertCode(40961) { h.start("BK-9") }
    }

    @Test
    fun `start 经排他网关走真臂与缺省臂`() {
        val hA = Harness(gatewayIr("\${fieldA == true}"))
        hA.start()
        assertEquals("tA", hA.store.root("BK-1").activityId)
        val hB = Harness(gatewayIr("\${fieldA == false}"))
        hB.start()
        assertEquals("tB", hB.store.root("BK-1").activityId)
    }

    // ---- CLAIM ----

    @Test
    fun `claim 签收清候选与重复签收`() {
        val h = Harness(linearIr())
        h.start()
        val task = h.store.singleTask("BK-1")
        val receipt = h.dispatcher.dispatch(FlowCommand.Claim(task.id, "alice"))
        assertEquals(Trigger.CLAIM.name, receipt.trigger)
        val claimed = h.store.singleTask("BK-1")
        assertEquals("alice", claimed.assignee)
        assertEquals(TaskState.CLAIMED, claimed.state)
        assertTrue(claimed.candidateUsers.isEmpty())
        assertTrue(h.publisher.types().contains(FlowEventTypes.TASK_CLAIMED))
        assertCode(40965) { h.dispatcher.dispatch(FlowCommand.Claim(task.id, "alice")) }
    }

    @Test
    fun `claim 非候选拒绝与任务不存在`() {
        val h = Harness(linearIr())
        h.start()
        assertCode(40950) { h.dispatcher.dispatch(FlowCommand.Claim(h.store.singleTask("BK-1").id, "bob")) }
        assertCode(40414) { h.dispatcher.dispatch(FlowCommand.Claim(999, "alice")) }
    }

    // ---- TASK_COMPLETE ----

    @Test
    fun `complete 推进至实例完成并落幂等`() {
        val h = Harness(linearIr())
        h.start()
        val task = h.store.singleTask("BK-1")
        h.dispatcher.dispatch(FlowCommand.Claim(task.id, "alice"))
        val receipt = h.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, "ok", "alice", idemKey = "k1"))
        assertEquals("INSTANCE_COMPLETED", receipt.summary["outcome"])
        assertEquals("k1", h.store.singleTask("BK-1").idempotencyKey)
        assertEquals(1, h.idempotency.completed.size)
        // 摘要形态不变量：sha256 hex 恰 64（request_hash VARCHAR(64) 列宽——toString 形态漂移即此处红）
        val requestHash = h.idempotency.receivedRequestHashes.single()
        assertEquals(64, requestHash.length)
        assertTrue(requestHash.all { it.isDigit() || it in 'a'..'f' })
        assertTrue(h.publisher.types().contains(FlowEventTypes.INSTANCE_COMPLETED))
    }

    @Test
    fun `complete 幂等回放与终态拒绝`() {
        val h = Harness(linearIr())
        seedInstance(
            h.store,
            linearIr(),
            "BK-1",
            executions = listOf(seedExecution(1001, "BK-1", "end", state = ExecutionState.COMPLETED, isActive = false)),
            insts = listOf(seedInst(2001, "BK-1", 1001, "t1", state = ActivityInstState.COMPLETED)),
            tasks = listOf(seedTask(3001, "BK-1", 2001, "t1", assignee = "alice", state = TaskState.COMPLETED, idempotencyKey = "k9")),
        )
        val replay = h.dispatcher.dispatch(FlowCommand.TaskComplete(3001, Vote.APPROVE, null, "alice", idemKey = "k9"))
        assertEquals("true", replay.summary["replay"])
        assertCode(40966) { h.dispatcher.dispatch(FlowCommand.TaskComplete(3001, Vote.APPROVE, null, "alice", idemKey = "k8")) }
    }

    @Test
    fun `complete MI-ALL 任一拒短路`() {
        val h = Harness(miIr(approvalAll()), assignment = FakeAssignment(default = listOf("u1", "u2", "u3")))
        h.start()
        h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.tasksOf("BK-1")[0].id, Vote.REJECT, null, "u1"))
        val parent = h.store.instsOf("BK-1").single { it.miRole == MiRole.PARENT }
        assertEquals(ActivityInstState.COMPLETED, parent.state)
        assertEquals(
            2,
            h.store.instsOf("BK-1").count {
                it.parentInstId == parent.id &&
                    it.state == ActivityInstState.CANCELLED_BY_SHORT_CIRCUIT
            },
        )
        assertEquals(ExecutionState.COMPLETED, h.store.root("BK-1").state)
    }

    @Test
    fun `complete MI-ANY 首过即成`() {
        val h = Harness(miIr(approvalAny()), assignment = FakeAssignment(default = listOf("u1", "u2")))
        h.start()
        val receipt = h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.tasksOf("BK-1")[0].id, Vote.APPROVE, null, "u1"))
        assertEquals("INSTANCE_COMPLETED", receipt.summary["outcome"])
    }

    @Test
    fun `complete MI-M-OF-N 双收敛`() {
        val h = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2", "u3")))
        h.start()
        val tasks = h.store.tasksOf("BK-1").sortedBy { it.id }
        assertEquals("DOCKED", h.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[0].id, Vote.APPROVE, null, "u1")).summary["outcome"])
        assertEquals(
            "INSTANCE_COMPLETED",
            h.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[1].id, Vote.APPROVE, null, "u2")).summary["outcome"],
        )
    }

    @Test
    fun `complete MI 顺序递产`() {
        val h =
            Harness(
                miIr(ApprovalIr(ApprovalPolicyIr.ALL, sequential = true)),
                assignment = FakeAssignment(default = listOf("u1", "u2", "u3")),
            )
        h.start()
        assertEquals(1, h.store.tasksOf("BK-1").size)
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
        assertEquals(2, h.store.tasksOf("BK-1").size)
    }

    @Test
    fun `complete MI 缺 m 防御出口`() {
        val h =
            Harness(
                miIr(ApprovalIr(ApprovalPolicyIr.M_OF_N, m = null)),
                assignment = FakeAssignment(default = listOf("u1", "u2")),
            )
        h.start()
        assertCode(50001) { h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.tasksOf("BK-1")[0].id, Vote.APPROVE, null, "u1")) }
    }

    // ---- REJECT ----

    @Test
    fun `reject 意见必填与开关关闭`() {
        val h = Harness(linearIr())
        h.start()
        assertCode(40001) { h.dispatcher.dispatch(FlowCommand.Reject(h.store.singleTask("BK-1").id, "t1", "  ", Harness.ACTOR)) }

        val disabledIr =
            linearIr().let { d ->
                d.copy(
                    nodes =
                        d.nodes.map {
                            if (it.key ==
                                "t1"
                            ) {
                                it.copy(operations = OperationsIr(rejectEnabled = false))
                            } else {
                                it
                            }
                        },
                )
            }
        val h2 = Harness(disabledIr)
        h2.start()
        assertCode(40950) { h2.dispatcher.dispatch(FlowCommand.Reject(h2.store.singleTask("BK-1").id, "start", "意见", Harness.ACTOR)) }
    }

    @Test
    fun `reject 目标非法拒绝`() {
        val h = Harness(twoTaskIr())
        h.start()
        h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
        val t2 = h.store.tasksOf("BK-1").first { it.nodeKey == "t2" && !it.state.isFinal }
        assertCode(40967) { h.dispatcher.dispatch(FlowCommand.Reject(t2.id, "ghost", "意见", Harness.ACTOR)) }
    }

    @Test
    fun `reject JUMP 回退重建`() {
        val h = Harness(twoTaskIr())
        h.start()
        h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
        val t2 = h.store.tasksOf("BK-1").first { it.nodeKey == "t2" && !it.state.isFinal }
        val receipt = h.dispatcher.dispatch(FlowCommand.Reject(t2.id, "t1", "打回重做", Harness.ACTOR))
        assertEquals(Trigger.REJECT_SCOPE.name, receipt.trigger)
        // 打回任务先以 REJECT 票完成（§2.5.1 REJECT 触发源），其活动实例随作用域取消
        assertEquals(
            TaskState.COMPLETED,
            h.store
                .tasksOf("BK-1")
                .single { it.id == t2.id }
                .state,
        )
        assertEquals(
            Vote.REJECT,
            h.store
                .tasksOf("BK-1")
                .single { it.id == t2.id }
                .vote,
        )
        assertEquals(
            ActivityInstState.CANCELLED_BY_REJECT_SCOPE,
            h.store
                .instsOf("BK-1")
                .single { it.id == t2.activityInstId }
                .state,
        )
        assertEquals(1, h.store.tasksOf("BK-1").count { it.nodeKey == "t1" && !it.state.isFinal })
        assertEquals("t1", h.store.root("BK-1").activityId)
        assertTrue(h.publisher.types().contains(FlowEventTypes.ACTIVITY_CANCELLED))
    }

    @Test
    fun `reject 白名单限界与 TERMINATE 模式`() {
        val whitelistIr =
            twoTaskIr().let { d ->
                d.copy(nodes = d.nodes.map { if (it.key == "t2") it.copy(operations = OperationsIr(rejectToNodes = listOf("t1"))) else it })
            }
        val h = Harness(whitelistIr)
        h.start()
        h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
        val t2 = h.store.tasksOf("BK-1").first { it.nodeKey == "t2" && !it.state.isFinal }
        assertCode(40967) { h.dispatcher.dispatch(FlowCommand.Reject(t2.id, "start", "意见", Harness.ACTOR)) }
        assertEquals("t1", h.dispatcher.dispatch(FlowCommand.Reject(t2.id, "t1", "意见", Harness.ACTOR)).summary["target"])

        val terminateIr =
            twoTaskIr().let { d ->
                d.copy(
                    nodes =
                        d.nodes.map {
                            if (it.key ==
                                "t2"
                            ) {
                                it.copy(operations = OperationsIr(rejectMode = RejectModeIr.TERMINATE))
                            } else {
                                it
                            }
                        },
                )
            }
        val h2 = Harness(terminateIr)
        h2.start()
        h2.dispatcher.dispatch(FlowCommand.TaskComplete(h2.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
        val t2b = h2.store.tasksOf("BK-1").first { it.nodeKey == "t2" && !it.state.isFinal }
        assertEquals(Trigger.REJECT_TERMINATE.name, h2.dispatcher.dispatch(FlowCommand.Reject(t2b.id, "t1", "意见", Harness.ACTOR)).trigger)
        assertEquals(ExecutionState.TERMINATED, h2.store.root("BK-1").state)
    }

    // ---- TRANSFER ----

    @Test
    fun `transfer 转派与守卫`() {
        val h = Harness(linearIr())
        h.start()
        val task = h.store.singleTask("BK-1")
        h.dispatcher.dispatch(FlowCommand.Transfer(task.id, "bob", "alice"))
        assertEquals("bob", h.store.singleTask("BK-1").assignee)
        assertTrue(h.publisher.types().contains(FlowEventTypes.TASK_TRANSFERRED))
        assertCode(40001) { h.dispatcher.dispatch(FlowCommand.Transfer(task.id, "  ", "bob")) }
        assertCode(40950) { h.dispatcher.dispatch(FlowCommand.Transfer(task.id, "bob", "carol")) }

        val disabledIr =
            linearIr().let { d ->
                d.copy(
                    nodes =
                        d.nodes.map {
                            if (it.key ==
                                "t1"
                            ) {
                                it.copy(operations = OperationsIr(transferEnabled = false))
                            } else {
                                it
                            }
                        },
                )
            }
        val h2 = Harness(disabledIr)
        h2.start()
        assertCode(40950) { h2.dispatcher.dispatch(FlowCommand.Transfer(h2.store.singleTask("BK-1").id, "bob", "alice")) }
    }

    // ---- ADD_SIGN / REMOVE_SIGN ----

    @Test
    fun `加签扩张计数与减签收缩`() {
        val h = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2")))
        h.start()
        val first = h.store.tasksOf("BK-1")[0]
        val added = h.dispatcher.dispatch(FlowCommand.AddSign(first.id, "u9", "u1"))
        assertEquals(3, requireNotNull(added.summary["miTotal"]).toInt())
        assertEquals(3, h.store.instsOf("BK-1").count { it.parentInstId != null })
        assertCode(40414) { h.dispatcher.dispatch(FlowCommand.AddSign(9999, "u9", "u1")) }
        val another = h.store.tasksOf("BK-1").first { it.id != first.id && !it.state.isFinal }
        val removed = h.dispatcher.dispatch(FlowCommand.RemoveSign(another.id, "u1"))
        assertTrue(removed.summary.containsKey("miTotal"))
    }

    @Test
    fun `加减签仅限会签任务`() {
        val h = Harness(linearIr())
        h.start()
        assertCode(40950) { h.dispatcher.dispatch(FlowCommand.AddSign(h.store.singleTask("BK-1").id, "u9", "alice")) }
        assertCode(40950) { h.dispatcher.dispatch(FlowCommand.RemoveSign(h.store.singleTask("BK-1").id, "alice")) }
    }

    // ---- 边界定时 ----

    @Test
    fun `边界定时中断与非中断`() {
        val h = Harness(boundaryIr(cancelActivity = true))
        h.start()
        val job = h.store.lockJob("BK-1")
        assertEquals(Trigger.BOUNDARY_FIRE.name, h.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(job.id)).trigger)
        assertEquals(ExecutionState.COMPLETED, h.store.root("BK-1").state)
        assertTrue(h.store.instsOf("BK-1").any { it.state == ActivityInstState.CANCELLED_BY_TIMEOUT })
        assertTrue(h.store.jobsOf("BK-1").all { it.state == JobState.DONE })
        assertEquals("ALREADY_DONE", h.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(job.id)).summary["outcome"])

        // 非中断支直抵根 end 而宿主仍在途 = §2.5.8⑤ 严格收尾规则的运行期残余（V1 拦截面外，50001 防御）
        val h2 = Harness(boundaryIr(cancelActivity = false))
        h2.start()
        assertCode(50001) { h2.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(h2.store.lockJob("BK-1").id)) }
        assertEquals("t1", h2.store.root("BK-1").activityId)
    }

    @Test
    fun `边界定时宿主已完跳过与未认领拒绝`() {
        val h = Harness(boundaryIr())
        h.start()
        h.store
            .instance("BK-1")
            .activityInsts
            .clear()
        val job = h.store.jobsOf("BK-1").single { it.type == JobType.TIMER }
        job.state = JobState.LOCKED
        assertEquals("SKIPPED", h.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(job.id)).summary["outcome"])

        val h3 = Harness(boundaryIr())
        h3.start()
        assertCode(
            40950,
        ) {
            h3.dispatcher.dispatch(
                FlowCommand.BoundaryTimerFire(
                    h3.store
                        .jobsOf("BK-1")
                        .single { it.type == JobType.TIMER }
                        .id,
                ),
            )
        }
    }

    @Test
    fun `中间定时捕获到点放行`() {
        val h = Harness(timerIr())
        h.start()
        val job = h.store.lockJob("BK-1")
        val receipt = h.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(job.id))
        assertEquals("INTERMEDIATE", receipt.summary["kind"])
        assertEquals(ExecutionState.COMPLETED, h.store.root("BK-1").state)
    }

    @Test
    fun `作业消亡幂等出口`() {
        assertEquals("JOB_GONE", Harness(linearIr()).dispatcher.dispatch(FlowCommand.BoundaryTimerFire(77)).summary["outcome"])
    }

    // ---- TIMEOUT_ACTION ----

    @Test
    fun `超时动作四型`() {
        val h = Harness(boundaryIr())
        h.start()
        val actionJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
        actionJob.state = JobState.LOCKED
        h.dispatcher.dispatch(FlowCommand.TimeoutAction(actionJob.id))
        assertTrue(h.publisher.types().contains(FlowEventTypes.TIMEOUT_ACTION))

        val approve = Harness(boundaryIr())
        approve.start()
        val approveJob = approve.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
        approveJob.payload = approveJob.payload!!.copy(action = "AUTO_APPROVE")
        approveJob.state = JobState.LOCKED
        approve.dispatcher.dispatch(FlowCommand.TimeoutAction(approveJob.id))
        assertEquals(TaskState.COMPLETED, approve.store.singleTask("BK-1").state)
        assertEquals(ExecutionState.COMPLETED, approve.store.root("BK-1").state)

        val reject = Harness(boundaryIr())
        reject.start()
        val rejectJob = reject.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
        rejectJob.payload = rejectJob.payload!!.copy(action = "AUTO_REJECT")
        rejectJob.state = JobState.LOCKED
        reject.dispatcher.dispatch(FlowCommand.TimeoutAction(rejectJob.id))
        assertEquals(ExecutionState.TERMINATED, reject.store.root("BK-1").state)

        val urge = Harness(boundaryIr())
        urge.start()
        val urgeJob = urge.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
        urgeJob.payload = urgeJob.payload!!.copy(action = "URGE")
        urgeJob.state = JobState.LOCKED
        urge.dispatcher.dispatch(FlowCommand.TimeoutAction(urgeJob.id))
        assertEquals(1, urge.publisher.types().count { it == FlowEventTypes.TIMEOUT_ACTION })
    }

    @Test
    fun `超时动作任务已完跳过与缺 payload 防御与消亡`() {
        val h = Harness(boundaryIr())
        h.start()
        val actionJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
        actionJob.payload = actionJob.payload!!.copy(action = "AUTO_APPROVE")
        actionJob.state = JobState.LOCKED
        h.store.singleTask("BK-1").state = TaskState.COMPLETED
        assertEquals("SKIPPED", h.dispatcher.dispatch(FlowCommand.TimeoutAction(actionJob.id)).summary["outcome"])

        val h2 = Harness(boundaryIr())
        h2.start()
        val actionJob2 = h2.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
        actionJob2.payload = null
        actionJob2.state = JobState.LOCKED
        assertCode(50001) { h2.dispatcher.dispatch(FlowCommand.TimeoutAction(actionJob2.id)) }

        assertEquals("JOB_GONE", Harness(boundaryIr()).dispatcher.dispatch(FlowCommand.TimeoutAction(55)).summary["outcome"])
    }

    // ---- SKIP ----

    @Test
    fun `skip 跳步与守卫`() {
        val h = Harness(twoTaskIr())
        h.start()
        val inst = h.store.instsOf("BK-1").single()
        val receipt = h.dispatcher.dispatch(FlowCommand.Skip(inst.id, "t2", "管理员跳步", "admin"))
        assertEquals("t2", receipt.summary["to"])
        assertEquals("t2", h.store.root("BK-1").activityId)
        assertEquals(
            TaskState.CANCELLED_BY_SKIP,
            h.store
                .tasksOf("BK-1")
                .single { it.nodeKey == "t1" }
                .state,
        )
        assertCode(40001) { h.dispatcher.dispatch(FlowCommand.Skip(inst.id, "t2", " ", "admin")) }
        assertCode(40966) { h.dispatcher.dispatch(FlowCommand.Skip(inst.id, "ghost", "x", "admin")) }

        val h2 = Harness(twoTaskIr())
        h2.start()
        assertCode(50001) {
            h2.dispatcher.dispatch(
                FlowCommand.Skip(
                    h2.store
                        .instsOf("BK-1")
                        .single()
                        .id,
                    "ghost",
                    "x",
                    "admin",
                ),
            )
        }
        assertCode(40950) { h2.dispatcher.dispatch(FlowCommand.Skip(999, "t2", "x", "admin")) }
    }

    // ---- FORCE_TERMINATE / RECALL ----

    @Test
    fun `强终与撤回`() {
        val h = Harness(linearIr())
        h.start()
        h.dispatcher.dispatch(FlowCommand.ForceTerminate("BK-1", "治理强终", "admin"))
        assertEquals(ExecutionState.TERMINATED, h.store.root("BK-1").state)
        assertTrue(h.publisher.types().contains(FlowEventTypes.INSTANCE_TERMINATED))
        assertCode(40950) { h.dispatcher.dispatch(FlowCommand.ForceTerminate("BK-1", "again", "admin")) }
        assertCode(40001) { h.dispatcher.dispatch(FlowCommand.ForceTerminate("BK-1", " ", "admin")) }

        val h2 = Harness(linearIr())
        h2.start()
        assertCode(40950) { h2.dispatcher.dispatch(FlowCommand.Recall("BK-1", "撤回", "bob")) }
        h2.dispatcher.dispatch(FlowCommand.Recall("BK-1", "发起人撤回", "alice"))
        assertEquals(ExecutionState.TERMINATED, h2.store.root("BK-1").state)
        assertTrue(h2.publisher.types().contains(FlowEventTypes.INSTANCE_RECALLED))
        assertCode(40950) { h2.dispatcher.dispatch(FlowCommand.Recall("BK-1", "again", "alice")) }
        assertCode(40001) { h2.dispatcher.dispatch(FlowCommand.Recall("BK-1", " ", "alice")) }

        val h3 = Harness(linearIr().let { d -> d.copy(flowConfig = d.flowConfig.copy(recallEnabled = false)) })
        h3.start()
        assertCode(40950) { h3.dispatcher.dispatch(FlowCommand.Recall("BK-1", "撤回", "alice")) }
    }

    // ---- SUSPEND / RESUME ----

    @Test
    fun `挂起恢复幂等与作业联动`() {
        val h = Harness(boundaryIr())
        h.start()
        h.dispatcher.dispatch(FlowCommand.Suspend("BK-1", "alice"))
        assertEquals(ExecutionState.SUSPENDED, h.store.root("BK-1").state)
        assertTrue(h.store.jobsOf("BK-1").all { it.state == JobState.SUSPENDED })
        assertEquals("true", h.dispatcher.dispatch(FlowCommand.Suspend("BK-1", "alice")).summary["idempotent"])
        assertTrue(h.publisher.types().contains(FlowEventTypes.INSTANCE_SUSPENDED))
        assertCode(40960) { h.dispatcher.dispatch(FlowCommand.Claim(h.store.singleTask("BK-1").id, "alice")) }
        h.dispatcher.dispatch(FlowCommand.Resume("BK-1", "alice"))
        assertEquals(ExecutionState.RUNNING, h.store.root("BK-1").state)
        assertTrue(h.store.jobsOf("BK-1").all { it.state == JobState.READY })
        assertEquals("true", h.dispatcher.dispatch(FlowCommand.Resume("BK-1", "alice")).summary["idempotent"])
        assertTrue(h.publisher.types().contains(FlowEventTypes.INSTANCE_RESUMED))

        val h2 = Harness(linearIr())
        h2.start()
        h2.dispatcher.dispatch(FlowCommand.ForceTerminate("BK-1", "x", "admin"))
        assertCode(40950) { h2.dispatcher.dispatch(FlowCommand.Suspend("BK-1", "alice")) }
        assertCode(40950) { h2.dispatcher.dispatch(FlowCommand.Resume("BK-1", "alice")) }
    }

    // ---- MIGRATE ----

    @Test
    fun `迁移成功换钉`() {
        val h = Harness(twoTaskIr())
        h.start()
        val targetIr = twoTaskIr().let { d -> d.copy(nodes = d.nodes.map { if (it.key == "t2") it.copy(name = "t2b") else it }) }
        val receipt =
            h.dispatcher.dispatch(
                FlowCommand.Migrate(
                    "BK-1",
                    "proc",
                    2,
                    targetIr,
                    mapOf("start" to "start", "t1" to "t1", "t2" to "t2", "end" to "end"),
                    Harness.ACTOR,
                ),
            )
        assertEquals(Trigger.MIGRATE.name, receipt.trigger)
        assertEquals("t1", h.store.root("BK-1").activityId)
        assertTrue(h.store.appliedChanges.any { it.migratedIr != null })
        // 换钉落库：迁移后重载即目标版 IR（真库 ir_json 原位更新同语义——ExposedExecutionStore.updateInstanceIr）
        assertEquals(
            "t2b",
            h.store
                .loadInstance("BK-1")!!
                .ir
                .node("t2")!!
                .name,
        )
        assertTrue(h.publisher.types().contains(FlowEventTypes.INSTANCE_MIGRATED))
    }

    @Test
    fun `迁移预检映射缺失与目标缺失与类型异型`() {
        val h = Harness(twoTaskIr())
        h.start()
        assertCode(
            42260,
        ) { h.dispatcher.dispatch(FlowCommand.Migrate("BK-1", "proc", 2, twoTaskIr(), mapOf("start" to "start"), Harness.ACTOR)) }
        assertCode(42260) {
            h.dispatcher.dispatch(
                FlowCommand.Migrate(
                    "BK-1",
                    "proc",
                    2,
                    twoTaskIr(),
                    mapOf("start" to "start", "t1" to "ghost", "t2" to "t2", "end" to "end"),
                    Harness.ACTOR,
                ),
            )
        }
        assertCode(42260) {
            h.dispatcher.dispatch(
                FlowCommand.Migrate(
                    "BK-1",
                    "proc",
                    2,
                    twoTaskIr(),
                    mapOf("start" to "start", "t1" to "end", "t2" to "t2", "end" to "end"),
                    Harness.ACTOR,
                ),
            )
        }
    }

    @Test
    fun `迁移终态拒与 join 基数不一致`() {
        val h = Harness(twoTaskIr())
        h.start()
        h.dispatcher.dispatch(FlowCommand.ForceTerminate("BK-1", "x", "admin"))
        assertCode(40950) {
            h.dispatcher.dispatch(
                FlowCommand.Migrate(
                    "BK-1",
                    "proc",
                    2,
                    twoTaskIr(),
                    mapOf(
                        "start" to "start",
                        "t1" to "t1",
                        "t2" to "t2",
                        "end" to "end",
                    ),
                    Harness.ACTOR,
                ),
            )
        }

        val h4 = Harness(forkJoinIr())
        seedInstance(
            h4.store,
            forkJoinIr(),
            "BK-1",
            executions = listOf(seedExecution(1001, "BK-1", "join")),
            insts = listOf(seedInst(2001, "BK-1", 1001, "join", forkBase = 2)),
        )
        val joinTarget =
            irOf(
                nodes = forkJoinIr().nodes.map { if (it.key == "join") it.copy(key = "join1") else it },
                edges = forkJoinIr().edges.map { if (it.key == "e6") it.copy(source = "join1") else it },
            )
        assertCode(42260) {
            h4.dispatcher.dispatch(
                FlowCommand.Migrate(
                    "BK-1",
                    "proc",
                    2,
                    joinTarget,
                    mapOf("start" to "start", "fork" to "fork", "a" to "a", "b" to "b", "join" to "join1", "end" to "end"),
                    Harness.ACTOR,
                ),
            )
        }
    }

    // ---- 守卫直测（身份四源） ----

    @Test
    fun `守卫身份四源`() {
        val h = Harness(linearIr())
        h.start()
        val task = h.store.singleTask("BK-1")

        val sysCtx = guardCtx(h, "BK-1")
        CommandGuard.check(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "sys:gate", null), sysCtx)

        assertCode(40950) { CommandGuard.check(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "bob", null), guardCtx(h, "BK-1")) }

        val claimedCtx = guardCtx(h, "BK-1", tasks = listOf(task.copy(assignee = "alice")))
        CommandGuard.check(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice", null), claimedCtx)
        assertCode(40950) { CommandGuard.check(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "bob", null), claimedCtx) }

        val openCtx = guardCtx(h, "BK-1", tasks = listOf(task.copy(candidateUsers = emptyList())))
        CommandGuard.check(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "anyone", null), openCtx)

        assertCode(
            40950,
        ) { CommandGuard.check(FlowCommand.Recall("BK-1", "x", "bob", null), guardCtx(h, "BK-1", startedBy = "someone-else")) }
        CommandGuard.check(FlowCommand.Recall("BK-1", "x", Harness.ACTOR, null), guardCtx(h, "BK-1"))

        assertCode(40960) {
            val hs = Harness(linearIr())
            hs.start()
            hs.dispatcher.dispatch(FlowCommand.Suspend("BK-1", "alice"))
            hs.dispatcher.dispatch(FlowCommand.TaskComplete(hs.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
        }
    }

    // ---- Dispatcher：幂等 / 重试 / 装载 ----

    @Test
    fun `幂等回放四态`() {
        val h = Harness(linearIr())
        val snapshot: JsonElement =
            KJson.default.encodeToJsonElement(
                CommandReceipt.serializer(),
                CommandReceipt(
                    "START",
                    "BK-1",
                    mapOf(
                        "outcome" to "DOCKED",
                    ),
                ),
            )
        h.idempotency.nextOutcome = { IdempotencyBegin.Replay(snapshot.toString(), 200) }
        assertEquals("BK-1", h.start(idemKey = "idem-1").businessKey)
        h.idempotency.nextOutcome = { IdempotencyBegin.Replay("not-json{", 200) }
        assertCode(50001) { h.start(idemKey = "idem-1") }
        h.idempotency.nextOutcome = { IdempotencyBegin.Conflict }
        assertCode(40903) { h.start(idemKey = "idem-1") }
    }

    @Test
    fun `乐观锁有界重试与耗尽显式失败`() {
        val h = Harness(linearIr())
        h.store.failNextApplies = 1
        assertEquals("DOCKED", h.start().summary["outcome"])
        assertEquals(1, h.store.appliedChanges.size)

        val h2 = Harness(linearIr())
        h2.store.failNextApplies = 99
        assertCode(40964) { h2.start() }
    }

    @Test
    fun `装载面 40413`() {
        assertCode(40413) { Harness(linearIr()).dispatcher.dispatch(FlowCommand.ForceTerminate("nope", "x", "admin")) }
    }

    // ---- helpers ----

    private fun guardCtx(
        h: Harness,
        businessKey: String,
        command: FlowCommand = FlowCommand.Claim(1, Harness.ACTOR, null),
        tasks: List<dev.yidafu.kortex.flow.core.kernel.engine.TaskRow>? = null,
        startedBy: String? = Harness.ACTOR,
    ): CommandContext {
        val snapshot = h.store.loadInstance(businessKey)!!
        val aggregate = ExecutionAggregate(snapshot, TestRowIds())
        tasks?.forEach { seed -> aggregate.tasks[seed.id] = seed }
        if (startedBy != Harness.ACTOR) aggregate.root().startedBy = startedBy
        return CommandContext(command, h.ir, 1, aggregate, h.deps)
    }

    private fun assertCode(
        code: Int,
        block: () -> Unit,
    ) {
        val e = assertFailsWith<KortexException> { block() }
        assertEquals(code, e.errorCode.code)
    }
}
