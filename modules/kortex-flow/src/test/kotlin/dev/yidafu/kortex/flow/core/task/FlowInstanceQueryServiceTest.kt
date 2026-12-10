package dev.yidafu.kortex.flow.core.task

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.Harness
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.engine.HiActivityRow
import dev.yidafu.kortex.flow.core.kernel.engine.HiTaskRow
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceSnapshot
import dev.yidafu.kortex.flow.core.twoTaskIr
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.datetime.Instant

/**
 * 实例读面的投影语义（实例视图 + 轨迹合流）。
 *
 * `view()` 端到端要读定义版本行（真库面由 FlowTaskFacadeIT 钉），本 spec 打的是两个纯投影：
 * 快照 → 视图、快照 → 轨迹——投影里每一条兜底臂都有真数据打进去，不靠「调用不炸」。
 */
class FlowInstanceQueryServiceTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun at(text: String): Instant = Instant.parse(text)

        fun startedHarness(): Harness =
            Harness(twoTaskIr()).apply {
                start()
            }

        /** di 原文读取吃数据库，纯投影用例只装配到「不会被打到」为止 */
        fun service(harness: Harness): FlowInstanceQueryService =
            FlowInstanceQueryService(harness.store, ProcessDefinitionRepository(), harness.deps.tx)

        fun hiActivity(
            activityId: String,
            completedAt: Instant,
            finalState: ActivityInstState?,
        ): HiActivityRow = HiActivityRow("I-BK-1", activityId, 1, completedAt, completedAt, finalState)

        fun hiTask(
            nodeKey: String,
            taskId: Long,
            assignee: String?,
            vote: Vote?,
            comment: String?,
            completedAt: Instant,
        ): HiTaskRow = HiTaskRow("I-BK-1", nodeKey, taskId, assignee, vote, comment, completedAt)

        test("实例视图 = 根执行 + 活动实例投影；词表名原样出数，di 原文随视图透传") {
            val h = startedHarness()
            val snap = requireNotNull(h.store.loadInstance("BK-1"))

            val view = service(h).project("BK-1", snap, "<bpmn />")

            view.businessKey shouldBe "BK-1"
            view.defKey shouldBe "proc"
            view.state shouldBe "RUNNING"
            view.instanceId shouldBe snap.root().instanceId
            view.initiator shouldBe snap.root().startedBy
            view.endedAt shouldBe null
            view.diXml shouldBe "<bpmn />"
            view.activities.isEmpty() shouldBe false
            // 词表名原样出数：视图状态集 = 快照活动实例状态集（窄化留给协议层）
            view.activities.map { it.state } shouldBe snap.activityInsts.map { it.state.name }
        }

        test("mi 三列窄化：miTotal = 0 = 无多实例语义 ⇒ 三列整体不出数；有 MI 时按真值出") {
            val h = startedHarness()
            val snap = requireNotNull(h.store.loadInstance("BK-1"))
            val svc = service(h)

            svc.project("BK-1", snap, null).activities.forEach {
                it.miTotal shouldBe null
                it.miActive shouldBe null
                it.miCompleted shouldBe null
            }

            val miSnapshot = snap.copy(activityInsts = snap.activityInsts.map { it.copy(miTotal = 3, miActive = 1, miCompleted = 2) })
            val miView = svc.project("BK-1", miSnapshot, null)

            miView.activities.forEach {
                it.miTotal shouldBe 3
                it.miActive shouldBe 1
                it.miCompleted shouldBe 2
            }

            // MI 语义成立时三列同进退：计数为 0 也照出 0（折成 null 会被读成「无多实例」，与 miTotal 自相矛盾）
            val zeroCounters = snap.copy(activityInsts = snap.activityInsts.map { it.copy(miTotal = 2, miActive = 0, miCompleted = 0) })
            svc.project("BK-1", zeroCounters, null).activities.forEach {
                it.miTotal shouldBe 2
                it.miActive shouldBe 0
                it.miCompleted shouldBe 0
            }
        }

        test("IR 里查不到的活动实例：活动名出 null，其余列照出（IR 改版后的存量实例不炸）") {
            val h = startedHarness()
            val snap = requireNotNull(h.store.loadInstance("BK-1"))
            val ghost = snap.copy(activityInsts = snap.activityInsts.map { it.copy(activityId = "ghost-node") })

            val view = service(h).project("BK-1", ghost, null)

            view.activities.forEach {
                it.activityId shouldBe "ghost-node"
                it.activityName shouldBe null
            }
            view.activities.size shouldBe snap.activityInsts.size
        }

        test("活动负责人取自同实例任务行：投影逐活动对齐任务行，认领后出经办人") {
            val h = startedHarness()
            val svc = service(h)
            val before = requireNotNull(h.store.loadInstance("BK-1"))
            val assigneeByInst = before.tasks.associate { it.activityInstId to it.assignee }
            svc.project("BK-1", before, null).activities.map { it.assignee } shouldBe
                before.activityInsts.map { assigneeByInst[it.id] }

            h.dispatcher.dispatch(FlowCommand.Claim(taskId = h.store.singleTask("BK-1").id, actor = "alice"))

            val after = requireNotNull(h.store.loadInstance("BK-1"))
            after.tasks.single().assignee shouldBe "alice"
            svc.project("BK-1", after, null).activities.any { it.assignee == "alice" } shouldBe true
        }

        test("实例不存在 = 40413，不返回空视图") {
            val error = shouldThrow<KortexException> { service(startedHarness()).view("BK-NOPE") }

            error.errorCode.code shouldBe 40413
        }

        test("轨迹三族合流按时刻升序、同时刻保持合流序，序号在重排后连续") {
            val h = startedHarness()
            val snap = requireNotNull(h.store.loadInstance("BK-1"))
            val merged =
                snap.copy(
                    hiActivities =
                        listOf(
                            hiActivity("approve", at("2026-03-01T00:00:00Z"), ActivityInstState.COMPLETED),
                            hiActivity("start", at("2026-03-02T00:00:00Z"), null),
                        ),
                    hiTasks = listOf(hiTask("approve", 77, "bob", Vote.APPROVE, "同意", at("2026-03-01T00:00:00Z"))),
                )

            val view = service(h).projectTimeline(merged, null, 1, 20)

            view.total shouldBe 4
            view.rows.map { it.entryType to it.nodeKey } shouldContainExactly
                listOf(
                    // 首行 = 在办任务（节点 t1，发起时刻 2026-01-01 最早）
                    TimelineEntryKind.TASK to "t1",
                    TimelineEntryKind.ACTIVITY to "approve",
                    TimelineEntryKind.TASK to "approve",
                    TimelineEntryKind.ACTIVITY to "start",
                )
            view.rows.map { it.seq } shouldContainExactly listOf(1L, 2L, 3L, 4L)
            view.rows.last().state shouldBe null
            view.rows[2].let {
                it.actor shouldBe "bob"
                it.vote shouldBe "APPROVE"
                it.comment shouldBe "同意"
                it.state shouldBe "COMPLETED"
            }
        }

        test("entryType 过滤发生在重排序号之前：过滤后的序号从 1 重排；越表词表值 = 空集") {
            val h = startedHarness()
            val snap = requireNotNull(h.store.loadInstance("BK-1"))
            val merged: InstanceSnapshot =
                snap.copy(
                    hiActivities = listOf(hiActivity("start", at("2026-03-02T00:00:00Z"), ActivityInstState.COMPLETED)),
                    hiTasks = listOf(hiTask("approve", 77, "bob", null, null, at("2026-03-01T00:00:00Z"))),
                )
            val svc = service(h)

            val tasks = svc.projectTimeline(merged, "TASK", 1, 20)
            tasks.total shouldBe 2
            tasks.rows.map { it.seq } shouldContainExactly listOf(1L, 2L)
            tasks.rows.forEach { it.entryType shouldBe TimelineEntryKind.TASK }

            svc.projectTimeline(merged, "ACTIVITY", 1, 20).total shouldBe 1
            svc.projectTimeline(merged, "APPROVAL", 1, 20).let {
                it.total shouldBe 0
                it.rows shouldBe emptyList()
            }
        }

        test("在办任务时刻取所在活动实例进入时刻，取不到回落实例发起时刻（行不被吞掉）") {
            val h = startedHarness()
            val snap = requireNotNull(h.store.loadInstance("BK-1"))
            val svc = service(h)

            svc
                .projectTimeline(snap, "TASK", 1, 20)
                .rows
                .single()
                .occurredAt shouldBe snap.root().startedAt

            val orphaned = snap.copy(tasks = snap.tasks.map { it.copy(activityInstId = -999L) })
            val row = svc.projectTimeline(orphaned, "TASK", 1, 20).rows.single()
            row.occurredAt shouldBe snap.root().startedAt
            row.state shouldBe "CREATED"
        }

        test("节点名按 IR 解析：IR 里没有的活动 id 出 null，不抛") {
            val h = startedHarness()
            val snap = requireNotNull(h.store.loadInstance("BK-1"))
            val ghost = snap.copy(hiActivities = listOf(hiActivity("ghost-node", at("2026-03-01T00:00:00Z"), null)))

            val row = service(h).projectTimeline(ghost, "ACTIVITY", 1, 20).rows.single()

            row.nodeKey shouldBe "ghost-node"
            row.nodeName shouldBe null
            row.state shouldBe null
        }

        test("轨迹分页钳制与清单同口径：page 下界 1、size 1..200，且切页在过滤与重排之后") {
            val h = startedHarness()
            val snap = requireNotNull(h.store.loadInstance("BK-1"))
            val merged =
                snap.copy(
                    hiActivities =
                        listOf(
                            hiActivity("start", at("2026-03-01T00:00:00Z"), ActivityInstState.COMPLETED),
                            hiActivity("approve", at("2026-03-02T00:00:00Z"), ActivityInstState.COMPLETED),
                        ),
                )
            val svc = service(h)

            val clamped = svc.projectTimeline(merged, null, 0, 0)
            clamped.page shouldBe 1
            clamped.size shouldBe 1
            clamped.rows.size shouldBe 1
            clamped.total shouldBe 3

            val lastPage = svc.projectTimeline(merged, null, 3, 1)
            lastPage.rows.size shouldBe 1
            lastPage.rows.single().nodeKey shouldBe "approve"

            svc.projectTimeline(merged, null, 1, 100_000).size shouldBe 200
        }

        test("在办任务两态都进轨迹：认领后同一条行不换身份，只改状态与经办人") {
            val h = startedHarness()
            val svc = service(h)
            svc
                .projectTimeline(requireNotNull(h.store.loadInstance("BK-1")), "TASK", 1, 20)
                .rows
                .single()
                .state shouldBe "CREATED"

            h.dispatcher.dispatch(FlowCommand.Claim(taskId = h.store.singleTask("BK-1").id, actor = "alice"))

            val row = svc.projectTimeline(requireNotNull(h.store.loadInstance("BK-1")), "TASK", 1, 20).rows.single()
            row.state shouldBe "CLAIMED"
            row.actor shouldBe "alice"
        }

        test("历史任务指向 IR 里没有的节点：节点名出 null，其余列照出") {
            val h = startedHarness()
            val snap = requireNotNull(h.store.loadInstance("BK-1"))
            val merged = snap.copy(hiTasks = listOf(hiTask("ghost-task", 88, "bob", null, null, at("2026-03-01T00:00:00Z"))))

            val row = service(h).projectTimeline(merged, "TASK", 1, 20).rows.last()

            row.nodeKey shouldBe "ghost-task"
            row.nodeName shouldBe null
            row.state shouldBe "COMPLETED"
            row.actor shouldBe "bob"
        }

        test("已办任务不以在办身份重复出现在轨迹里：同节点只留历史行一身份") {
            val h = startedHarness()
            val taskId = h.store.singleTask("BK-1").id
            h.dispatcher.dispatch(FlowCommand.Claim(taskId = taskId, actor = "alice"))
            h.dispatcher.dispatch(FlowCommand.TaskComplete(taskId = taskId, vote = Vote.APPROVE, actor = "alice"))

            val snap = requireNotNull(h.store.loadInstance("BK-1"))
            // 前提：完成任务行仍在聚合的 tasks 里（历史行是另一族），过滤臂正是在这里起作用
            snap.tasks.any { it.state.name == "COMPLETED" } shouldBe true

            val done = service(h).projectTimeline(snap, "TASK", 1, 20).rows.filter { it.nodeKey == "t1" }

            done.map { it.state } shouldContainExactly listOf("COMPLETED")
            done.single().actor shouldBe "alice"
        }

        test("轨迹缺省参 = 第 1 页每页 20：调用方不补分页也拿到整页语义") {
            val view = service(startedHarness()).timeline("BK-1")

            view.page shouldBe 1
            view.size shouldBe 20
            view.total shouldBe 2L // 瞬态节点的 1 行活动历史 + 1 条在办任务
            view.rows.size shouldBe 2
            view.rows.last().entryType shouldBe TimelineEntryKind.TASK
        }
    })
