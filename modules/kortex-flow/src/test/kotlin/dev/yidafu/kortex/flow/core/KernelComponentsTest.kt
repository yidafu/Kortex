package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.TimeoutJobPayload
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.HiActivityRow
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeType
import dev.yidafu.kortex.flow.core.kernel.eval.IllegalConditionException
import dev.yidafu.kortex.flow.core.kernel.eval.ProjectionBuilder
import dev.yidafu.kortex.flow.core.kernel.eval.UelTranslator
import dev.yidafu.kortex.flow.core.kernel.ports.RowIdSequence
import dev.yidafu.kortex.flow.core.kernel.ports.SnapshotProjectionPort
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeSameInstanceAs

class UelTranslatorTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("比较子集直译") {
            UelTranslator.translate("\${a == true}") shouldBe "a == true"
            UelTranslator.translate("\${a ne b}") shouldBe "a != b"
            UelTranslator.translate("\${n lt 1}") shouldBe "n < 1"
            UelTranslator.translate("\${n gt 1}") shouldBe "n > 1"
            UelTranslator.translate("\${n ge 1}") shouldBe "n >= 1"
            UelTranslator.translate("\${n le 1}") shouldBe "n <= 1"
            UelTranslator.translate("\${a and b}") shouldBe "a && b"
            UelTranslator.translate("\${a or b}") shouldBe "a || b"
            UelTranslator.translate("\${not a}") shouldBe "! a"
            UelTranslator.translate("\${a div b}") shouldBe "a / b"
            UelTranslator.translate("\${a mod b}") shouldBe "a % b"
        }

        test("关键字词边界不误伤变量名") {
            UelTranslator.translate("\${modCount == 1}") shouldBe "modCount == 1"
        }

        test("非包裹形态拒收") {
            assertRejected("a == true", "包裹形态")
        }

        test("空条件体拒收") {
            assertRejected("\${ }", "条件体为空")
        }

        test("嵌套插值拒收") {
            assertRejected("\${a == \${b}}", "嵌套插值")
        }

        test("裸右花括号拒收") {
            assertRejected("\${a == }x}", "嵌套插值")
        }

        test("超子集运算符拒收") {
            listOf("empty", "instanceof", "matches", "contains").forEach { op ->
                assertRejected("\${a $op b}", "T0 UEL 子集不含该运算符")
            }
        }

        test("非法字符集拒收") {
            assertRejected("\${call(a)}", "条件语法超出 T0 UEL 比较子集")
        }
    })

/** 拒收臂逐项校验异常文案中的原因 + 源条件回显，避免只断言异常类型 */
private fun assertRejected(
    source: String,
    vararg reasons: String,
) {
    val ex = shouldThrow<IllegalConditionException> { UelTranslator.translate(source) }
    reasons.forEach {
        withClue("实际：${ex.message}") {
            ex.message
                .orEmpty()
                .contains(it)
                .shouldBeTrue()
        }
    }
    withClue("异常须回显源条件：$source") {
        ex.message
            .orEmpty()
            .contains(source)
            .shouldBeTrue()
    }
}

class ProjectionBuilderTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("env 段携 actor 节点键与业务键") {
            val projection = builder(ExecutionAggregate(null, rowIdSeq())).projectionFor("t1")
            // 断言锁定 env 段自身：整投影 toString 会被 form 段串扰（TEST_SNAPSHOT_PORT 在 form 段
            // 亦写 businessKey 键——FlowFixtures.kt:67-77），原写法 contains("BK-1") 可在 env 缺席时仍绿。
            // envSection 五键单源 = actor / now / businessKey / nodeKey / defKey（ProjectionBuilder.kt:65-72）。
            val env = projection["env"].toString()
            env.contains("\"actor\":\"alice\"").shouldBeTrue()
            env.contains("\"now\":\"$TEST_NOW\"").shouldBeTrue()
            env.contains("\"businessKey\":\"BK-1\"").shouldBeTrue()
            env.contains("\"nodeKey\":\"t1\"").shouldBeTrue()
            env.contains("\"defKey\":\"proc\"").shouldBeTrue()
        }

        test("actor 缺省不进 env") {
            val projection = builder(ExecutionAggregate(null, rowIdSeq()), actor = null).projectionFor("t1")
            projection.toString().contains("alice").shouldBeFalse()
        }

        test("无快照 form 段为空对象") {
            val projection =
                builder(ExecutionAggregate(null, rowIdSeq()), port = SnapshotProjectionPort { null }).projectionFor("t1")
            projection.toString().contains("fieldA").shouldBeFalse()
        }

        test("MI 父行进 task 段计数与票签") {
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
            // 原写法只在整个投影 toString 上 contains("total") / contains("APPROVE")——键名与 Vote 常量名
            // 恒在串里，计数值从未被观察（写 0 也绿）。锁定 task 段并带上值：
            // 计数四列逐键直取 MI 父行（ProjectionBuilder.kt:45-50），票面 = 子任务 vote（:51-62）。
            val taskSeg = projection["task"].toString()
            taskSeg.contains("\"total\":3").shouldBeTrue()
            taskSeg.contains("\"active\":2").shouldBeTrue()
            taskSeg.contains("\"completed\":1").shouldBeTrue()
            taskSeg.contains("\"rejected\":1").shouldBeTrue()
            taskSeg.contains("\"votes\":[\"APPROVE\"]").shouldBeTrue()
        }

        test("非 MI 节点 task 段仅票签") {
            val aggregate = ExecutionAggregate(null, rowIdSeq())
            val root = aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
            val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
            aggregate.newTask(inst, "t1", listOf("alice"))
            val projection = builder(aggregate).projectionFor("t1")
            projection.toString().contains("total").shouldBeFalse()
        }

        test("同节点投影缓存单例") {
            val b = builder(ExecutionAggregate(null, rowIdSeq()))
            b.projectionFor("t1") shouldBeSameInstanceAs b.projectionFor("t1")
            b.projectionFor("t2") shouldNotBe b.projectionFor("t1")
        }
    })

private fun builder(
    aggregate: ExecutionAggregate,
    actor: String? = "alice",
    port: SnapshotProjectionPort = TEST_SNAPSHOT_PORT,
): ProjectionBuilder = ProjectionBuilder("BK-1", "proc", actor, FIXED_CLOCK, port, aggregate)

class ExecutionAggregateTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("根执行与子执行创建") {
            val aggregate = newAggregate()
            val root = aggregate.newRootExecution("BK-1", "alice", "start", TEST_NOW)
            val child = aggregate.newChildExecution(root, ScopeType.PROCESS, "a", TEST_NOW)
            root.instanceId shouldBe "BK-1"
            child.instanceId shouldBe "BK-1"
            child.parentExecutionId shouldBe root.id
            aggregate.businessKey() shouldBe "BK-1"
            root.isRoot.shouldBeTrue()
            child.isRoot.shouldBeFalse()
        }

        test("空聚合 rootOrNull 为空") {
            newAggregate().rootOrNull().shouldBeNull()
            val rootEx = shouldThrow<IllegalArgumentException> { newAggregate().root() }
            withClue("实际：${rootEx.message}") {
                rootEx.message
                    .orEmpty()
                    .contains("根执行")
                    .shouldBeTrue()
            }
            val bkEx = shouldThrow<IllegalArgumentException> { newAggregate().businessKey() }
            withClue("businessKey 走 root 同一防御：${bkEx.message}") {
                bkEx.message
                    .orEmpty()
                    .contains("根执行")
                    .shouldBeTrue()
            }
        }

        test("作业三型创建挂实例标识") {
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
                    TimeoutJobPayload("REMIND", 9L, "t1"),
                )
            boundary.instanceId shouldBe "BK-1"
            boundary.type shouldBe JobType.TIMER
            timer.type shouldBe JobType.TIMER
            timeout.type shouldBe JobType.TIMEOUT_ACTION
        }

        test("flush 规范序落库与 rev 同步") {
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
            // 精确面（原两条 isNotEmpty 宽松钉）：种子仅一执行行 ⇒ 脏集只能是它；活动实例新建即完成
            // ⇒ 历史单记一行且落的是收尾活动键。
            withClue("唯一脏执行行须随 flush 落库") { (applied.updateExecutions.map { it.id }) shouldBe listOf(1001L) }
            withClue("新建即完成的活动实例须单记历史（不与瞬态面双记）") { applied.hiActivities.size shouldBe 1 }
            applied.hiActivities.single().activityId shouldBe "end"
            aggregate.executions.getValue(root.id).rev shouldBe 1L
        }

        test("空变更不触 store") {
            val store = FakeStore()
            ExecutionAggregate(null, rowIdSeq()).flush(store)
            store.appliedChanges.isEmpty().shouldBeTrue()
        }

        test("取消活动实例连带任务并同步历史") {
            val aggregate = newAggregate()
            val root = aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
            val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
            val task = aggregate.newTask(inst, "t1", listOf("alice"))
            val cancelled = aggregate.cancelActivityInst(inst, TaskState.CANCELLED_BY_SKIP, TEST_NOW)
            (cancelled.map { it.id }) shouldBe listOf(task.id)
            task.state shouldBe TaskState.CANCELLED_BY_SKIP
            inst.state shouldBe ActivityInstState.CANCELLED_BY_SKIP
            aggregate.hiActivities.size shouldBe 1
            aggregate.hiTasks.size shouldBe 1
        }

        test("completeTask 落 vote 与历史") {
            val aggregate = newAggregate()
            val root = aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
            val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
            val task = aggregate.newTask(inst, "t1", listOf("alice"))
            aggregate.completeTask(task, Vote.APPROVE, "ok", TEST_NOW)
            task.state shouldBe TaskState.COMPLETED
            task.vote shouldBe Vote.APPROVE
            aggregate.hiTasks.size shouldBe 1
        }

        test("doneJob 单次语义与作业历史") {
            val aggregate = newAggregate()
            aggregate.newRootExecution("BK-1", "alice", "start", TEST_NOW)
            val job = aggregate.newIntermediateJob("wait", TEST_NOW)
            aggregate.doneJob(job, "FIRED", TEST_NOW)
            job.state shouldBe JobState.DONE
            aggregate.hiJobs.size shouldBe 1
        }

        test("endExecution 终值") {
            val aggregate = newAggregate()
            val root = aggregate.newRootExecution("BK-1", "alice", "end", TEST_NOW)
            aggregate.endExecution(root, ExecutionState.COMPLETED, TEST_NOW)
            root.state shouldBe ExecutionState.COMPLETED
            root.activityId.shouldBeNull()
            root.isActive.shouldBeFalse()
        }

        test("join 记账行查询") {
            val aggregate = newAggregate()
            val root = aggregate.newRootExecution("BK-1", "alice", "join", TEST_NOW)
            aggregate.activeJoinRecord("join").shouldBeNull()
            val record = aggregate.newActivityInst(root, "join", TEST_NOW)
            record.forkBase = 2
            (aggregate.activeJoinRecord("join")!!.id) shouldBe record.id
        }

        test("按节点查询执行与任务") {
            val aggregate = newAggregate()
            val root = aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
            val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
            val task = aggregate.newTask(inst, "t1", listOf("alice"))
            (aggregate.runningExecutionsAt("t1").map { it.id }) shouldBe listOf(root.id)
            aggregate.instsOfNode("t1").size shouldBe 1
            aggregate.tasksOfInst(inst.id).single().id shouldBe task.id
            aggregate.activeTasksOfNode("t1").single().id shouldBe task.id
            task.state = TaskState.COMPLETED
            aggregate.activeTasksOfNode("t1").isEmpty().shouldBeTrue()
        }

        test("挂接作业查询过滤终态") {
            val aggregate = newAggregate()
            aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
            val job = aggregate.newBoundaryJob("bd", "t1", TEST_NOW, null, true)
            (aggregate.activeJobsAttachedTo("t1").map { it.id }) shouldBe listOf(job.id)
            aggregate.doneJob(job, "FIRED", TEST_NOW)
            aggregate.activeJobsAttachedTo("t1").isEmpty().shouldBeTrue()
        }

        test("已经过节点集含历史与在途") {
            val aggregate = newAggregate()
            val root = aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
            val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
            aggregate.newTask(inst, "t1", listOf("alice"))
            aggregate.hiActivities.add(HiActivityRow("BK-1", "start", root.id, TEST_NOW, TEST_NOW, null))
            aggregate.passedNodeKeys() shouldBe setOf("start", "t1")
        }

        test("执行子树按 parent 链回放") {
            val aggregate = newAggregate()
            val root = aggregate.newRootExecution("BK-1", "alice", "fork", TEST_NOW)
            val child = aggregate.newChildExecution(root, ScopeType.PROCESS, "a", TEST_NOW)
            val grandchild = aggregate.newChildExecution(child, ScopeType.PROCESS, "a2", TEST_NOW)
            (aggregate.executionsInSubtree(root.id).map { it.id }.toSet()) shouldBe setOf(root.id, child.id, grandchild.id)
        }

        test("作用域活跃全集过滤终态") {
            val aggregate = newAggregate()
            val root = aggregate.newRootExecution("BK-1", "alice", "t1", TEST_NOW)
            val inst = aggregate.newActivityInst(root, "t1", TEST_NOW)
            val task = aggregate.newTask(inst, "t1", listOf("alice"))
            val job = aggregate.newBoundaryJob("bd", "t1", TEST_NOW, null, true)
            aggregate.activeInScope(root.id).activityInsts.size shouldBe 1
            aggregate.activeInScope(root.id).tasks.size shouldBe 1
            aggregate.activeInScope(root.id).jobs.size shouldBe 1
            aggregate.activeInScope(root.id).executions.size shouldBe 1
            aggregate.doneJob(job, "FIRED", TEST_NOW)
            aggregate
                .activeInScope(root.id)
                .jobs
                .isEmpty()
                .shouldBeTrue()
            task.state = TaskState.COMPLETED
            aggregate
                .activeInScope(root.id)
                .tasks
                .isEmpty()
                .shouldBeTrue()
        }
    })

