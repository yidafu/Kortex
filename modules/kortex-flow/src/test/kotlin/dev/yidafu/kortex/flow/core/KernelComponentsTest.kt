package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.HiActivityRow
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.flow.core.kernel.engine.OptimisticConflictException
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeType
import dev.yidafu.kortex.flow.core.kernel.eval.IllegalConditionException
import dev.yidafu.kortex.flow.core.kernel.eval.ProjectionBuilder
import dev.yidafu.kortex.flow.core.kernel.eval.UelTranslator
import dev.yidafu.kortex.flow.core.kernel.ports.RowIdSequence
import dev.yidafu.kortex.flow.core.kernel.ports.SnapshotProjectionPort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class UelTranslatorTest {
    /** 拒收臂逐项校验异常文案中的原因 + 源条件回显，避免只断言异常类型 */
    private fun assertRejected(
        source: String,
        vararg reasons: String,
    ) {
        val ex = assertFailsWith<IllegalConditionException> { UelTranslator.translate(source) }
        reasons.forEach { assertTrue(ex.message.orEmpty().contains(it), "实际：${ex.message}") }
        assertTrue(ex.message.orEmpty().contains(source), "异常须回显源条件：$source")
    }

    @Test
    fun `比较子集直译`() {
        assertEquals("a == true", UelTranslator.translate("\${a == true}"))
        assertEquals("a != b", UelTranslator.translate("\${a ne b}"))
        assertEquals("n < 1", UelTranslator.translate("\${n lt 1}"))
        assertEquals("n > 1", UelTranslator.translate("\${n gt 1}"))
        assertEquals("n >= 1", UelTranslator.translate("\${n ge 1}"))
        assertEquals("n <= 1", UelTranslator.translate("\${n le 1}"))
        assertEquals("a && b", UelTranslator.translate("\${a and b}"))
        assertEquals("a || b", UelTranslator.translate("\${a or b}"))
        assertEquals("! a", UelTranslator.translate("\${not a}"))
        assertEquals("a / b", UelTranslator.translate("\${a div b}"))
        assertEquals("a % b", UelTranslator.translate("\${a mod b}"))
    }

    @Test
    fun `关键字词边界不误伤变量名`() {
        assertEquals("modCount == 1", UelTranslator.translate("\${modCount == 1}"))
    }

    @Test
    fun `非包裹形态拒收`() {
        assertRejected("a == true", "包裹形态")
    }

    @Test
    fun `空条件体拒收`() {
        assertRejected("\${ }", "条件体为空")
    }

    @Test
    fun `嵌套插值拒收`() {
        assertRejected("\${a == \${b}}", "嵌套插值")
    }

    @Test
    fun `裸右花括号拒收`() {
        assertRejected("\${a == }x}", "嵌套插值")
    }

    @Test
    fun `超子集运算符拒收`() {
        listOf("empty", "instanceof", "matches", "contains").forEach { op ->
            assertRejected("\${a $op b}", "T0 UEL 子集不含该运算符")
        }
    }

    @Test
    fun `非法字符集拒收`() {
        assertRejected("\${call(a)}", "条件语法超出 T0 UEL 比较子集")
    }
}

class ProjectionBuilderTest {
    private fun builder(
        aggregate: ExecutionAggregate,
        actor: String? = "alice",
        port: SnapshotProjectionPort = TEST_SNAPSHOT_PORT,
    ): ProjectionBuilder = ProjectionBuilder("BK-1", "proc", actor, FIXED_CLOCK, port, aggregate)

    @Test
    fun `env 段携 actor 节点键与业务键`() {
        val projection = builder(ExecutionAggregate(null, rowIdSeq())).projectionFor("t1")
        assertTrue(projection.toString().contains("t1"))
        assertTrue(projection.toString().contains("alice"))
        assertTrue(projection.toString().contains("BK-1"))
    }

    @Test
    fun `actor 缺省不进 env`() {
        val projection = builder(ExecutionAggregate(null, rowIdSeq()), actor = null).projectionFor("t1")
        assertFalse(projection.toString().contains("alice"))
    }

