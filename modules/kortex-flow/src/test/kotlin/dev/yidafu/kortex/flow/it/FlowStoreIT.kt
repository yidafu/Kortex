package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.boundaryIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.forkJoinIr
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.miIr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/*
 * ExecutionStore Exposed 实现真库 IT（重载/写序/CAS 冲突同通道——F2 落地门禁）：
 * START 落库 → 整实例重载回环（含根执行实例头三列 / 历史 / 任务 / 作业全行族）→ CAS 失配冲突 →
 * 唯一约束冲突（uk_flow_business_key 重复 START）→ 多命令历史截尾增量（水位随聚合承载）→
 * join 记账部分唯一索引收敛。测试侧直读 store 一律经 inTx（命令管线外 store 访问须在事务内）。
 */
class FlowStoreIT :
    FunSpec({
        val store = PgHarness.boot()

        beforeTest {
            truncateFlowTables()
        }

        afterTest {
            truncateFlowTables()
        }

        test("START 落库与整实例重载回环——实例头三列与全行族") {
            val harness = PgHarness(approvalChainIr(), store = store)
            harness.start("BK-ROUND")
            val snapshot =
                inTx { store.loadInstance("BK-ROUND") }
                    ?: throw AssertionError("实例重载缺失")
            snapshot.ir.processKey shouldBe "proc-approval"
            snapshot.version shouldBe 1
            val root = snapshot.root()
            root.businessKey shouldBe "BK-ROUND"
            // start = 瞬态节点（零运行时行）——START 推进后根执行停靠首任务 t1（停靠规则）
            root.activityId shouldBe "t1"
            snapshot.activityInsts.size shouldBe 1
            snapshot.tasks.size shouldBe 1
            countOf("kx_flow_transition_log", "business_key", "BK-ROUND") shouldBe 1
            snapshot.hiActivities.size shouldBe 1
            inTx { store.taskBusinessKey(snapshot.tasks.single().id) } shouldBe "BK-ROUND"
            inTx { store.taskBusinessKey(-1) }.shouldBeNull()
            inTx { store.activityInstBusinessKey(-1) }.shouldBeNull()
            inTx { store.loadInstance("BK-MISSING") }.shouldBeNull()
        }

        test("顺序会签用持久冻结名单，不受实时分派名单缩减影响") {
            var candidates = listOf("alice", "bob")
            val ir = miIr(ApprovalIr(ApprovalPolicyIr.ALL, sequential = true))
            val harness = PgHarness(ir, store = store, assignment = { candidates })
            val bk = "BK-MI-ROSTER"
            harness.start(bk)
            val first = inTx { store.loadInstance(bk) }.shouldNotBeNull().tasks.single()
            candidates = listOf("alice")
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(first.id, Vote.APPROVE, null, "alice"))
            val second = inTx { store.loadInstance(bk) }.shouldNotBeNull().tasks.single { !it.state.isFinal }
            second.candidateUsers shouldBe listOf("bob")
        }

        test("冻结名单耗尽仍不收敛属不变量破坏，运行期硬失败") {
            val ir = miIr(ApprovalIr(ApprovalPolicyIr.ALL, sequential = true))
            val harness =
                PgHarness(
                    ir,
                    store = store,
                    assignment =
                        FakeAssignment(default = listOf("a", "b")),
                )
            val bk = "BK-MI-EXHAUSTED"
            harness.start(bk)
            rawUpdate(
                "UPDATE kx_flow_activity_inst SET mi_remaining_assignees = '[]'::jsonb WHERE instance_id = '$bk' AND mi_role = 'PARENT'",
            )
            val first = inTx { store.loadInstance(bk) }.shouldNotBeNull().tasks.single()
            val ex =
                shouldThrow<KortexException> { harness.dispatcher.dispatch(FlowCommand.TaskComplete(first.id, Vote.APPROVE, null, "a")) }
            ex.errorCode.code shouldBe 50001
        }

        test("存量顺序会签缺冻结名单时拒绝继续而不是重解析人员") {
            val ir = miIr(ApprovalIr(ApprovalPolicyIr.ALL, sequential = true))
            val harness =
                PgHarness(
                    ir,
                    store = store,
                    assignment =
                        FakeAssignment(default = listOf("a", "b")),
                )
            val bk = "BK-MI-LEGACY"
            harness.start(bk)
            rawUpdate("UPDATE kx_flow_activity_inst SET mi_remaining_assignees = NULL WHERE instance_id = '$bk' AND mi_role = 'PARENT'")
            val first = inTx { store.loadInstance(bk) }.shouldNotBeNull().tasks.single()
            val ex =
                shouldThrow<KortexException> {
                    harness.dispatcher.dispatch(FlowCommand.TaskComplete(first.id, Vote.APPROVE, null, "a"))
                }
            ex.errorCode.code shouldBe 40950
            withClue(ex.message) { ex.message!!.shouldContain("冻结名单") }
            inTx { store.loadInstance(bk) }
                .shouldNotBeNull()
                .tasks
                .single()
                .state shouldBe TaskState.CREATED
        }

        test("唯一约束冲突——同 businessKey 重复 START 撞 uk_flow_business_key 进冲突通道") {
            val harness = PgHarness(approvalChainIr(), store = store)
            harness.start("BK-DUP")
            val ex =
                shouldThrow<KortexException> {
                    harness.dispatcher.dispatch(FlowCommand.Start("BK-DUP", "proc-approval", "alice"))
                }
            ex.errorCode.code shouldBe 40961
        }

        test("任务完成多命令——历史截尾增量不重复落库") {
            val harness = PgHarness(approvalChainIr(), store = store)
            harness.start("BK-HI")
            val task = inTx { store.loadInstance("BK-HI") }!!.tasks.single()
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
            val snapshot = inTx { store.loadInstance("BK-HI") }!!
            snapshot.tasks.count { it.state == TaskState.COMPLETED } shouldBe 1
            // hi_activity：start + t1 + gw（瞬态节点照记 entered = completed 同刻）= 3 行
            // ——重载历史前缀截尾：聚合 flush 全量携行不重复 INSERT（多命令历史单源）
            snapshot.hiActivities.size shouldBe 3
            snapshot.hiTasks.size shouldBe 1
            (countOf("kx_flow_transition_log", "business_key", "BK-HI") >= 2) shouldBe true
        }

        test("仅任务变更命令（签收）——历史三表零重插，完成只增尾段") {
            val harness = PgHarness(approvalChainIr(), store = store)
            harness.start("BK-HI-CLAIM")
            val hiAct0 = countOf("kx_flow_hi_activity", "instance_id", "BK-HI-CLAIM")
            val hiTask0 = countOf("kx_flow_hi_task", "instance_id", "BK-HI-CLAIM")
            val hiJob0 = countOf("kx_flow_hi_job", "instance_id", "BK-HI-CLAIM")
            // 阳性对照：START 已写活动历史行（否则「零重插」断言在零基线上空转）
            withClue("前提：START 已落历史行") { (hiAct0 >= 1) shouldBe true }
            val task = inTx { store.loadInstance("BK-HI-CLAIM") }!!.tasks.single()

            // CLAIM 的变更集 = 仅 updateTasks（无执行行 / 无活动实例行 / 无新历史行）。
            // 截尾依据 = 随聚合承载的装载水位，不依赖变更集里出现哪一类行 ⇒ 三表行数纹丝不动。
            // （历史表只有非唯一索引，重插不报错——只在轨迹读面成倍出现，故必须在行数上钉死。）
            harness.dispatcher.dispatch(FlowCommand.Claim(task.id, "alice"))
            withClue("签收确已落库（非空跑）") {
                inTx { store.loadInstance("BK-HI-CLAIM") }!!.tasks.single().state shouldBe TaskState.CLAIMED
            }
            countOf("kx_flow_hi_activity", "instance_id", "BK-HI-CLAIM") shouldBe hiAct0
            countOf("kx_flow_hi_task", "instance_id", "BK-HI-CLAIM") shouldBe hiTask0
            countOf("kx_flow_hi_job", "instance_id", "BK-HI-CLAIM") shouldBe hiJob0

            // 同实例再完成：历史只增本命令尾段（前缀不因第二次 flush 重播）
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
            countOf("kx_flow_hi_activity", "instance_id", "BK-HI-CLAIM") shouldBe hiAct0 + 2
            countOf("kx_flow_hi_task", "instance_id", "BK-HI-CLAIM") shouldBe hiTask0 + 1
        }

        test("rev CAS 失配——行间并发写同通道冲突重试收敛") {
            val harness = PgHarness(approvalChainIr(), store = store)
            harness.start("BK-CAS")
            val task = inTx { store.loadInstance("BK-CAS") }!!.tasks.single()
            // 直接 SQL 旁路推进 rev（模拟并发命令已先行提交——命令重载预期失配 → 冲突重试重载收敛）
            // 阳性对照：0 行 = 旁路未命中（列/键漂移）→ 冲突重试主张未行使即空转绿
            withClue("rev 旁路注入须命中 1 行") {
                rawUpdate("UPDATE kx_flow_task SET rev = rev + 1 WHERE business_key = 'BK-CAS'") shouldBe 1
            }
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
            inTx { store.loadInstance("BK-CAS") }!!
                .tasks
                .first { it.nodeKey == "t1" }
                .state shouldBe TaskState.COMPLETED
        }

        test("缺失实例命令——任务反查 40414 与实例缺失 40413") {
            val harness = PgHarness(approvalChainIr(), store = store)
            val ex1 = shouldThrow<KortexException> { harness.dispatcher.dispatch(FlowCommand.Claim(999, "alice")) }
            ex1.errorCode.code shouldBe 40414
            val ex2 =
                shouldThrow<KortexException> {
                    harness.dispatcher.dispatch(FlowCommand.ForceTerminate("BK-NONE", "comment", "admin"))
                }
            ex2.errorCode.code shouldBe 40413
        }

        test("作业行族回环——TIMER 作业落库重载与反查") {
            val harness = PgHarness(boundaryIr(), store = store)
            harness.start("BK-JOB")
            val snapshot = inTx { store.loadInstance("BK-JOB") }!!
            val job = snapshot.jobs.first { it.type == JobType.TIMER }
            job.type.name shouldBe "TIMER"
            inTx { store.jobBusinessKey(job.id) }.shouldNotBeNull()
            inTx { store.jobBusinessKey(-1) }.shouldBeNull()
            // 载荷非对象（异形 JSONB）→ 解码降级 null，不炸实例装载
            rawUpdate("UPDATE kx_flow_job SET payload = '[1]'::jsonb WHERE id = ${job.id}")
            inTx { store.loadInstance("BK-JOB") }!!
                .jobs
                .single { it.id == job.id }
                .payload
                .shouldBeNull()
            rawUpdate("UPDATE kx_flow_job SET payload = '{\"x\":1}'::jsonb WHERE id = ${job.id}")
            inTx { store.loadInstance("BK-JOB") }!!
                .jobs
                .single { it.id == job.id }
                .payload
                .shouldBeNull()
            rawUpdate("UPDATE kx_flow_job SET payload = '{\"action\":{\"x\":1}}'::jsonb WHERE id = ${job.id}")
            inTx { store.loadInstance("BK-JOB") }!!
                .jobs
                .single { it.id == job.id }
                .payload
                .shouldBeNull()
        }

        test("join 记账活跃行部分唯一索引——双分支顺序到达放行实例完成") {
            val harness = PgHarness(forkJoinIr(), store = store)
            harness.start("BK-JOIN")
            val snapshot = inTx { store.loadInstance("BK-JOIN") }!!
            val taskA = snapshot.tasks.first { it.nodeKey == "a" }
            val taskB = snapshot.tasks.first { it.nodeKey == "b" }
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(taskA.id, Vote.APPROVE, null, "alice"))
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(taskB.id, Vote.APPROVE, null, "alice"))
            (harness.publisher.types().contains(FlowEventTypes.INSTANCE_COMPLETED)) shouldBe true
            val completed = inTx { store.loadInstance("BK-JOIN") }.shouldNotBeNull()
            completed.root().id shouldBe snapshot.root().id
            completed.root().state shouldBe ExecutionState.COMPLETED
            (completed.executions.all { it.isTerminal }) shouldBe true
            (countOf("kx_flow_transition_log", "business_key", "BK-JOIN") >= 3) shouldBe true
        }
    })
