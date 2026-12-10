package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.DefinitionListQuery
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionQueryService
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime

/*
 * 定义面读门面真库 IT（清单翻页 / 详情 / 版本清单 / 单版本明细——SQL 面与「版本号补列」只能真库测）。
 * 钉四件事：① 越界分页入参在门面内折掉，不打到 PG（负 OFFSET 与 LIMIT 0 是语句错，不是空页）；
 * ② 清单的「最新已发布版本号」逐定义补列，无版本定义为 null；③ 详情的三个版本列同取自最大版本行；
 * ④ 「定义不存在」与「定义版本不存在」是两条不同事实，文案各自指认。
 */
class FlowDefinitionQueryIT :
    FunSpec({
        PgHarness.boot()

        val repo = ProcessDefinitionRepository()
        val query = FlowDefinitionQueryService(repo, ExposedTx)
        val ir = ProcessIr(ProcessIr.CURRENT_VERSION, "proc", emptyList(), emptyList())
        val t0 = OffsetDateTime.parse("2026-03-01T00:00:00Z")
        val t1 = OffsetDateTime.parse("2026-03-02T00:00:00Z")

        fun defOf(
            defKey: String,
            categoryKey: String? = null,
            source: String = "CUSTOM",
        ) {
            inTx { repo.insertDef(defKey, "名-$defKey", categoryKey, source, "it", t0) }
        }

        fun versionOf(
            defKey: String,
            version: Int,
            at: OffsetDateTime = t0,
            xml: String = "<bpmn v$version />",
        ) {
            inTx { repo.insertVersion(defKey, version, xml, ir, "hash-$version", "cmp-$version", at, "it") }
        }

        beforeTest {
            truncateFlowTables()
        }

        afterTest {
            truncateFlowTables()
        }

        test("清单页——越界入参折成生效值（旧形状在这里负 OFFSET 直接语句错），版本号逐定义补列") {
            defOf("q-a", categoryKey = "c1")
            versionOf("q-a", 1)
            versionOf("q-a", 2)
            defOf("q-b", categoryKey = "c1", source = "BUILTIN")
            versionOf("q-b", 1)
            defOf("q-c")

            val page = query.page(DefinitionListQuery(page = 0, size = 100_000))

            page.page shouldBe 1
            page.size shouldBe 200
            page.total shouldBe 3L
            page.rows.map { it.defKey } shouldBe listOf("q-a", "q-b", "q-c") // id 升序稳定翻页
            page.rows.map { it.latestVersion } shouldBe listOf(2, 1, null) // 无版本定义 = null，不是 0
            page.rows.map { it.name } shouldBe listOf("名-q-a", "名-q-b", "名-q-c")
            page.rows.forEach { it.draftVersionNo shouldBe 0L }
            // 清单行其余四列逐列钉：source / status = 库内词表原值直投（窄化成枚举是 wire 的事，门面不出枚举）；
            // 未写过的描述列出 null，不编空串——前端据此区分「没写说明」与「说明是空」。
            page.rows.map { it.source } shouldBe listOf("CUSTOM", "BUILTIN", "CUSTOM")
            page.rows.map { it.status } shouldBe listOf("EDITING", "EDITING", "EDITING")
            page.rows.map { it.categoryKey } shouldBe listOf("c1", "c1", null) // 分类可空：未分类出 null，不折成空串
            page.rows.forEach { it.description.shouldBeNull() }

            // 缺省谓词 = 无参调用即「全量、第 1 页、每页 20」：默认值是门面契约的一部分，不由端点补
            val plain = query.page()
            plain.page shouldBe 1
            plain.size shouldBe 20
            plain.total shouldBe 3L
            plain.rows.size shouldBe 3
        }

        test("清单页——三筛选各自生效且可叠加，切页在过滤之后，total 报过滤后全集") {
            defOf("f-a", categoryKey = "c1")
            defOf("f-b", categoryKey = "c2")
            defOf("f-c", categoryKey = "c1", source = "BUILTIN")

            query.page(DefinitionListQuery(categoryKey = "c1")).rows.map { it.defKey } shouldBe listOf("f-a", "f-c")
            query.page(DefinitionListQuery(source = "BUILTIN")).rows.map { it.defKey } shouldBe listOf("f-c")
            // 叠加态：category 先滤掉 f-b，status 再在其中筛（三条定义都落在 EDITING，故两行都在）
            query.page(DefinitionListQuery(status = "EDITING", categoryKey = "c1")).rows.map { it.defKey } shouldBe listOf("f-a", "f-c")
            query.page(DefinitionListQuery(status = "PUBLISHED")).rows.shouldBeEmpty()

            val paged = query.page(DefinitionListQuery(page = 2, size = 2))
            paged.rows.map { it.defKey } shouldBe listOf("f-c")
            paged.total shouldBe 3L
        }

        test("详情——三个版本列同取自最大版本行；无已发布版本整体不出数") {
            defOf("d-a", categoryKey = "c9")
            versionOf("d-a", 1, at = t0)
            versionOf("d-a", 7, at = t1)

            val detail = query.detail("d-a")

            detail.defKey shouldBe "d-a"
            detail.name shouldBe "名-d-a"
            detail.categoryKey shouldBe "c9"
            detail.description shouldBe null // 定义行没写说明就报 null，不编空串
            detail.status shouldBe "EDITING"
            detail.source shouldBe "CUSTOM"
            detail.latestVersion shouldBe 7 // 取最大版本行，不是最后插入行
            detail.latestIrHash shouldBe "hash-7"
            detail.publishedAt shouldBe t1

            defOf("d-b")
            val empty = query.detail("d-b")
            empty.latestVersion.shouldBeNull()
            empty.latestIrHash.shouldBeNull()
            empty.publishedAt.shouldBeNull()
        }

        test("详情与清单回读——定义不存在都报 40412，文案指认定义") {
            val detail = shouldThrow<KortexException> { query.detail("d-ghost") }
            detail.errorCode.code shouldBe 40412
            detail.message shouldBe "定义不存在：d-ghost"

            val item = shouldThrow<KortexException> { query.item("d-ghost") }
            item.errorCode.code shouldBe 40412
            item.message shouldBe "定义不存在：d-ghost"

            defOf("d-c")
            query.item("d-c").defKey shouldBe "d-c"
            query.item("d-c").latestVersion.shouldBeNull() // 未发布过的定义：清单行版本号列整体不出数

            versionOf("d-c", 3)
            query.item("d-c").latestVersion shouldBe 3 // 状态变更后的回读同样带上最新已发布版本号
        }

        test("版本清单——倒序切页、越界页空页而 total 报全集、size 上界 200") {
            defOf("v-a")
            listOf(1, 2, 3).forEach { versionOf("v-a", it) }

            val first = query.versions("v-a", 1, 2)
            first.rows.map { it.version } shouldBe listOf(3, 2)
            first.rows.forEach { it.defKey shouldBe "v-a" }
            first.rows.first().compilerVersion shouldBe "cmp-3"
            first.rows.first().irHash shouldBe "hash-3" // 摘要带到哈希为止：IR 本体不进契约，比对版本靠哈希
            first.rows.first().publishedAt shouldBe t0
            first.total shouldBe 3L

            // 缺省分页参 = 第 1 页每页 20（与清单页同一口径）
            val plain = query.versions("v-a")
            plain.page shouldBe 1
            plain.size shouldBe 20
            plain.rows.size shouldBe 3

            val last = query.versions("v-a", 2, 2)
            last.rows.map { it.version } shouldBe listOf(1)
            last.total shouldBe 3L

            query.versions("v-a", 99, 10).rows.shouldBeEmpty()
            query.versions("v-a", 1, 100_000).size shouldBe 200

            val clamped = query.versions("v-a", 0, 0)
            clamped.page shouldBe 1
            clamped.size shouldBe 1
            clamped.rows.map { it.version } shouldBe listOf(3)
        }

        test("版本清单与明细——定义不存在与版本不存在是两条事实，文案各自指认") {
            shouldThrow<KortexException> { query.versions("v-ghost", 1, 10) }.errorCode.code shouldBe 40412

            defOf("v-b")
            versionOf("v-b", 1)

            val missingVersion = shouldThrow<KortexException> { query.versionDetail("v-b", 9) }
            missingVersion.errorCode.code shouldBe 40412
            missingVersion.message shouldBe "定义版本不存在：v-b#9"

            val missingDef = shouldThrow<KortexException> { query.versionDetail("v-ghost", 1) }
            missingDef.errorCode.code shouldBe 40412
            missingDef.message shouldBe "定义不存在：v-ghost"
        }

        test("单版本明细——BPMN 原文与哈希逐字保真（回读给设计器，改一个字就是另一份流程）") {
            val xml = "<bpmn:definitions>\n  <bpmn:process id=\"v-c\">中文节点名</bpmn:process>\n</bpmn:definitions>"
            defOf("v-c")
            versionOf("v-c", 4, at = t1, xml = xml)

            val row = query.versionDetail("v-c", 4)

            row.defKey shouldBe "v-c"
            row.version shouldBe 4
            row.bpmnXml shouldBe xml
            row.irHash shouldBe "hash-4"
            row.compilerVersion shouldBe "cmp-4"
            row.publishedAt shouldBe t1
        }
    })