    @Test
    fun `无快照 form 段为空对象`() {
        val projection =
            builder(ExecutionAggregate(null, rowIdSeq()), port = SnapshotProjectionPort { null }).projectionFor("t1")
        assertFalse(projection.toString().contains("fieldA"))
    }

    @Test
    fun `MI 父行进 task 段计数与票签`() {
        val aggregate = ExecutionAggregate(null, rowIdSeq())
        val root = aggregate.newRootExecution("BK-1", "alice", "mi", TEST_NOW)
        val parent = aggregate.newActivityInst(root, "mi", TEST_NOW)
        parent.miRole = MiRole.PARENT
        parent.miTotal = 3
        parent.miActive = 2
        parent.miCompleted = 1
        parent.miReject = 1
        val child = aggregate.newActivityInst(root, "mi", TEST_NOW)
        child.parentInstId = parent.id
        child.miRole = MiRole.CHILD
        child.miIndex = 0
        val task = aggregate.newTask(child, "会签", listOf("alice"), miInstId = parent.id)
        task.vote = Vote.APPROVE
        val projection = builder(aggregate).projectionFor("mi")
        assertTrue(projection.toString().contains("total"))
        assertTrue(projection.toString().contains("APPROVE"))
    }

    @Test
    fun `非 MI 节点 task 段仅票签`() {
        val aggregate = ExecutionAggregate(null, rowIdSeq())
        val root = aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
        val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
        aggregate.newTask(inst, "t1", listOf("alice"))
        val projection = builder(aggregate).projectionFor("t1")
        assertFalse(projection.toString().contains("total"))
    }

    @Test
    fun `同节点投影缓存单例`() {
        val b = builder(ExecutionAggregate(null, rowIdSeq()))
        assertSame(b.projectionFor("t1"), b.projectionFor("t1"))
        assertNotEquals(b.projectionFor("t1"), b.projectionFor("t2"))
    }
}

class ExecutionAggregateTest {
    private fun newAggregate(): ExecutionAggregate = ExecutionAggregate(null, rowIdSeq())

    @Test
    fun `根执行与子执行创建`() {
        val aggregate = newAggregate()
        val root = aggregate.newRootExecution("BK-1", "alice", "start", TEST_NOW)
        val child = aggregate.newChildExecution(root, ScopeType.PROCESS, "a", TEST_NOW)
        assertEquals("BK-1", root.instanceId)
        assertEquals("BK-1", child.instanceId)
        assertEquals(root.id, child.parentExecutionId)
        assertEquals("BK-1", aggregate.businessKey())
        assertTrue(root.isRoot)
        assertFalse(child.isRoot)
    }

    @Test
    fun `空聚合 rootOrNull 为空`() {
        assertNull(newAggregate().rootOrNull())
        val rootEx = assertFailsWith<IllegalArgumentException> { newAggregate().root() }
        assertTrue(rootEx.message.orEmpty().contains("根执行"), "实际：${rootEx.message}")
        val bkEx = assertFailsWith<IllegalArgumentException> { newAggregate().businessKey() }
        assertTrue(bkEx.message.orEmpty().contains("根执行"), "businessKey 走 root 同一防御：${bkEx.message}")
    }

    @Test
    fun `作业三型创建挂实例标识`() {
        val aggregate = newAggregate()
        aggregate.newRootExecution("BK-1", "alice", "start", TEST_NOW)
        val boundary = aggregate.newBoundaryJob("bd", "t1", TEST_NOW, 9L, true)
        val timer = aggregate.newIntermediateJob("wait", TEST_NOW)
        val timeout =
            aggregate.newTimeoutActionJob(
                "t1",
                "t1",
                TEST_NOW,
                9L,
                dev.yidafu.kortex.flow.core.kernel
                    .TimeoutJobPayload("REMIND", 9L, "t1"),
            )
        assertEquals("BK-1", boundary.instanceId)
        assertEquals(dev.yidafu.kortex.flow.core.kernel.JobType.TIMER, boundary.type)
        assertEquals(dev.yidafu.kortex.flow.core.kernel.JobType.TIMER, timer.type)
        assertEquals(dev.yidafu.kortex.flow.core.kernel.JobType.TIMEOUT_ACTION, timeout.type)
    }

