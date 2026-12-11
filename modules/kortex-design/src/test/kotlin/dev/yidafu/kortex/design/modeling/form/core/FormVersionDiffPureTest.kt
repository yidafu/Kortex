package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/*
 * 版本 diff 纯函数直测（键集增删 + 公共键投影变更；wire FormDiffEntry 同构语义）。
 */
class FormVersionDiffPureTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun field(
            key: String,
            label: String = key,
            dataType: String = "string",
            sortNo: Int = 1,
            dictKey: String? = null,
        ): SnapshotField =
            SnapshotField(fieldKey = key, label = label, dataType = dataType, widget = "input", sortNo = sortNo, dictKey = dictKey)

        fun varargOf(vararg fields: SnapshotField): Map<String, SnapshotField> = fields.associateBy { it.fieldKey }

        test("键集增删——REMOVED 在前 ADDED 随后按字典序") {
            val entries = diffFieldMaps(varargOf(field("b"), field("a")), varargOf(field("c"), field("a")))
            entries.map { it.path to it.change } shouldBe listOf("b" to "REMOVED", "c" to "ADDED")
            entries.first().after.shouldBeNull()
            entries.last().before.shouldBeNull()
        }

        test("公共键投影变更——MODIFIED 且 before after 双载") {
            val entries = diffFieldMaps(varargOf(field("a", label = "旧标")), varargOf(field("a", label = "新标")))
            entries.size shouldBe 1
            entries.single().change shouldBe "MODIFIED"
            entries
                .single()
                .before
                ?.split("|")
                ?.first() shouldBe "旧标"
            entries
                .single()
                .after
                ?.split("|")
                ?.first() shouldBe "新标"
        }

        test("投影不变——空报告（dictKey 与 sortNo 进投影）") {
            diffFieldMaps(varargOf(field("a", dictKey = "d1")), varargOf(field("a", dictKey = "d1"))).isEmpty() shouldBe true
            // dictKey / sortNo 各自单变必须各出一条 MODIFIED——否则「进投影」的用例名不成立
            // （投影字段集 = FormVersionQueryService.kt:129-141，MODIFIED 判定 = :119-124）
            val byDict = diffFieldMaps(varargOf(field("a", dictKey = "d1")), varargOf(field("a", dictKey = "d2")))
            byDict.map { it.path to it.change } shouldBe listOf("a" to "MODIFIED")
            byDict.single().before!! shouldContain "dict=d1"
            byDict.single().after!! shouldContain "dict=d2"
            val bySort = diffFieldMaps(varargOf(field("a")), varargOf(field("a", sortNo = 2)))
            bySort.map { it.path to it.change } shouldBe listOf("a" to "MODIFIED")
            bySort.single().before!! shouldContain "sortNo=1"
            bySort.single().after!! shouldContain "sortNo=2"
        }

        test("属性级明细——label / parentFieldKey / groupName / span / extJson 变更逐条列出") {
            val before =
                SnapshotField(
                    fieldKey = "a",
                    label = "旧标",
                    dataType = "string",
                    widget = "input",
                    sortNo = 1,
                    groupName = "old",
                    span = 1,
                    extJson = kotlinx.serialization.json.JsonPrimitive("old"),
                )
            val after =
                SnapshotField(
                    fieldKey = "a",
                    label = "新标",
                    dataType = "string",
                    widget = "input",
                    sortNo = 1,
                    groupName = "new",
                    span = 2,
                    extJson = kotlinx.serialization.json.JsonPrimitive("new"),
                    parentFieldKey = "items",
                )
            val entry = diffFieldMaps(mapOf("a" to before), mapOf("a" to after)).single()
            entry.change shouldBe "MODIFIED"
            entry.label shouldBe "新标"
            entry.parentFieldKey shouldBe "items"
            entry.changes.map { it.property } shouldBe
                listOf("label", "parentFieldKey", "groupName", "span", "extJson")
            entry.changes.first { it.property == "span" }.before shouldBe "1"
            entry.changes.first { it.property == "span" }.after shouldBe "2"
        }

        test("previewIssuesOf：成功空集 / 有明细透传 / 无明细回落空集") {
            previewIssuesOf { }.shouldBeEmpty()
            previewIssuesOf {
                throw KortexException(ErrorCode(40001, "X"), "校验失败", listOf(FieldIssue("title", "必填")))
            } shouldBe listOf(FieldIssue("title", "必填"))
            previewIssuesOf { throw KortexException(ErrorCode(40001, "X"), "校验失败") }.shouldBeEmpty()
        }
    })
