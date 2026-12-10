package dev.yidafu.kortex.flow.core.definition

import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessVersionRow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

/*
 * 定义面读门面的翻页口径单测（纯投影面——钳制与切页不碰库，钉的是「越界入参怎么折、
 * total 报什么、page/size 回什么」这四件事；SQL 面与版本号补列随定义面真库 IT 钉）。
 */
class FlowDefinitionQueryServiceTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val directTx =
            object : TransactionExecutor {
                override fun <R> inTransaction(block: () -> R): R = block()
            }
        val svc = FlowDefinitionQueryService(ProcessDefinitionRepository(), directTx)

        fun versionRow(version: Int) =
            ProcessVersionRow(
                id = version.toLong(),
                processDefKey = "proc",
                version = version,
                bpmnXml = "<bpmn />",
                ir = ProcessIr(ProcessIr.CURRENT_VERSION, "proc", emptyList(), emptyList()),
                irSchemaVersion = ProcessIr.CURRENT_VERSION,
                irHash = "hash-$version",
                compilerVersion = "cmp-1",
                publishedAt = null,
            )

        fun rowsOf(vararg versions: Int) = versions.map(::versionRow)

        test("钳制口径：page 下界 1、size 1..200，负数与零都不打到 SQL 层") {
            clampPaging(0, 0) shouldBe (1 to 1)
            clampPaging(-5, 20) shouldBe (1 to 20)
            clampPaging(1, 100_000) shouldBe (1 to 200)
            clampPaging(3, 50) shouldBe (3 to 50)
        }

        test("版本清单切页在仓定序之后：原序（版本倒序）不被重排，total 报全集") {
            val page = svc.projectVersions("proc", rowsOf(9, 7, 3, 1), 2, 2)

            page.rows.map { it.version } shouldBe listOf(3, 1)
            page.page shouldBe 2
            page.size shouldBe 2
            page.total shouldBe 4L
        }

        test("越界页出空页但 total 仍报全集：调用方据此知道自己翻过头了，而不是「一共 0 版」") {
            val page = svc.projectVersions("proc", rowsOf(9, 7), 4, 10)

            page.rows.shouldBeEmpty()
            page.total shouldBe 2L
            page.page shouldBe 4
        }

        test("空版本集：空页、total 零，size 仍回报生效值") {
            val page = svc.projectVersions("proc", emptyList(), 1, 500)

            page.rows.shouldBeEmpty()
            page.total shouldBe 0L
            page.size shouldBe 200
        }

        test("摘要行的 defKey 逐行盖上入参：投影不借用行内旧键") {
            val rows = listOf(versionRow(1).copy(processDefKey = "other"), versionRow(2).copy(processDefKey = "other"))

            svc.projectVersions("proc", rows, 1, 10).rows.map { it.defKey } shouldBe listOf("proc", "proc")
        }

        test("查询载体缺省 = 第 1 页每页 20、三个筛选全不开") {
            val query = DefinitionListQuery()

            query.page shouldBe 1
            query.size shouldBe 20
            query.source shouldBe null
            query.categoryKey shouldBe null
            query.status shouldBe null
        }
    })
