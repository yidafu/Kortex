package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.boundaryIr
import dev.yidafu.kortex.flow.core.forkJoinIr
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * ExecutionStore Exposed 实现真库 IT（§2.5.6 重载/写序/CAS 冲突同通道——F2 落地门禁）：
 * START 落库 → 整实例重载回环（含根执行实例头三列 / 历史 / 任务 / 作业全行族）→ CAS 失配冲突 →
 * 唯一约束冲突（uk_flow_business_key 重复 START）→ 多命令历史截尾增量（载入计数截尾）→
 * join 记账部分唯一索引收敛。测试侧直读 store 一律经 inTx（命令管线外 store 访问须在事务内）。
 */
class FlowStoreIT {
    private val store = PgHarness.boot()

    @BeforeTest
    fun setUp() {
        truncateFlowTables()
    }

    @AfterTest
    fun tearDown() {
        truncateFlowTables()
    }

    @Test
    fun `START 落库与整实例重载回环——实例头三列与全行族`() {
        val harness = PgHarness(approvalChainIr(), store = store)
        harness.start("BK-ROUND")
        val snapshot =
            inTx { store.loadInstance("BK-ROUND") }
                ?: throw AssertionError("实例重载缺失")
        assertEquals("proc-approval", snapshot.ir.processKey)
        assertEquals(1, snapshot.version)
        val root = snapshot.root()
        assertEquals("BK-ROUND", root.businessKey)
        // start = 瞬态节点（零运行时行）——START 推进后根执行停靠首任务 t1（§2.5.6 停靠规则）
        assertEquals("t1", root.activityId)
        assertEquals(1, snapshot.activityInsts.size)
        assertEquals(1, snapshot.tasks.size)
        assertEquals(1, countOf("kx_flow_transition_log", "business_key", "BK-ROUND"))
        assertEquals(1, snapshot.hiActivities.size)
        assertEquals("BK-ROUND", inTx { store.taskBusinessKey(snapshot.tasks.single().id) })
        assertNull(inTx { store.taskBusinessKey(-1) })
        assertNull(inTx { store.activityInstBusinessKey(-1) })
        assertNull(inTx { store.loadInstance("BK-MISSING") })
    }

    @Test
    fun `唯一约束冲突——同 businessKey 重复 START 撞 uk_flow_business_key 进冲突通道`() {
        val harness = PgHarness(approvalChainIr(), store = store)
        harness.start("BK-DUP")
        val ex =
            assertFailsWith<KortexException> {
                harness.dispatcher.dispatch(FlowCommand.Start("BK-DUP", "proc-approval", "alice"))
            }
        assertEquals(40961, ex.errorCode.code)
    }

    @Test
    fun `任务完成多命令——历史截尾增量不重复落库`() {
        val harness = PgHarness(approvalChainIr(), store = store)
        harness.start("BK-HI")
        val task = inTx { store.loadInstance("BK-HI") }!!.tasks.single()
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
        val snapshot = inTx { store.loadInstance("BK-HI") }!!
        assertEquals(1, snapshot.tasks.count { it.state == TaskState.COMPLETED })
        // hi_activity：start + t1 + gw（瞬态节点照记 entered = completed 同刻 §2.5.6）= 3 行
        // ——重载历史前缀截尾：聚合 flush 全量携行不重复 INSERT（多命令历史单源）
        assertEquals(3, snapshot.hiActivities.size)
        assertEquals(1, snapshot.hiTasks.size)
        assertTrue(countOf("kx_flow_transition_log", "business_key", "BK-HI") >= 2)
    }

    @Test
    fun `rev CAS 失配——行间并发写同通道冲突重试收敛`() {
        val harness = PgHarness(approvalChainIr(), store = store)
        harness.start("BK-CAS")
        val task = inTx { store.loadInstance("BK-CAS") }!!.tasks.single()
        // 直接 SQL 旁路推进 rev（模拟并发命令已先行提交——命令重载预期失配 → 冲突重试重载收敛）
        // 阳性对照：0 行 = 旁路未命中（列/键漂移）→ 冲突重试主张未行使即空转绿
        assertEquals(1, rawUpdate("UPDATE kx_flow_task SET rev = rev + 1 WHERE business_key = 'BK-CAS'"), "rev 旁路注入须命中 1 行")
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
        assertEquals(
            TaskState.COMPLETED,
            inTx { store.loadInstance("BK-CAS") }!!
                .tasks
                .first { it.nodeKey == "t1" }
                .state,
        )
    }

    @Test
    fun `缺失实例命令——任务反查 40414 与实例缺失 40413`() {
        val harness = PgHarness(approvalChainIr(), store = store)
        val ex1 = assertFailsWith<KortexException> { harness.dispatcher.dispatch(FlowCommand.Claim(999, "alice")) }
        assertEquals(40414, ex1.errorCode.code)
        val ex2 =
            assertFailsWith<KortexException> {
                harness.dispatcher.dispatch(FlowCommand.ForceTerminate("BK-NONE", "comment", "admin"))
            }
        assertEquals(40413, ex2.errorCode.code)
    }

    @Test
    fun `作业行族回环——TIMER 作业落库重载与反查`() {
        val harness = PgHarness(boundaryIr(), store = store)
        harness.start("BK-JOB")
        val snapshot = inTx { store.loadInstance("BK-JOB") }!!
        val job = snapshot.jobs.first { it.type == JobType.TIMER }
        assertEquals("TIMER", job.type.name)
        assertNotNull(inTx { store.jobBusinessKey(job.id) })
        assertNull(inTx { store.jobBusinessKey(-1) })
    }

    @Test
    fun `join 记账活跃行部分唯一索引——双分支顺序到达放行实例完成`() {
        val harness = PgHarness(forkJoinIr(), store = store)
        harness.start("BK-JOIN")
        val snapshot = inTx { store.loadInstance("BK-JOIN") }!!
        val taskA = snapshot.tasks.first { it.nodeKey == "a" }
        val taskB = snapshot.tasks.first { it.nodeKey == "b" }
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(taskA.id, Vote.APPROVE, null, "alice"))
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(taskB.id, Vote.APPROVE, null, "alice"))
        // join 消费到达执行 →「最后到达分支续走」形态差（投影不可辨 §2.5.1）——
        // 实例完成判定锚 = flow.instance.completed 事件 + 全树无活跃执行（I7）
        assertTrue(harness.publisher.types().contains(dev.yidafu.kortex.flow.core.kernel.FlowEventTypes.INSTANCE_COMPLETED))
        assertTrue(inTx { store.loadInstance("BK-JOIN") }!!.executions.none { !it.isTerminal })
        assertTrue(countOf("kx_flow_transition_log", "business_key", "BK-JOIN") >= 3)
    }
}
