package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeDefinitions
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT
import dev.yidafu.kortex.flow.core.VOTE_EVALUATOR
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet
import dev.yidafu.kortex.flow.core.kernel.engine.OptimisticConflictException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/*
 * ExecutionStore 边界面 IT（切片 D 补口）：根执行实例头缺 ir_json 防御臂 / 反查正路径 /
 * MIGRATE 换钉（migratedIr 变更集直落）→ ir_json 原位更新 / CAS 失配臂（load 后旁路推 rev）。
 */
class FlowStoreEdgeIT :
    FunSpec({
        val store = PgHarness.boot()

        beforeTest {
            truncateFlowTables()
        }

        afterTest {
            truncateFlowTables()
        }

        fun dispatcher(
            ir: ProcessIr,
            defKey: String = "proc-edge",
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
                ),
            )

        test("根执行实例头缺 ir_json——loadInstance 防御臂抛冲突异常") {
            rawUpdate(
                "INSERT INTO kx_flow_execution (id, instance_id, business_key, activity_id, scope, state, is_active, " +
                    "started_at, rev, started_by) VALUES (9001, 'BK-BARE', 'BK-BARE', 'x', 'PROCESS', 'RUNNING', TRUE, now(), 1, 'sys')",
            )
            val ex = shouldThrow<OptimisticConflictException> { inTx { store.loadInstance("BK-BARE") } }
            withClue("实际：${ex.message}") { ex.message.orEmpty().shouldContain("ir_json") }
            withClue("防御异常须带上业务键") { ex.message.orEmpty().shouldContain("BK-BARE") }
        }

        test("活动实例反查正路径——activityInstBusinessKey 命中真实行") {
            val dispatcher = dispatcher(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-AIBK", "proc-edge", "alice"))
            val inst = inTx { store.loadInstance("BK-AIBK") }!!.activityInsts.single()
            inTx { store.activityInstBusinessKey(inst.id) } shouldBe "BK-AIBK"
        }

        test("MIGRATE 换钉——migratedIr 变更集直落 ir_json 原位更新") {
            val dispatcher = dispatcher(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-MIG", "proc-edge", "alice"))
            val snapshot = inTx { store.loadInstance("BK-MIG") }!!
            val root = snapshot.root()
            val newIr = snapshot.ir.copy(processKey = "proc-edge-v2")
            inTx {
                store.apply(
                    AggregateChangeSet(
                        updateExecutions = listOf(root),
                        migratedIr = newIr,
                    ).ordered(),
                )
            }
            inTx { store.loadInstance("BK-MIG") }!!.ir.processKey shouldBe "proc-edge-v2"
        }

        test("CAS 失配臂——load 后旁路推 rev 四表全部进冲突重试收敛") {
            val dispatcher = dispatcher(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-CAS4", "proc-edge", "alice"))
            // task 行旁路推 rev（load 后）→ TASK_COMPLETE CAS 0 行 → 冲突重试重载收敛
            val task = inTx { store.loadInstance("BK-CAS4") }!!.tasks.single()
            // 阳性对照：0 行 = 旁路未命中（列/键漂移）→ 冲突重试主张未行使即空转绿
            withClue("rev 旁路注入须命中 1 行") {
                rawUpdate("UPDATE kx_flow_task SET rev = rev + 1 WHERE instance_id = 'BK-CAS4'") shouldBe 1
            }
            dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
            inTx { store.loadInstance("BK-CAS4") }!!
                .tasks
                .first { it.id == task.id }
                .state shouldBe TaskState.COMPLETED
        }

        test("decodeTimeoutPayload 形态防御——非对象载荷降级 null 不炸装载") {
            val irJson =
                KJson.default.encodeToString(
                    ProcessIr
                        .serializer(),
                    approvalChainIr(),
                )
            rawUpdateParams(
                "INSERT INTO kx_flow_execution (id, instance_id, business_key, activity_id, scope, state, is_active, started_at, rev, " +
                    "started_by, def_key, process_version, ir_json) VALUES (?, ?, ?, ?, ?, ?, ?, now(), ?, ?, ?, ?, ?::jsonb)",
                listOf(9101, "BK-PAY", "BK-PAY", "x", "PROCESS", "RUNNING", true, 1, "sys", "proc-edge", 1, irJson),
            )
            rawUpdate(
                "INSERT INTO kx_flow_job (id, job_type, instance_id, business_key, node_key, attached_to_key, due_at, cancel_activity, " +
                    "payload, state, rev) VALUES (9102, 'TIMER', 'BK-PAY', 'BK-PAY', 'n', 'n', now(), FALSE, '42', 'READY', 0)",
            )
            rawUpdate(
                "INSERT INTO kx_flow_job (id, job_type, instance_id, business_key, node_key, attached_to_key, due_at, cancel_activity, " +
                    "payload, state, rev) VALUES (9103, 'TIMEOUT_ACTION', 'BK-PAY', 'BK-PAY', 'n', 'n', now(), FALSE, '{\"action\":\"REMIND\"}', 'READY', 0)",
            )
            val snapshot = inTx { store.loadInstance("BK-PAY") }!!
            // 非对象载荷 → null；合法投影 → 还原
            snapshot.jobs
                .first { it.id == 9102L }
                .payload
                .shouldBeNull()
            snapshot.jobs
                .first { it.id == 9103L }
                .payload
                .shouldNotBeNull()
        }
    })
