package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.OperationsIr
import dev.yidafu.kortex.flow.core.definition.ir.TimerIr
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.WaitReason
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.handlers.BoundaryTimerFireHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.TimeoutActionHandler
import dev.yidafu.kortex.flow.core.kernel.engine.DockOrPass
import dev.yidafu.kortex.flow.core.kernel.engine.DockResult
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe

/** 行为域：边界中断与预检族：join 记账、宿主锚防御、超时回执。原文件名按「覆盖率补测第 N 轮」编号，无业务语义，已按被测面重命名。 */
class KernelBoundaryAndPrecheckTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("join 记账基数不一致预检臂") {
            val h = Harness(forkJoinIr())
            seedInstance(
                h.store,
                forkJoinIr(),
                "BK-1",
                executions = listOf(seedExecution(1001, "BK-1", "join")),
                insts = listOf(seedInst(2001, "BK-1", 1001, "join", forkBase = 2)),
                jobs = listOf(seedTimerJob(4001, "BK-1", "join", "join")),
            )
            val joinTarget =
                irOf(
                    nodes = forkJoinIr().nodes.map { if (it.key == "join") it.copy(key = "join1") else it },
                    edges = forkJoinIr().edges.map { if (it.key == "e6") it.copy(source = "join1") else it },
                )
            // 全集可映射（insts 检查通过）→ 记账循环迭代 → 基数不一致（join1 无入度）
            assertCode(42260) {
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
            }
        }

        test("边界宿主锚缺失与执行缺失防御") {
            val h = Harness(boundaryIr())
            h.start()
            val timerJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMER }
            // 锚缺失：宿主实例全部为 CHILD 角色（无 PARENT/普通实例）
            val inst = h.store.instsOf("BK-1").single()
            inst.miRole = MiRole.CHILD
            timerJob.state = JobState.LOCKED
            assertDefensive { BoundaryTimerFireHandler.apply(ctxOf(h, FlowCommand.BoundaryTimerFire(timerJob.id))) }
            // 执行缺失：锚的 executionId 指向不存在执行
            timerJob.state = JobState.LOCKED
            inst.miRole = null
            inst.executionId = 7777
            assertDefensive { BoundaryTimerFireHandler.apply(ctxOf(h, FlowCommand.BoundaryTimerFire(timerJob.id))) }
        }

        test("超时动作 gone 与 DONE 直连臂") {
            val h = Harness(boundaryIr())
            h.start()
            // gone：聚合无此作业
            val gone = TimeoutActionHandler.apply(ctxOf(h, command = FlowCommand.TimeoutAction(999)))
            gone.summary["outcome"] shouldBe "JOB_GONE"
            // DONE：已完结作业幂等回执
            val actionJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMEOUT_ACTION }
            actionJob.state = JobState.DONE
            val done = TimeoutActionHandler.apply(ctxOf(h, command = FlowCommand.TimeoutAction(actionJob.id)))
            done.summary["outcome"] shouldBe "ALREADY_DONE"
        }

        test("边界中断 cancelActivity 空值臂") {
            // cancelActivity 缺省 null → 中断（elvis true 臂）
            val ir =
                irOf(
                    nodes =
                        listOf(
                            nodeOf("start", NodeType.START),
                            nodeOf("t1", NodeType.USER_TASK),
                            nodeOf("bd", NodeType.BOUNDARY_TIMER) {
                                copy(attachedTo = "t1", timer = TimerIr("PT1H"))
                            },
                            nodeOf("end", NodeType.END),
                            nodeOf("bdEnd", NodeType.END),
                        ),
                    edges = listOf(edgeOf("e1", "start", "t1"), edgeOf("e2", "t1", "end"), edgeOf("be1", "bd", "bdEnd")),
                )
            val h = Harness(ir)
            h.start()
            val boundaryJob = h.store.jobsOf("BK-1").single { it.type == JobType.TIMER }
            // boundary 节点 cancelActivity 声明为 null 时，NodeBehaviors 落库归一为 true（中断档）。
            // 旧断言 `!x || true` 恒真，改为校验该归一结果。
            boundaryJob.cancelActivity.shouldBeTrue()
            h.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(h.store.lockJob("BK-1").id))
            h.store.root("BK-1").state shouldBe ExecutionState.COMPLETED
        }

        test("reject 白名单内目标已过正命中") {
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
            // t1 ∈ 已经过 ∧ ∈ 白名单 → 正命中
            h.dispatcher.dispatch(FlowCommand.Reject(t2.id, "t1", "意见", "alice")).summary["target"] shouldBe "t1"
        }

        test("toDockOrPass 全臂直连") {
            DockResult.Docked(WaitReason.JOIN).toDockOrPass() shouldBe DockOrPass.Dock(WaitReason.JOIN)
            DockResult.InstanceCompleted.toDockOrPass() shouldBe DockOrPass.Complete(false)
        }

        test("finishSubprocess 锚活动无出边防御") {
            val ir =
                irOf(
                    nodes =
                        listOf(
                            nodeOf("start", NodeType.START),
                            nodeOf("sp", NodeType.SUBPROCESS),
                            nodeOf("spStart", NodeType.START, parentKey = "sp"),
                            nodeOf("spEnd", NodeType.END, parentKey = "sp"),
                            nodeOf("end", NodeType.END),
                        ),
                    edges = listOf(edgeOf("e1", "start", "sp"), edgeOf("se1", "spStart", "spEnd")),
                )
            val h = Harness(ir)
            // 内部 end → 作用域收尾 → 锚完成 → 父执行出边缺失（e2 缺失构图）→ 防御出口在 START 即触发
            assertDefensive { h.start() }
        }

        test("非中断边界停靠支线不触实例收尾") {
            val ir =
                irOf(
                    nodes =
                        listOf(
                            nodeOf("start", NodeType.START),
                            nodeOf("t1", NodeType.USER_TASK),
                            nodeOf("bd", NodeType.BOUNDARY_TIMER) {
                                copy(attachedTo = "t1", cancelActivity = false, timer = TimerIr("PT1H"))
                            },
                            nodeOf("end", NodeType.END),
                            nodeOf("bdTask", NodeType.USER_TASK),
                            nodeOf("bdEnd", NodeType.END),
                        ),
                    edges =
                        listOf(
                            edgeOf("e1", "start", "t1"),
                            edgeOf("e2", "t1", "end"),
                            edgeOf("be1", "bd", "bdTask"),
                            edgeOf("be2", "bdTask", "bdEnd"),
                        ),
                )
            val h = Harness(ir)
            h.start()
            h.dispatcher.dispatch(FlowCommand.BoundaryTimerFire(h.store.lockJob("BK-1").id))
            // 宿主仍停靠 t1；支线停靠 bdTask——双活跃并存
            h.store.root("BK-1").activityId shouldBe "t1"
            (
                h.store
                    .instance("BK-1")
                    .executions.values
                    .count { !it.isTerminal }
            ) shouldBe 2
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