    @Test
    fun `flush 规范序落库与 rev 同步`() {
        val store = FakeStore()
        store.seed(FakeStore.State(ir = linearIr()).also { it.executions[1001] = seedExecution(1001, "BK-1", "t1") })
        val aggregate = ExecutionAggregate(store.loadInstance("BK-1"), rowIdSeq())
        val root = aggregate.root()
        root.activityId = "end"
        aggregate.markDirty(root)
        val inst = aggregate.newActivityInst(root, "end", TEST_NOW)
        aggregate.completeActivityInst(inst, TEST_NOW)
        aggregate.flush(store)
        val applied = store.appliedChanges.single()
        assertTrue(applied.updateExecutions.isNotEmpty())
        assertTrue(applied.hiActivities.isNotEmpty())
        assertEquals(1L, aggregate.executions.getValue(root.id).rev)
    }

    @Test
    fun `空变更不触 store`() {
        val store = FakeStore()
        ExecutionAggregate(null, rowIdSeq()).flush(store)
        assertTrue(store.appliedChanges.isEmpty())
    }

    @Test
    fun `取消活动实例连带任务并同步历史`() {
        val aggregate = newAggregate()
        val root = aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
        val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
        val task = aggregate.newTask(inst, "t1", listOf("alice"))
        val cancelled = aggregate.cancelActivityInst(inst, dev.yidafu.kortex.flow.core.kernel.TaskState.CANCELLED_BY_SKIP, TEST_NOW)
        assertEquals(listOf(task.id), cancelled.map { it.id })
        assertEquals(dev.yidafu.kortex.flow.core.kernel.TaskState.CANCELLED_BY_SKIP, task.state)
        assertEquals(dev.yidafu.kortex.flow.core.kernel.ActivityInstState.CANCELLED_BY_SKIP, inst.state)
        assertEquals(1, aggregate.hiActivities.size)
        assertEquals(1, aggregate.hiTasks.size)
    }

    @Test
    fun `completeTask 落 vote 与历史`() {
        val aggregate = newAggregate()
        val root = aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
        val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
        val task = aggregate.newTask(inst, "t1", listOf("alice"))
        aggregate.completeTask(task, Vote.APPROVE, "ok", TEST_NOW)
        assertEquals(dev.yidafu.kortex.flow.core.kernel.TaskState.COMPLETED, task.state)
        assertEquals(Vote.APPROVE, task.vote)
        assertEquals(1, aggregate.hiTasks.size)
    }

    @Test
    fun `doneJob 单次语义与作业历史`() {
        val aggregate = newAggregate()
        aggregate.newRootExecution("BK-1", "alice", "start", TEST_NOW)
        val job = aggregate.newIntermediateJob("wait", TEST_NOW)
        aggregate.doneJob(job, "FIRED", TEST_NOW)
        assertEquals(dev.yidafu.kortex.flow.core.kernel.JobState.DONE, job.state)
        assertEquals(1, aggregate.hiJobs.size)
    }

    @Test
    fun `endExecution 终值`() {
        val aggregate = newAggregate()
        val root = aggregate.newRootExecution("BK-1", "alice", "end", TEST_NOW)
        aggregate.endExecution(root, dev.yidafu.kortex.flow.core.kernel.ExecutionState.COMPLETED, TEST_NOW)
        assertEquals(dev.yidafu.kortex.flow.core.kernel.ExecutionState.COMPLETED, root.state)
        assertNull(root.activityId)
        assertFalse(root.isActive)
    }

    @Test
    fun `join 记账行查询`() {
        val aggregate = newAggregate()
        val root = aggregate.newRootExecution("BK-1", "alice", "join", TEST_NOW)
        assertNull(aggregate.activeJoinRecord("join"))
        val record = aggregate.newActivityInst(root, "join", TEST_NOW)
        record.forkBase = 2
        assertEquals(record.id, aggregate.activeJoinRecord("join")!!.id)
    }

