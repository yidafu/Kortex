package dev.yidafu.kortex.flow.core.task

import dev.yidafu.kortex.flow.core.Harness
import dev.yidafu.kortex.flow.core.twoTaskIr
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * 任务清单读面的谓词语义（读面自 web 下沉后的口径钉子）。
 *
 * 这里刻意打 `project` 这条**纯投影**路：仓只在 todo / done 入口被触达，
 * 投影本身不需要数据库，因此每个分支都能被直白地喂进去
 * （真库面由 FlowTaskFacadeIT 的 todo / done 用例钉）。
 */
class FlowTaskQueryServiceTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun utc(text: String): OffsetDateTime = OffsetDateTime.parse(text)

        fun task(
            id: Long,
            businessKey: String,
            nodeName: String? = null,
            state: String = "CLAIMED",
            createdAt: OffsetDateTime? = null,
            claimAt: OffsetDateTime? = null,
            completeAt: OffsetDateTime? = null,
        ): TaskView =
            TaskView(
                taskId = id,
                businessKey = businessKey,
                instanceId = "I-$businessKey",
                nodeKey = "approve",
                nodeName = nodeName,
                assignee = "alice",
                candidateUsers = emptyList(),
                state = state,
                vote = null,
                claimAt = claimAt,
                completeAt = completeAt,
                createdAt = createdAt,
            )

        /** 读面装配（仓在场但不被触达——投影是纯函数） */
        fun service(harness: Harness): FlowTaskQueryService =
            FlowTaskQueryService(FlowTaskQueryRepository(), harness.store, harness.deps.tx)

        /** 装一个真在途实例（BK-1 / defKey = proc），供 defKey 补列与「装载不到」两臂用 */
        fun startedHarness(): Harness =
            Harness(twoTaskIr()).apply {
                start()
            }

        test("缺省谓词 = 原序全量出数，page 与 size 回生效值") {
            val view =
                service(startedHarness()).project(
                    listOf(task(1, "BK-1"), task(2, "BK-2")),
                    TaskListQuery(),
                )

            view.rows.map { it.task.taskId } shouldContainExactly listOf(1L, 2L)
            view.page shouldBe 1
            view.size shouldBe 20
            view.total shouldBe 2
        }

        test("空清单 = total 0 + 空页，不炸") {
            val view = service(startedHarness()).project(emptyList(), TaskListQuery(page = 7, size = 50))

            view.rows shouldBe emptyList()
            view.total shouldBe 0
            view.page shouldBe 7
            view.size shouldBe 50
        }

        test("page 下界夹到 1、size 下界夹到 1：越界不再拖出负 drop 或除零") {
            val rows = listOf(task(1, "BK-1"), task(2, "BK-2"), task(3, "BK-3"))

            val view = service(startedHarness()).project(rows, TaskListQuery(page = 0, size = 0))

            view.rows.size shouldBe 1
            view.page shouldBe 1
            view.size shouldBe 1
            view.total shouldBe 3
        }

        test("size 上界夹到 200：不给无界读；越界页出空页但 total 仍报过滤后全集") {
            val rows = listOf(task(1, "BK-1"), task(2, "BK-2"), task(3, "BK-3"))
            val svc = service(startedHarness())

            val firstPage = svc.project(rows, TaskListQuery(page = 1, size = 100_000))
            firstPage.size shouldBe 200
            firstPage.page shouldBe 1
            firstPage.rows.size shouldBe 3
            firstPage.total shouldBe 3

            val beyond = svc.project(rows, TaskListQuery(page = 3, size = 100_000))
            beyond.rows shouldBe emptyList()
            beyond.total shouldBe 3
            beyond.page shouldBe 3
        }

        test("分页切在过滤之后：total 是过滤后的数，不是全量") {
            val rows = (1..5).map { task(it.toLong(), if (it % 2 == 0) "BK-HIT-$it" else "BK-MISS-$it") }

            val view = service(startedHarness()).project(rows, TaskListQuery(keyword = "hit", page = 2, size = 1))

            view.total shouldBe 2
            view.rows.size shouldBe 1
            view.rows
                .single()
                .task.businessKey shouldBe "BK-HIT-4"
        }

        test("关键字大小写不敏感，业务号与节点名两列都算；空白关键字等于不过滤") {
            val svc = service(startedHarness())
            val rows = listOf(task(1, "BK-1", nodeName = "部门审批"), task(2, "BK-2", nodeName = null))

            svc.project(rows, TaskListQuery(keyword = "bk-2")).rows.map { it.task.taskId } shouldContainExactly listOf(2L)
            svc.project(rows, TaskListQuery(keyword = "审批")).rows.map { it.task.taskId } shouldContainExactly listOf(1L)
            // nodeName 为空的行不因空串误命中（orEmpty 臂），只按业务号判定
            svc.project(rows, TaskListQuery(keyword = "未知")).rows shouldBe emptyList()
            svc.project(rows, TaskListQuery(keyword = "   ")).rows.size shouldBe 2
            svc.project(rows, TaskListQuery(keyword = null)).rows.size shouldBe 2
        }

        test("defKeys 过滤：值域内整行留下并补上 defKey，实例装载不到整行不出现") {
            val rows = listOf(task(1, "BK-1"), task(2, "BK-GONE"))

            val view = service(startedHarness()).project(rows, TaskListQuery(defKeys = listOf("proc")))

            view.rows.size shouldBe 1
            view.rows
                .single()
                .task.taskId shouldBe 1L
            view.rows.single().defKey shouldBe "proc"
            view.total shouldBe 1
        }

        test("值域全不命中时结果图退化为空 = 当前口径放行全量（已知怪癖，改语义须先动本用例）") {
            val svc = service(startedHarness())
            val rows = listOf(task(1, "BK-1"), task(2, "BK-GONE"))

            val view = svc.project(rows, TaskListQuery(defKeys = listOf("other")))

            view.rows.size shouldBe 2
            view.rows.forEach { it.defKey shouldBe null }
            view.total shouldBe 2
        }

        test("未带 defKeys 时不逐实例装载：defKey 整体不出数") {
            val view = service(startedHarness()).project(listOf(task(1, "BK-1")), TaskListQuery())

            view.rows.single().defKey shouldBe null
        }

        test("defKeys 传空集合与不传同义 = 不过滤，不是「全部滤掉」") {
            val rows = listOf(task(1, "BK-1"), task(2, "BK-GONE"))

            val view = service(startedHarness()).project(rows, TaskListQuery(defKeys = emptyList()))

            view.rows.map { it.task.taskId } shouldContainExactly listOf(1L, 2L)
            view.rows.forEach { it.defKey shouldBe null }
            view.total shouldBe 2
        }

        test("LONGEST_STAY 按停留起点升序；DEADLINE 在 flow 面降级为缺省序") {
            val svc = service(startedHarness())
            val rows =
                listOf(
                    task(1, "BK-L", createdAt = utc("2026-01-03T00:00:00Z")),
                    task(2, "BK-S", createdAt = utc("2026-01-01T00:00:00Z")),
                    task(3, "BK-M", createdAt = utc("2026-01-02T00:00:00Z")),
                )

            svc.project(rows, TaskListQuery(sort = "LONGEST_STAY")).rows.map { it.task.taskId } shouldContainExactly listOf(2L, 3L, 1L)
            svc.project(rows, TaskListQuery(sort = "DEADLINE")).rows.map { it.task.taskId } shouldContainExactly listOf(1L, 2L, 3L)
        }

        test("tab 谓词：CANDIDATE 只看待签收、CLAIMED 只看已签收、其余词表值全量") {
            val svc = service(startedHarness())
            val rows = listOf(task(1, "BK-1", state = "CREATED"), task(2, "BK-2", state = "CLAIMED"))

            svc.filteredTab("CANDIDATE", rows).map { it.taskId } shouldContainExactly listOf(1L)
            svc.filteredTab("CLAIMED", rows).map { it.taskId } shouldContainExactly listOf(2L)
            svc.filteredTab("ALL", rows).map { it.taskId } shouldContainExactly listOf(1L, 2L)
        }

        test("停留起点单源：created_at → claimAt → completeAt → 纪元零，排序键与展示值同源") {
            val epoch = OffsetDateTime.parse("1970-01-01T00:00:00Z").withOffsetSameInstant(ZoneOffset.UTC)

            stayedSinceOf(task(1, "BK", createdAt = utc("2026-02-01T00:00:00Z"), claimAt = utc("2020-01-01T00:00:00Z"))) shouldBe
                utc("2026-02-01T00:00:00Z")
            stayedSinceOf(task(1, "BK", claimAt = utc("2026-02-02T00:00:00Z"), completeAt = utc("2020-01-01T00:00:00Z"))) shouldBe
                utc("2026-02-02T00:00:00Z")
            stayedSinceOf(task(1, "BK", completeAt = utc("2026-02-03T00:00:00Z"))) shouldBe utc("2026-02-03T00:00:00Z")
            stayedSinceOf(task(1, "BK")) shouldBe epoch
        }

        test("停留起点无戳的历史行按纪元零排到 LONGEST_STAY 最前，但不被整行吞掉") {
            val svc = service(startedHarness())
            val rows = listOf(task(1, "BK-1", createdAt = utc("2026-01-01T00:00:00Z")), task(2, "BK-2"))

            val view = svc.project(rows, TaskListQuery(sort = "LONGEST_STAY"))

            view.rows.map { it.task.taskId } shouldContainExactly listOf(2L, 1L)
            view.rows.first().stayedSince shouldBe utc("1970-01-01T00:00:00Z")
        }
    })
