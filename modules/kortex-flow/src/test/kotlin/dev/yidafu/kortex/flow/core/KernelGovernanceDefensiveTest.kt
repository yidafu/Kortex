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
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe

/** 行为域：治理命令防御族：终态幂等、reject/transfer 缺行、迁移预检。原文件名按「覆盖率补测第 N 轮」编号，无业务语义，已按被测面重命名。 */
class KernelGovernanceDefensiveTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // ---- 终态 + 幂等键空值组合臂 ----

        test("终态任务无幂等键直接 40966") {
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

        test("reject 与 transfer 的任务节点缺失防御") {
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

        test("reject 作用域内兄弟执行一并终结") {
            val h = Harness(twoTaskIr())
            h.start()
            h.store.instance("BK-1").executions[1002] =
                seedExecution(1002, "BK-1", "t1", parentExecutionId = h.store.root("BK-1").id)
            h.dispatcher.dispatch(FlowCommand.TaskComplete(h.store.singleTask("BK-1").id, Vote.APPROVE, null, "alice"))
            val t2 = h.store.tasksOf("BK-1").first { it.nodeKey == "t2" && !it.state.isFinal }
            h.dispatcher.dispatch(FlowCommand.Reject(t2.id, "t1", "打回", "alice"))
            (
                h.store
                    .instance("BK-1")
                    .executions
                    .getValue(1002L)
                    .state
            ) shouldBe ExecutionState.TERMINATED
        }

        // ---- 迁移回退臂与预检补臂 ----

        test("迁移终态执行共存与作业双键回退") {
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
                        // nodeKey "bd" ∉ 映射（回退臂）、attachedToKey "t1" ∈ 映射（重挂臂）——同键形态下两臂同值
                        seedTimerJob(4001, "BK-1", "bd", "t1"),
                        seedTimerJob(4002, "BK-1", "bd", "bd", state = JobState.DONE),
                    ),
            )
            // 原写法目标版 = 源 IR、映射 = t1→t1 恒等：重挂写入与读回同值，映射臂不可观察。
            // 现目标版把 t1 改名 t1b（同型 USER_TASK——预检停靠同型臂过，MigrateHandler.kt:98-103）。
            val renamedTarget = twoTaskIr().let { d -> d.copy(nodes = d.nodes.map { if (it.key == "t1") it.copy(key = "t1b") else it }) }
            val receipt =
                h.dispatcher.dispatch(
                    FlowCommand.Migrate(
                        "BK-1",
                        "proc",
                        2,
                        renamedTarget,
                        mapOf("start" to "start", "t1" to "t1b", "t2" to "t2", "end" to "endx"),
                        Harness.ACTOR,
                    ),
                )
            receipt.trigger shouldBe "MIGRATE"
            // 作业双键分别走两条臂（MigrateHandler.kt:44-45）：nodeKey ∉ 映射 → `?: job.nodeKey` 回退；
            // attachedToKey ∈ 映射 → 重挂 t1b
            val job = h.store.jobsOf("BK-1").single { it.id == 4001L }
            job.nodeKey shouldBe "bd"
            job.attachedToKey shouldBe "t1b"
            // 终态执行共存面：活跃执行随映射换停靠键（MigrateHandler.kt:28-33 filter !isTerminal），
            // 已终态兄弟行整体不入映射——"end" 故意映到目标版不存在的键，终态过滤臂失效即 42260 或被改写
            // （isTerminal 判据 = COMPLETED/TERMINATED，ExecutionRows.kt:60；预检同过滤器 :81-82）
            val migratedInstance = h.store.instance("BK-1")
            val migratedExec = migratedInstance.executions.getValue(1001L)
            migratedExec.activityId shouldBe "t1b"
            val terminatedExec = migratedInstance.executions.getValue(1002L)
            terminatedExec.state shouldBe ExecutionState.TERMINATED
            withClue("终态执行行不入重挂臂：当前活动保持原键") { terminatedExec.activityId shouldBe "end" }
        }

        test("迁移预检 join 记账映射缺失与源节点缺失防御") {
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
                        mapOf(
                            "start" to "start",
                            "fork" to "fork",
                            "a" to "a",
                            "b" to "b",
                            "join" to "join",
                            "end" to "end",
                            "ghost" to "a",
                        ),
                        Harness.ACTOR,
                    ),
                )
            }
        }

        // ---- 挂起 / 恢复过滤空集臂 ----

        test("挂起恢复作业过滤空集") {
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
            h.store.root("BK-1").state shouldBe ExecutionState.SUSPENDED
            (h.store.jobsOf("BK-1").all { it.state == JobState.DONE }).shouldBeTrue()
            h.dispatcher.dispatch(FlowCommand.Resume("BK-1", "alice"))
            h.store.root("BK-1").state shouldBe ExecutionState.RUNNING
        }

        // ---- 加减签防御（父行节点缺失 / 父行执行缺失）----

        test("加减签父行节点缺失防御臂") {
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
                    ctxOf(
                        h,
                        ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds()),
                        FlowCommand.AddSign(3001, "u9", "alice", null),
                    ),
                )
            }
            assertDefensive {
                RemoveSignHandler.apply(
                    ctxOf(h, ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds()), FlowCommand.RemoveSign(3001, "alice", null)),
                )
            }
        }

        test("加签父行执行缺失防御臂") {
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
                    ctxOf(
                        h,
                        ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds()),
                        FlowCommand.AddSign(3001, "u9", "alice", null),
                    ),
                )
            }
        }

        test("spawnNext 父行执行缺失防御") {
            val h =
                Harness(
                    miIr(ApprovalIr(ApprovalPolicyIr.ALL, sequential = true)),
                    assignment = FakeAssignment(default = listOf("u1", "u2")),
                )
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

        test("requireTask 与 requireInst 直连") {
            val h = Harness(linearIr())
            h.start()
            val ctx = ctxOf(h, ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds()), FlowCommand.Claim(9999, "alice", null))
            assertDefensive { requireTask(ctx, 9999) }
            assertDefensive { requireInst(ctx, 9999) }
        }

        // ---- 求值包裹臂 ----

        test("UEL 未闭合包裹拒收") {
            val unclosed = shouldThrow<IllegalConditionException> { UelTranslator.translate("\${a == true") }
            withClue("实际：${unclosed.message}") {
                unclosed.message
                    .orEmpty()
                    .contains("包裹形态")
                    .shouldBeTrue()
            }
            withClue("异常须回显源条件") {
                unclosed.message
                    .orEmpty()
                    .contains("a == true")
                    .shouldBeTrue()
            }
            val stray = shouldThrow<IllegalConditionException> { UelTranslator.translate("x} tail") }
            withClue("实际：${stray.message}") {
                stray.message
                    .orEmpty()
                    .contains("包裹形态")
                    .shouldBeTrue()
            }
            withClue("异常须回显源条件") {
                stray.message
                    .orEmpty()
                    .contains("x} tail")
                    .shouldBeTrue()
            }
        }

        // ---- 聚合查询面过滤组合臂 ----

        test("聚合查询面过滤组合") {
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
            (aggregate.runningExecutionsAt("t1").map { it.id }) shouldBe listOf(1001L)
            // 终态任务不入活动任务查询
            (aggregate.activeTasksOfNode("t1").map { it.id }) shouldBe listOf(3001L)
            // DEAD / 异节点作业不入挂接查询
            (aggregate.activeJobsAttachedTo("t1").map { it.id }) shouldBe listOf(4001L)
            // 作用域作业：any-false（挂接节点无活跃实例）臂
            val cancelSet = aggregate.activeInScope(1001L)
            (cancelSet.jobs.none { it.attachedToKey == "other" }).shouldBeTrue()
        }

        // ---- flush 绑定非新实例强空臂 ----

        test("非新实例不落新实例绑定") {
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
            (
                h.store.appliedChanges
                    .single()
                    .newInstanceBinding == null
            ).shouldBeTrue()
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
    command: FlowCommand,
    ir: ProcessIr = h.ir,
): CommandContext = CommandContext(command, ir, 1, aggregate, h.deps)

private fun assertDefensive(block: () -> Unit) {
    val e = shouldThrow<KortexException> { block() }
    e.errorCode.code shouldBe FlowErrorCodes.KERNEL_DEFENSIVE.code
}