    @Test
    fun `按节点查询执行与任务`() {
        val aggregate = newAggregate()
        val root = aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
        val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
        val task = aggregate.newTask(inst, "t1", listOf("alice"))
        assertEquals(listOf(root.id), aggregate.runningExecutionsAt("t1").map { it.id })
        assertEquals(1, aggregate.instsOfNode("t1").size)
        assertEquals(task.id, aggregate.tasksOfInst(inst.id).single().id)
        assertEquals(task.id, aggregate.activeTasksOfNode("t1").single().id)
        task.state = dev.yidafu.kortex.flow.core.kernel.TaskState.COMPLETED
        assertTrue(aggregate.activeTasksOfNode("t1").isEmpty())
    }

    @Test
    fun `挂接作业查询过滤终态`() {
        val aggregate = newAggregate()
        aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
        val job = aggregate.newBoundaryJob("bd", "t1", TEST_NOW, null, true)
        assertEquals(listOf(job.id), aggregate.activeJobsAttachedTo("t1").map { it.id })
        aggregate.doneJob(job, "FIRED", TEST_NOW)
        assertTrue(aggregate.activeJobsAttachedTo("t1").isEmpty())
    }

    @Test
    fun `已经过节点集含历史与在途`() {
        val aggregate = newAggregate()
        val root = aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
        val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
        aggregate.newTask(inst, "t1", listOf("alice"))
        aggregate.hiActivities.add(HiActivityRow("BK-1", "start", root.id, TEST_NOW, TEST_NOW, null))
        assertEquals(setOf("start", "t1"), aggregate.passedNodeKeys())
    }

    @Test
    fun `执行子树按 parent 链回放`() {
        val aggregate = newAggregate()
        val root = aggregate.newRootExecution("BK-1", "alice", "fork", TEST_NOW)
        val child = aggregate.newChildExecution(root, ScopeType.PROCESS, "a", TEST_NOW)
        val grandchild = aggregate.newChildExecution(child, ScopeType.PROCESS, "a2", TEST_NOW)
        assertEquals(setOf(root.id, child.id, grandchild.id), aggregate.executionsInSubtree(root.id).map { it.id }.toSet())
    }

    @Test
    fun `作用域活跃全集过滤终态`() {
        val aggregate = newAggregate()
        val root = aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
        val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
        val task = aggregate.newTask(inst, "t1", listOf("alice"))
        val job = aggregate.newBoundaryJob("bd", "t1", TEST_NOW, null, true)
        assertEquals(1, aggregate.activeInScope(root.id).activityInsts.size)
        assertEquals(1, aggregate.activeInScope(root.id).tasks.size)
        assertEquals(1, aggregate.activeInScope(root.id).jobs.size)
        assertEquals(1, aggregate.activeInScope(root.id).executions.size)
        aggregate.doneJob(job, "FIRED", TEST_NOW)
        assertTrue(aggregate.activeInScope(root.id).jobs.isEmpty())
        task.state = dev.yidafu.kortex.flow.core.kernel.TaskState.COMPLETED
        assertTrue(aggregate.activeInScope(root.id).tasks.isEmpty())
    }
}

class ChangeSetTest {
    @Test
    fun `ordered 按表内 id 升序`() {
        val a = seedExecution(2, "BK-1", "t1")
        val b = seedExecution(1, "BK-2", "t1")
        val ordered = AggregateChangeSet(insertExecutions = listOf(a, b), updateExecutions = listOf(b.copy(), a.copy())).ordered()
        assertEquals(listOf(1L, 2L), ordered.insertExecutions.map { it.id })
        assertEquals(listOf(1L, 2L), ordered.updateExecutions.map { it.id })
    }

    @Test
    fun `空判定`() {
        assertTrue(AggregateChangeSet().isEmpty)
        assertFalse(AggregateChangeSet(insertExecutions = listOf(seedExecution(1, "BK-1", "t1"))).isEmpty)
    }

    @Test
    fun `冲突异常可抛`() {
        assertEquals("x", OptimisticConflictException("x").message)
    }

    @Test
    fun `快照 root 必为根`() {
        val store = FakeStore()
        store.seed(FakeStore.State(ir = linearIr()).also { it.executions[1] = seedExecution(1, "BK-1", "t1") })
        assertEquals(1L, store.loadInstance("BK-1")!!.root().id)
    }
}

private fun rowIdSeq(): RowIdSequence = TestRowIds()
