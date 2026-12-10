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
import dev.yidafu.kortex.flow.core.kernel.engine.TaskRow
import dev.yidafu.kortex.intake.api.IdempotencyBegin
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.encodeToJsonElement

/** 命令面全量 e2e（命令目录逐一：happy + 异常分支 + 幂等 + 重试）*/
class KernelCommandsTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // ---- START ----

        test("start 线性停靠并留痕") {
            val h = Harness(linearIr())
            val receipt = h.start()
            receipt.trigger shouldBe Trigger.START.name
            receipt.summary["outcome"] shouldBe "DOCKED"
            receipt.summary["wait"] shouldBe "USER_TASK"
            h.store.root("BK-1").activityId shouldBe "t1"
            h.store.tasksOf("BK-1").size shouldBe 1
            h.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_STARTED)
                .shouldBeTrue()
        }

        test("start 直抵 end 即实例完成") {
            val ir =
                irOf(
                    nodes = listOf(nodeOf("start", NodeType.START), nodeOf("end", NodeType.END)),
                    edges = listOf(edgeOf("e1", "start", "end")),
                )
            Harness(ir).start().summary["outcome"] shouldBe "INSTANCE_COMPLETED"
        }

        test("start 定义缺失与挂起与重复发起") {
            val h = Harness(linearIr())
            assertCode(40412) { h.dispatcher.dispatch(FlowCommand.Start("BK-9", "nope", Harness.ACTOR, null)) }
            h.definitions.suspended = true
            assertCode(40951) { h.start("BK-9") }
            h.definitions.suspended = false
            h.start("BK-9")
            assertCode(40961) { h.start("BK-9") }
        }

        test("start 经排他网关走真臂与缺省臂") {
            val hA = Harness(gatewayIr("\${fieldA == true}"))
            hA.start()
            hA.store.root("BK-1").activityId shouldBe "tA"
            val hB = Harness(gatewayIr("\${fieldA == false}"))
            hB.start()
            hB.store.root("BK-1").activityId shouldBe "tB"
        }

        // ---- CLAIM ----

        test("claim 签收清候选与重复签收") {
            val h = Harness(linearIr())
            h.start()
            val task = h.store.singleTask("BK-1")
            val receipt = h.dispatcher.dispatch(FlowCommand.Claim(task.id, "alice"))
            receipt.trigger shouldBe Trigger.CLAIM.name
            val claimed = h.store.singleTask("BK-1")
            claimed.assignee shouldBe "alice"
            claimed.state shouldBe TaskState.CLAIMED
            claimed.candidateUsers.isEmpty().shouldBeTrue()
            h.publisher
                .types()
                .contains(FlowEventTypes.TASK_CLAIMED)
                .shouldBeTrue()
            assertCode(40965) { h.dispatcher.dispatch(FlowCommand.Claim(task.id, "alice")) }
        }

        test("claim 非候选拒绝与任务不存在") {
            val h = Harness(linearIr())
            h.start()
            assertCode(40950) { h.dispatcher.dispatch(FlowCommand.Claim(h.store.singleTask("BK-1").id, "bob")) }
            assertCode(40414) { h.dispatcher.dispatch(FlowCommand.Claim(999, "alice")) }
        }

        // ---- TASK_COMPLETE ----

        test("complete 推进至实例完成并落幂等") {
            val h = Harness(linearIr())
            h.start()
            val task = h.store.singleTask("BK-1")
            h.dispatcher.dispatch(FlowCommand.Claim(task.id, "alice"))
            val receipt = h.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, "ok", "alice", idemKey = "k1"))
            receipt.summary["outcome"] shouldBe "INSTANCE_COMPLETED"
            h.store.singleTask("BK-1").idempotencyKey shouldBe "k1"
            h.idempotency.completed.size shouldBe 1
            // 摘要形态不变量：sha256 hex 恰 64（request_hash VARCHAR(64) 列宽——toString 形态漂移即此处红）
            val requestHash = h.idempotency.receivedRequestHashes.single()
            requestHash.length shouldBe 64
            (requestHash.all { it.isDigit() || it in 'a'..'f' }).shouldBeTrue()
            h.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_COMPLETED)
                .shouldBeTrue()
        }

        test("complete 幂等回放与终态拒绝") {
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
            replay.summary["replay"] shouldBe "true"
            assertCode(40966) { h.dispatcher.dispatch(FlowCommand.TaskComplete(3001, Vote.APPROVE, null, "alice", idemKey = "k8")) }
        }

        test("complete MI-ALL 任一拒短路") {
            val h = Harness(miIr(approvalAll()), assignment = FakeAssignment(default = listOf("u1", "u2", "u3")))
            h.start()
            h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.tasksOf("BK-1")[0].id, Vote.REJECT, null, "u1"))
            val parent = h.store.instsOf("BK-1").single { it.miRole == MiRole.PARENT }
            parent.state shouldBe ActivityInstState.COMPLETED
            (
                h.store.instsOf("BK-1").count {
                    it.parentInstId == parent.id &&
                        it.state == ActivityInstState.CANCELLED_BY_SHORT_CIRCUIT
                }
            ) shouldBe 2
            h.store.root("BK-1").state shouldBe ExecutionState.COMPLETED
        }

        test("complete MI-ANY 首过即成") {
            val h = Harness(miIr(approvalAny()), assignment = FakeAssignment(default = listOf("u1", "u2")))
            h.start()
            val receipt = h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.tasksOf("BK-1")[0].id, Vote.APPROVE, null, "u1"))
            receipt.summary["outcome"] shouldBe "INSTANCE_COMPLETED"
        }

        test("complete MI-M-OF-N 双收敛") {
            val h = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2", "u3")))
            h.start()
            val tasks = h.store.tasksOf("BK-1").sortedBy { it.id }
            h.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[0].id, Vote.APPROVE, null, "u1")).summary["outcome"] shouldBe "DOCKED"
            h.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[1].id, Vote.APPROVE, null, "u2")).summary["outcome"] shouldBe
                "INSTANCE_COMPLETED"
        }

        test("complete MI 顺序递产") {
            val h =
                Harness(
                    miIr(ApprovalIr(ApprovalPolicyIr.ALL, sequential = true)),
                    assignment = FakeAssignment(default = listOf("u1", "u2", "u3")),
                )
            h.start()
            h.store.tasksOf("BK-1").size shouldBe 1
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
            h.store.tasksOf("BK-1").size shouldBe 2
        }

        test("complete MI 缺 m 防御出口") {
            val h =
                Harness(
                    miIr(ApprovalIr(ApprovalPolicyIr.M_OF_N, m = null)),
                    assignment = FakeAssignment(default = listOf("u1", "u2")),
                )
            h.start()
            assertCode(50001) { h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.tasksOf("BK-1")[0].id, Vote.APPROVE, null, "u1")) }
        }

        // ---- REJECT ----

        test("reject 意见必填与开关关闭") {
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

        test("reject 目标非法拒绝") {
            val h = Harness(twoTaskIr())
            h.start()
            h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
            val t2 = h.store.tasksOf("BK-1").first { it.nodeKey == "t2" && !it.state.isFinal }
            assertCode(40967) { h.dispatcher.dispatch(FlowCommand.Reject(t2.id, "ghost", "意见", Harness.ACTOR)) }
        }

        test("reject JUMP 回退重建") {
            val h = Harness(twoTaskIr())
            h.start()
            h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
            val t2 = h.store.tasksOf("BK-1").first { it.nodeKey == "t2" && !it.state.isFinal }
            val receipt = h.dispatcher.dispatch(FlowCommand.Reject(t2.id, "t1", "打回重做", Harness.ACTOR))
            receipt.trigger shouldBe Trigger.REJECT_SCOPE.name
            // 打回任务先以 REJECT 票完成（REJECT 触发源），其活动实例随作用域取消
            (
                h.store
                    .tasksOf("BK-1")
                    .single { it.id == t2.id }
                    .state
            ) shouldBe TaskState.COMPLETED
            (
                h.store
                    .tasksOf("BK-1")
                    .single { it.id == t2.id }
                    .vote
            ) shouldBe Vote.REJECT
            (
                h.store
                    .instsOf("BK-1")
                    .single { it.id == t2.activityInstId }
                    .state
            ) shouldBe ActivityInstState.CANCELLED_BY_REJECT_SCOPE
            (h.store.tasksOf("BK-1").count { it.nodeKey == "t1" && !it.state.isFinal }) shouldBe 1
            h.store.root("BK-1").activityId shouldBe "t1"
            h.publisher
                .types()
                .contains(FlowEventTypes.ACTIVITY_CANCELLED)
                .shouldBeTrue()
        }

        test("reject 白名单限界与 TERMINATE 模式") {
            val whitelistIr =
                twoTaskIr().let { d ->
                    d.copy(
                        nodes =
                            d.nodes.map {
                                if (it.key ==
                                    "t2"
                                ) {
                                    it.copy(operations = OperationsIr(rejectToNodes = listOf("t1")))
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
            assertCode(40967) { h.dispatcher.dispatch(FlowCommand.Reject(t2.id, "start", "意见", Harness.ACTOR)) }
            h.dispatcher.dispatch(FlowCommand.Reject(t2.id, "t1", "意见", Harness.ACTOR)).summary["target"] shouldBe "t1"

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
            h2.dispatcher.dispatch(FlowCommand.Reject(t2b.id, "t1", "意见", Harness.ACTOR)).trigger shouldBe Trigger.REJECT_TERMINATE.name
            h2.store.root("BK-1").state shouldBe ExecutionState.TERMINATED
        }

        // ---- TRANSFER ----

        test("transfer 转派与守卫") {
            val h = Harness(linearIr())
            h.start()
            val task = h.store.singleTask("BK-1")
            h.dispatcher.dispatch(FlowCommand.Transfer(task.id, "bob", "alice"))
            h.store.singleTask("BK-1").assignee shouldBe "bob"
            h.publisher
                .types()
                .contains(FlowEventTypes.TASK_TRANSFERRED)
                .shouldBeTrue()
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

        test("加签扩张计数与减签收缩") {
            val h = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2")))
            h.start()
            val first = h.store.tasksOf("BK-1")[0]
            val added = h.dispatcher.dispatch(FlowCommand.AddSign(first.id, "u9", "u1"))
            requireNotNull(added.summary["miTotal"]).toInt() shouldBe 3
            (h.store.instsOf("BK-1").count { it.parentInstId != null }) shouldBe 3
            assertCode(40414) { h.dispatcher.dispatch(FlowCommand.AddSign(9999, "u9", "u1")) }
            val another = h.store.tasksOf("BK-1").first { it.id != first.id && !it.state.isFinal }
            val removed = h.dispatcher.dispatch(FlowCommand.RemoveSign(another.id, "u1"))
            // 减签收缩计数：加签已把 miTotal 抬到 3（上一段已钉），RemoveSign `parent.miTotal =
            // (parent.miTotal - 1).coerceAtLeast(0)`（SignHandlers.kt:81）→ 3-1=2，
            // summary 取 `parent.miTotal.toString()`（SignHandlers.kt:94）。
            requireNotNull(removed.summary["miTotal"]).toInt() shouldBe 2
        }

        test("加减签仅限会签任务") {
            val h = Harness(linearIr())
            h.start()
            assertCode(40950) { h.dispatcher.dispatch(FlowCommand.AddSign(h.store.singleTask("BK-1").id, "u9", "alice")) }
            assertCode(40950) { h.dispatcher.dispatch(FlowCommand.RemoveSign(h.store.singleTask("BK-1").id, "alice")) }
        }

        // ---- 边界定时 ----

        test("边界定时中断与非中断") {
            val h = Harness(boundaryIr(cancelActivity = true))
            h.start()
            val job = h.store.lockJob("BK-1")
            h.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(job.id)).trigger shouldBe Trigger.BOUNDARY_FIRE.name
            h.store.root("BK-1").state shouldBe ExecutionState.COMPLETED
            (h.store.instsOf("BK-1").any { it.state == ActivityInstState.CANCELLED_BY_TIMEOUT }).shouldBeTrue()
            (h.store.jobsOf("BK-1").all { it.state == JobState.DONE }).shouldBeTrue()
            h.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(job.id)).summary["outcome"] shouldBe "ALREADY_DONE"

            // 非中断支直抵根 end 而宿主仍在途 = 严格收尾规则的运行期残余（V1 拦截面外，50001 防御）
            val h2 = Harness(boundaryIr(cancelActivity = false))
            h2.start()
            assertCode(50001) { h2.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(h2.store.lockJob("BK-1").id)) }
            h2.store.root("BK-1").activityId shouldBe "t1"
        }

        test("边界定时宿主已完跳过与未认领拒绝") {
            val h = Harness(boundaryIr())
            h.start()
            h.store
                .instance("BK-1")
                .activityInsts
                .clear()
            val job = h.store.jobsOf("BK-1").single { it.type == JobType.TIMER }
            job.state = JobState.LOCKED
            h.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(job.id)).summary["outcome"] shouldBe "SKIPPED"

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

        test("中间定时捕获到点放行") {
            val h = Harness(timerIr())
            h.start()
            val job = h.store.lockJob("BK-1")
            val receipt = h.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(job.id))
            receipt.summary["kind"] shouldBe "INTERMEDIATE"
            h.store.root("BK-1").state shouldBe ExecutionState.COMPLETED
        }

        test("作业消亡幂等出口") {
            Harness(linearIr()).dispatcher.dispatch(FlowCommand.BoundaryTimerFire(77)).summary["outcome"] shouldBe "JOB_GONE"
        }

        // ---- TIMEOUT_ACTION ----

        test("超时动作四型") {
            val h = Harness(boundaryIr())
            h.start()
            val actionJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
            actionJob.state = JobState.LOCKED
            h.dispatcher.dispatch(FlowCommand.TimeoutAction(actionJob.id))
            h.publisher
                .types()
                .contains(FlowEventTypes.TIMEOUT_ACTION)
                .shouldBeTrue()

            val approve = Harness(boundaryIr())
            approve.start()
            val approveJob = approve.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
            approveJob.payload = approveJob.payload!!.copy(action = "AUTO_APPROVE")
            approveJob.state = JobState.LOCKED
            approve.dispatcher.dispatch(FlowCommand.TimeoutAction(approveJob.id))
            approve.store.singleTask("BK-1").state shouldBe TaskState.COMPLETED
            approve.store.root("BK-1").state shouldBe ExecutionState.COMPLETED

            val reject = Harness(boundaryIr())
            reject.start()
            val rejectJob = reject.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
            rejectJob.payload = rejectJob.payload!!.copy(action = "AUTO_REJECT")
            rejectJob.state = JobState.LOCKED
            reject.dispatcher.dispatch(FlowCommand.TimeoutAction(rejectJob.id))
            reject.store.root("BK-1").state shouldBe ExecutionState.TERMINATED

            val urge = Harness(boundaryIr())
            urge.start()
            val urgeJob = urge.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
            urgeJob.payload = urgeJob.payload!!.copy(action = "URGE")
            urgeJob.state = JobState.LOCKED
            urge.dispatcher.dispatch(FlowCommand.TimeoutAction(urgeJob.id))
            (urge.publisher.types().count { it == FlowEventTypes.TIMEOUT_ACTION }) shouldBe 1
        }

        test("超时动作任务已完跳过与缺 payload 防御与消亡") {
            val h = Harness(boundaryIr())
            h.start()
            val actionJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
            actionJob.payload = actionJob.payload!!.copy(action = "AUTO_APPROVE")
            actionJob.state = JobState.LOCKED
            h.store.singleTask("BK-1").state = TaskState.COMPLETED
            h.dispatcher.dispatch(FlowCommand.TimeoutAction(actionJob.id)).summary["outcome"] shouldBe "SKIPPED"

            val h2 = Harness(boundaryIr())
            h2.start()
            val actionJob2 = h2.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
            actionJob2.payload = null
            actionJob2.state = JobState.LOCKED
            assertCode(50001) { h2.dispatcher.dispatch(FlowCommand.TimeoutAction(actionJob2.id)) }

            Harness(boundaryIr()).dispatcher.dispatch(FlowCommand.TimeoutAction(55)).summary["outcome"] shouldBe "JOB_GONE"
        }

        // ---- SKIP ----

        test("skip 跳步与守卫") {
            val h = Harness(twoTaskIr())
            h.start()
            val inst = h.store.instsOf("BK-1").single()
            val receipt = h.dispatcher.dispatch(FlowCommand.Skip(inst.id, "t2", "管理员跳步", "admin"))
            receipt.summary["to"] shouldBe "t2"
            h.store.root("BK-1").activityId shouldBe "t2"
            (
                h.store
                    .tasksOf("BK-1")
                    .single { it.nodeKey == "t1" }
                    .state
            ) shouldBe TaskState.CANCELLED_BY_SKIP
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

        test("强终与撤回") {
            val h = Harness(linearIr())
            h.start()
            h.dispatcher.dispatch(FlowCommand.ForceTerminate("BK-1", "治理强终", "admin"))
            h.store.root("BK-1").state shouldBe ExecutionState.TERMINATED
            h.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_TERMINATED)
                .shouldBeTrue()
            assertCode(40950) { h.dispatcher.dispatch(FlowCommand.ForceTerminate("BK-1", "again", "admin")) }
            assertCode(40001) { h.dispatcher.dispatch(FlowCommand.ForceTerminate("BK-1", " ", "admin")) }

            val h2 = Harness(linearIr())
            h2.start()
            assertCode(40950) { h2.dispatcher.dispatch(FlowCommand.Recall("BK-1", "撤回", "bob")) }
            h2.dispatcher.dispatch(FlowCommand.Recall("BK-1", "发起人撤回", "alice"))
            h2.store.root("BK-1").state shouldBe ExecutionState.TERMINATED
            h2.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_RECALLED)
                .shouldBeTrue()
            assertCode(40950) { h2.dispatcher.dispatch(FlowCommand.Recall("BK-1", "again", "alice")) }
            assertCode(40001) { h2.dispatcher.dispatch(FlowCommand.Recall("BK-1", " ", "alice")) }

            val h3 = Harness(linearIr().let { d -> d.copy(flowConfig = d.flowConfig.copy(recallEnabled = false)) })
            h3.start()
            assertCode(40950) { h3.dispatcher.dispatch(FlowCommand.Recall("BK-1", "撤回", "alice")) }
        }

        // ---- SUSPEND / RESUME ----

        test("挂起恢复幂等与作业联动") {
            val h = Harness(boundaryIr())
            h.start()
            h.dispatcher.dispatch(FlowCommand.Suspend("BK-1", "alice"))
            h.store.root("BK-1").state shouldBe ExecutionState.SUSPENDED
            (h.store.jobsOf("BK-1").all { it.state == JobState.SUSPENDED }).shouldBeTrue()
            h.dispatcher.dispatch(FlowCommand.Suspend("BK-1", "alice")).summary["idempotent"] shouldBe "true"
            h.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_SUSPENDED)
                .shouldBeTrue()
            assertCode(40960) { h.dispatcher.dispatch(FlowCommand.Claim(h.store.singleTask("BK-1").id, "alice")) }
            h.dispatcher.dispatch(FlowCommand.Resume("BK-1", "alice"))
            h.store.root("BK-1").state shouldBe ExecutionState.RUNNING
            (h.store.jobsOf("BK-1").all { it.state == JobState.READY }).shouldBeTrue()
            h.dispatcher.dispatch(FlowCommand.Resume("BK-1", "alice")).summary["idempotent"] shouldBe "true"
            h.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_RESUMED)
                .shouldBeTrue()

            val h2 = Harness(linearIr())
            h2.start()
            h2.dispatcher.dispatch(FlowCommand.ForceTerminate("BK-1", "x", "admin"))
            assertCode(40950) { h2.dispatcher.dispatch(FlowCommand.Suspend("BK-1", "alice")) }
            assertCode(40950) { h2.dispatcher.dispatch(FlowCommand.Resume("BK-1", "alice")) }
        }

        // ---- MIGRATE ----

        test("迁移成功换钉") {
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
            receipt.trigger shouldBe Trigger.MIGRATE.name
            h.store.root("BK-1").activityId shouldBe "t1"
            (h.store.appliedChanges.any { it.migratedIr != null }).shouldBeTrue()
            // 换钉落库：迁移后重载即目标版 IR（真库 ir_json 原位更新同语义——ExposedExecutionStore.updateInstanceIr）
            (
                h.store
                    .loadInstance("BK-1")!!
                    .ir
                    .node("t2")!!
                    .name
            ) shouldBe "t2b"
            h.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_MIGRATED)
                .shouldBeTrue()
        }

        test("迁移预检映射缺失与目标缺失与类型异型") {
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

        test("迁移终态拒与 join 基数不一致") {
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

        test("守卫身份四源") {
            val h = Harness(linearIr())
            h.start()
            val task = h.store.singleTask("BK-1")

            val sysCtx = guardCtx(h, "BK-1")
            CommandGuard.check(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "sys:gate", null), sysCtx)

            assertCode(
                40950,
            ) { CommandGuard.check(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "bob", null), guardCtx(h, "BK-1")) }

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

        test("幂等回放四态") {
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
            h.start(idemKey = "idem-1").businessKey shouldBe "BK-1"
            h.idempotency.nextOutcome = { IdempotencyBegin.Replay("not-json{", 200) }
            assertCode(50001) { h.start(idemKey = "idem-1") }
            h.idempotency.nextOutcome = { IdempotencyBegin.Conflict }
            assertCode(40903) { h.start(idemKey = "idem-1") }
        }

        test("乐观锁有界重试与耗尽显式失败") {
            val h = Harness(linearIr())
            h.store.failNextApplies = 1
            h.start().summary["outcome"] shouldBe "DOCKED"
            h.store.appliedChanges.size shouldBe 1

            val h2 = Harness(linearIr())
            h2.store.failNextApplies = 99
            assertCode(40964) { h2.start() }
        }

        test("装载面 40413") {
            assertCode(40413) { Harness(linearIr()).dispatcher.dispatch(FlowCommand.ForceTerminate("nope", "x", "admin")) }
        }
    })

// ---- helpers ----

private fun guardCtx(
    h: Harness,
    businessKey: String,
    command: FlowCommand = FlowCommand.Claim(1, Harness.ACTOR, null),
    tasks: List<TaskRow>? = null,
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
    val e = shouldThrow<KortexException> { block() }
    e.errorCode.code shouldBe code
}
