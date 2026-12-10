package dev.yidafu.kortex.design.modeling.form.core.snapshot

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormSource
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 快照装配算法（①-④评审对照锚）+ FieldNode 树重组 */
class SnapshotAssemblerTest : FunSpec() {
    private val now = OffsetDateTime.now()

    private fun row(
        key: String,
        parent: String? = null,
        dataType: String = "string",
        sortNo: Int = 0,
        dictKey: String? = null,
    ): FormFieldRow =
        FormFieldRow(
            1L,
            "f",
            key,
            parent,
            key,
            dataType,
            "input",
            false,
            false,
            false,
            dictKey,
            true,
            null,
            "NONE",
            sortNo,
            null,
            false,
            null,
            0,
            "t",
            now,
            "t",
            now,
        )

    private fun def() =
        FormDefRow(1L, "f", "表单", null, null, "010203", FormStatus.PUBLISHED, 1, false, false, FormSource.CUSTOM, 3, "t", now, "t", now)

    init {
        isolationMode = IsolationMode.InstancePerTest

        test("行重组树与孤儿平铺") {
            val rows =
                listOf(
                    row("b", sortNo = 2),
                    row("items", dataType = "subtable", sortNo = 1),
                    row("items.qty", parent = "items"),
                    row("orphan.kid", parent = "gone"),
                )
            val tree = FieldNode.build(rows)
            // 顶层 = items(1) b(2) + 孤儿平铺
            tree.map { it.fieldKey } shouldBe listOf("orphan.kid", "items", "b") // 孤儿随自身 sortNo 参与顶层排序
            tree.first { it.fieldKey == "items" }.children.map { it.fieldKey } shouldBe listOf("items.qty")
        }

        test("孤儿独存（无顶层行）") {
            val tree = FieldNode.build(listOf(row("lost.kid", parent = "gone")))
            tree.map { it.fieldKey } shouldBe listOf("lost.kid")
        }

        test("sortNo 并列时按 fieldKey 次序") {
            val rows = listOf(row("b", sortNo = 1), row("a", sortNo = 1))
            FieldNode.build(rows).map { it.fieldKey } shouldBe listOf("a", "b")
        }

        test("flatten 深度优先") {
            val rows = listOf(row("items", dataType = "subtable"), row("items.qty", parent = "items"), row("top"))
            FieldNode.flatten(FieldNode.build(rows)).map { it.fieldKey } shouldBe listOf("items", "items.qty", "top")
        }

        test("dictRefs 去重投影") {
            SnapshotAssembler.dictKeysOf(listOf(row("a", dictKey = "d1"), row("b", dictKey = "d1"), row("c", dictKey = "d2"))) shouldBe
                listOf("d1", "d2")
            SnapshotAssembler.dictKeysOf(listOf(row("a"))).shouldBeEmpty()
        }

        test("废弃键 = 上版键集差") {
            val prev = setOf("a", "b")
            SnapshotAssembler.deprecatedKeysOf(prev, listOf(row("b"))) shouldBe listOf("a")
            SnapshotAssembler.deprecatedKeysOf(null, listOf(row("b"))).shouldBeEmpty()
        }

        test("序列化解析往返与二元锁定成员") {
            val def = def()
            val bindings = listOf(BindingEntry("b", "wo_x", "col_b"))
            val blocks = listOf(SnapshotBlock("apply", "申请区", 1), SnapshotBlock("items", "明细区"))
            val snapshot =
                SnapshotAssembler.assemble(
                    def,
                    listOf(row("a"), row("b")),
                    buildJsonObject { put("node", "root") },
                    nextVersion = 2,
                    bizPrefix = "ABCD",
                    bindings = bindings,
                    tableVersions = mapOf("wo_x" to 3),
                    blocks = blocks,
                )
            val column = SnapshotAssembler.serialize(snapshot, listOf("d1"), listOf("gone"))
            val parsed = SnapshotAssembler.parse(column)
            parsed.dictKeys shouldBe listOf("d1")
            parsed.deprecatedKeys shouldBe listOf("gone")
            val fields = SnapshotAssembler.fieldsOf(parsed)
            fields.map { it.fieldKey }.toSet() shouldBe setOf("a", "b")
            // FormSnapshot 往返（json 载体 = FormSnapshot 编码）
            val rt =
                KJson.default
                    .decodeFromJsonElement(FormSnapshot.serializer(), parsed.json)
            rt.bizPrefix shouldBe "ABCD"
            rt.tableVersions shouldBe mapOf("wo_x" to 3)
            rt.bindings shouldBe bindings
            rt.woTypeCode shouldBe "010203"
            // R13：块目录随快照冻结（sortNo 缺省回填 0）
            rt.blocks shouldBe listOf(SnapshotBlock("apply", "申请区", 1), SnapshotBlock("items", "明细区", 0))
        }

        test("快照 extJson 保留") {
            val ext = buildJsonObject { put("rule", JsonPrimitive("x")) }
            val rowWithExt = row("a").copy(extJson = ext)
            val snapshot = SnapshotAssembler.assemble(def(), listOf(rowWithExt), null, 1, null, emptyList(), emptyMap(), emptyList())
            val parsed = SnapshotAssembler.parse(SnapshotAssembler.serialize(snapshot, emptyList(), emptyList()))
            SnapshotAssembler.fieldsOf(parsed).first().extJson shouldBe ext
        }
    }
}
