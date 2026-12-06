package dev.yidafu.kortex.design.modeling.form.core.spec

import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 键/标记规格谓词族全分支（草稿保存与发布 #1/#7/#10 双闸同源） */
class FieldKeySpecsTest {
    private fun cmd(
        key: String,
        dataType: String = "string",
        parent: String? = null,
        semanticRole: String? = null,
        extJson: kotlinx.serialization.json.JsonElement? = null,
    ): FieldSaveCmd =
        FieldSaveCmd(key, parent, key, dataType, "input", false, false, false, null, true, semanticRole, "NONE", 0, null, extJson)

    private fun row(
        key: String,
        dataType: String = "string",
    ): FormFieldRow =
        FormFieldRow(
            1L,
            "f",
            key,
            null,
            key,
            dataType,
            "input",
            false,
            false,
            false,
            null,
            true,
            null,
            "NONE",
            0,
            null,
            false,
            null,
            0,
            "t",
            OffsetDateTime.now(),
            "t",
            OffsetDateTime.now(),
        )

    private fun messages(cmds: List<FieldSaveCmd>) = FieldKeySpecs.keyIssues(cmds).map { it.message }

    @Test
    fun `合法键集零 issue`() {
        assertTrue(
            FieldKeySpecs
                .keyIssues(
                    listOf(
                        cmd("name"),
                        cmd("order_no"),
                        cmd("items", dataType = "subtable"),
                        cmd("items.qty", dataType = "decimal", parent = "items"),
                    ),
                ).isEmpty(),
        )
    }

    @Test
    fun `段级正则与路径上限`() {
        assertTrue(messages(listOf(cmd("BadKey"))).single().contains("不合法"))
        assertTrue(messages(listOf(cmd("a".repeat(65)))).single().contains("不合法"))
        val long = ("a".repeat(64) + ".").repeat(3) + "a".repeat(4)
        assertTrue(messages(listOf(cmd(long))).single().contains("超上限"))
    }

    @Test
    fun `行内重复`() {
        assertEquals(1, messages(listOf(cmd("dup"), cmd("dup"))).count { it.contains("重复") })
    }

    @Test
    fun `保留字末段拒绝`() {
        assertTrue(messages(listOf(cmd("case"))).single().contains("保留字"))
    }

    @Test
    fun `平台前缀拒绝`() {
        assertTrue(messages(listOf(cmd("kx_id"))).single().contains("平台保留前缀"))
    }

    @Test
    fun `子表列父存在性与挂载约束`() {
        assertTrue(messages(listOf(cmd("items.qty", parent = "missing"))).any { it.contains("父字段不存在") })
        assertTrue(
            messages(listOf(cmd("parent_f"), cmd("parent_f.child", parent = "parent_f"))).any { it.contains("仅子表字段可挂子列") },
        )
    }

    @Test
    fun `截止标记规约`() {
        assertEquals(1, FieldKeySpecs.deadlineIssues(listOf(cmd("dl", dataType = "string", semanticRole = "deadline"))).size)
        assertEquals(
            1,
            FieldKeySpecs
                .deadlineIssues(
                    listOf(
                        cmd("dl1", dataType = "datetime", semanticRole = "deadline"),
                        cmd("dl2", dataType = "datetime", semanticRole = "deadline"),
                    ),
                ).size,
        )
        assertTrue(FieldKeySpecs.deadlineIssues(listOf(cmd("dl", dataType = "datetime", semanticRole = "deadline"))).isEmpty())
        assertTrue(FieldKeySpecs.deadlineIssues(listOf(cmd("plain"))).isEmpty())
    }

    @Test
    fun `不可变冲突清单`() {
        val conflicts =
            FieldKeySpecs.immutabilityConflicts(
                listOf(cmd("a"), cmd("b", dataType = "integer")),
                mapOf(
                    "a" to "string",
                    "b" to "string",
                ),
            )
        assertEquals(listOf("b"), conflicts.map { it.first })
        assertTrue(FieldKeySpecs.immutabilityConflicts(listOf(cmd("a")), mapOf("a" to "string")).isEmpty())
    }

    @Test
    fun `指纹投影含 ext_json 与行等价`() {
        val r1 = row("a")
        val r2 = row("a")
        assertEquals(FieldKeySpecs.fingerprintOf(r1), FieldKeySpecs.fingerprintOf(r2))
        assertEquals("a", FieldKeySpecs.fingerprintOf(r1).fieldKey)
        // extJson 非空侧（U3 口径：指纹含 ext_json——hasDraftChanges 比对基元）
        val ext = kotlinx.serialization.json.buildJsonObject { put("rule", kotlinx.serialization.json.JsonPrimitive("x")) }
        val rowFp = FieldKeySpecs.fingerprintOf(r1.copy(extJson = ext))
        kotlin.test.assertNotNull(rowFp.extJson)
        assertTrue(rowFp.extJson.contains("rule"))
        val snapFp =
            FieldKeySpecs.fingerprintOf(
                dev.yidafu.kortex.design.modeling.form.core.snapshot
                    .SnapshotField("b", "b", "string", "input", extJson = ext),
            )
        assertEquals(rowFp.extJson, snapFp.extJson)
    }

    @Test
    fun `dataType 封闭集——合法值零 issue，越界值逐字段报`() {
        // 封闭集内全量值放行（CompatMatrix 单一真相）
        assertTrue(FieldKeySpecs.dataTypeIssues(listOf(cmd("a", dataType = "geo_point"), cmd("b", dataType = "attachment"))).isEmpty())
        // 越界：json / jsonb 是 PG 列类型不是 dataType；数字化别名同理
        val issues = FieldKeySpecs.dataTypeIssues(listOf(cmd("ok"), cmd("bad", dataType = "json"), cmd("bad2", dataType = "jsonb")))
        assertEquals(listOf("bad", "bad2"), issues.map { it.field })
        assertTrue(issues.all { it.message.contains("dataType 不在封闭集") })
    }
}
