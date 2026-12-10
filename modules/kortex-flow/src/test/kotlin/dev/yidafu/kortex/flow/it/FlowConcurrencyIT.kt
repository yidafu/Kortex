package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeDefinitions
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.TEST_EVALUATOR
import dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT
import dev.yidafu.kortex.flow.core.forkJoinIr
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/*
 * F0 内核并发专项 IT 残余收口（切片 D——真库放大镜前置面）：
 * 双线程同任务双完成（至多一次推进 I3/I4）+ rev CAS 有界重试收敛 + I7 守恒断言
 * （全树无活跃执行 / join 记账 ≤ fork 基数 / 无孤儿）。并发竞争注入面（完成 vs 边界定时同活动）
 * 在内核 FakeStore 侧已有等价物（KernelGapRound* 系覆盖）；本 IT 为真库化等价面注记载体。
 */
class FlowConcurrencyIT :
    FunSpec({
        val store = PgHarness.boot()

        beforeTest {
            truncateFlowTables()
        }

        afterTest {
            truncateFlowTables()
        }

        fun dispatcher(publisher: RecordingPublisher = RecordingPublisher()): CommandDispatcher =
            CommandDispatcher(
                KernelDeps(
                    store = store,
                    definitions =
                        FakeDefinitions("proc-join", forkJoinIr()),
                    clock = FIXED_CLOCK,
                    evaluator = TEST_EVALUATOR,
                    assignment = FakeAssignment(default = listOf("alice")),
                    snapshotPort = TEST_SNAPSHOT_PORT,
                    publisher = publisher,
                    ids = SeqRowIds,
                    idempotency = FakeIdempotency(),
                    tx = ExposedTx,
                ),
            )

        test("双线程同任务双完成——至多一次推进 I3 且后到者 40966 幂等拒绝 I4") {
            val harnessDispatcher = dispatcher()
            harnessDispatcher.dispatch(FlowCommand.Start("BK-RACE", "proc-join", "alice"))
            val snapshot = inTx { store.loadInstance("BK-RACE") }!!
            val task = snapshot.tasks.first { it.nodeKey == "a" }
            val pool = Executors.newFixedThreadPool(2)
            val ready = CountDownLatch(2)
            val results =
                (1..2).map {
                    pool.submit(
                        Callable<Pair<String, Throwable?>> {
                            ready.countDown()
                            ready.await()
                            try {
                                harnessDispatcher.dispatch(
                                    FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"),
                                )
                                Pair("ok", null as Throwable?)
                            } catch (ex: Throwable) {
                                Pair("fail", ex)
                            }
                        },
                    )
                }
            val outcomes = results.map { it.get(30, TimeUnit.SECONDS) }
            pool.shutdown()
            // 恰一次 COMPLETE 转移 + 恰一次任务 COMPLETED；后到者重载见终态 = 40966（I4）
            outcomes.count { it.first == "ok" } shouldBe 1
            val failure = outcomes.firstOrNull { it.first == "fail" }?.second
            (
                failure == null ||
                    (
                        failure is KortexException &&
                            failure.errorCode.code in
                            setOf(FlowErrorCodes.TASK_NOT_ACTIVE.code, FlowErrorCodes.CONCURRENT_MODIFICATION.code)
                    )
            ) shouldBe true
            val snapshot2 = inTx { store.loadInstance("BK-RACE") }!!
            snapshot2.tasks.count { it.nodeKey == "a" && it.state == TaskState.COMPLETED } shouldBe 1
            snapshot2.hiTasks.size shouldBe 1
            countOf("kx_flow_transition_log", "business_key", "BK-RACE") shouldBe 2
        }

        test("fork-join 双分支并发到达——join 记账至多一次放行与 I7 守恒") {
            val harnessDispatcher = dispatcher()
            harnessDispatcher.dispatch(FlowCommand.Start("BK-PJOIN", "proc-join", "alice"))
            val snapshot = inTx { store.loadInstance("BK-PJOIN") }!!
            val taskA = snapshot.tasks.first { it.nodeKey == "a" }
            val taskB = snapshot.tasks.first { it.nodeKey == "b" }
            val pool = Executors.newFixedThreadPool(2)
            val ready = CountDownLatch(2)
            val results =
                listOf(taskA.id, taskB.id).map { taskId ->
                    pool.submit<Boolean> {
                        ready.countDown()
                        ready.await()
                        runCatching {
                            harnessDispatcher.dispatch(FlowCommand.TaskComplete(taskId, Vote.APPROVE, null, "alice"))
                        }.isSuccess
                    }
                }
            val bothOk = results.map { it.get(30, TimeUnit.SECONDS) == true }
            pool.shutdown()
            // 至少一分支成功推进；join 放行至多一次 → 实例完成事件恰一
            bothOk.any { it } shouldBe true
            // I7 守恒：全树终值无孤儿执行 + join 记账 ≤ fork 基数 + 无活跃活动实例
            val final = inTx { store.loadInstance("BK-PJOIN") }!!
            final.executions.none { !it.isTerminal } shouldBe true
            final.activityInsts.all { it.state.isFinal } shouldBe true
            final.activityInsts.filter { it.forkBase != null }.all { it.arrivedCount <= it.forkBase!! } shouldBe true
            countOf("kx_flow_transition_log", "business_key", "BK-PJOIN") shouldBe 3
        }
    })