private fun newAggregate(): ExecutionAggregate = ExecutionAggregate(null, rowIdSeq())

class ChangeSetTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("ordered 按表内 id 升序") {
            val a = seedExecution(2, "BK-1", "t1")
            val b = seedExecution(1, "BK-2", "t1")
            val ordered = AggregateChangeSet(insertExecutions = listOf(a, b), updateExecutions = listOf(b.copy(), a.copy())).ordered()
            (ordered.insertExecutions.map { it.id }) shouldBe listOf(1L, 2L)
            (ordered.updateExecutions.map { it.id }) shouldBe listOf(1L, 2L)
        }

        test("空判定") {
            AggregateChangeSet().isEmpty.shouldBeTrue()
            AggregateChangeSet(insertExecutions = listOf(seedExecution(1, "BK-1", "t1"))).isEmpty.shouldBeFalse()
        }

        test("快照 root 必为根") {
            val store = FakeStore()
            // 原 seed 只有唯一根行：first { it.isRoot } 与 first() 同值 = 恒等自证。
            // 现把非根子行放载入首位——root() = executions.first { it.isRoot }（ExecutionStore.kt:47），
            // isRoot 判据 = parentExecutionId == null（ExecutionRows.kt:58）；按载入首位取即得 2L 即红。
            val seeded = FakeStore.State(ir = linearIr())
            seeded.executions[2] = seedExecution(2, "BK-1", "t1", parentExecutionId = 1)
            seeded.executions[1] = seedExecution(1, "BK-1", "t1")
            store.seed(seeded)
            val snapshot = store.loadInstance("BK-1")!!
            withClue("前提：载入首位是非根子行") { snapshot.executions.first().id shouldBe 2L }
            snapshot.root().id shouldBe 1L
        }
    })

private fun rowIdSeq(): RowIdSequence = TestRowIds()
