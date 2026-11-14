package dev.yidafu.kortex.design.modeling.form.core.snapshot

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormSource
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/*
 * 快照 tableGroup 段测（R15-2 D——§3.4/§13.2）：
 * 表组拷贝随 form_version 不可变（序列化往返）+ 独立表单零回归（空表组 = 键零落 JSON，
 * encodeDefaults=false 线格式与旧形逐字节一致）。
 */

class SnapshotTableGroupTest {
    private val now = OffsetDateTime.now()

    private fun def() =
        FormDefRow(
            1L,
            "ff_snap",
            "表单",
            null,
            null,
            "20100",
            FormStatus.PUBLISHED,
            1,
            false,
            false,
            FormSource.CUSTOM,
            3,
            "t",
            now,
            "t",
            now,
        )

    private fun row(key: String): FormFieldRow =
        FormFieldRow(
            1L,
            "ff_snap",
            key,
            null,
            key,
            "string",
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
            now,
            "t",
            now,
        )

    @Test
    fun `表组段进快照——序列化往返保真（角色父 join 显示名 版本集）`() {
        val tableGroup =
            listOf(
                SnapshotTableGroupEntry(
                    tableName = "wo_main",
                    role = "MAIN",
                    displayName = "主表",
                    sortNo = 0,
                    structureVersion = 7,
                ),
                SnapshotTableGroupEntry(
                    tableName = "wo_sub",
                    role = "SUB",
                    parentTableName = "wo_main",
                    joinColumn = "business_key",
                    displayName = "子表",
                    sortNo = 1,
                    structureVersion = 2,
                ),
                SnapshotTableGroupEntry(tableName = "wo_ledger", role = "ASSOC", structureVersion = null),
            )
        val snapshot =
            SnapshotAssembler.assemble(
                def(),
                listOf(row("a")),
                null,
                nextVersion = 2,
                bizPrefix = "ABCD",
                bindings = listOf(BindingEntry("a", "wo_main", "col")),
                tableVersions = mapOf("wo_main" to 7, "wo_sub" to 2, "wo_ledger" to 4),
                blocks = emptyList(),
                tableGroup = tableGroup,
            )
        val parsed = SnapshotAssembler.parse(SnapshotAssembler.serialize(snapshot, emptyList(), emptyList()))
        val rt = KJson.default.decodeFromJsonElement(FormSnapshot.serializer(), parsed.json)
        assertEquals(tableGroup, rt.tableGroup)
        assertEquals(3, rt.tableGroup.size)
        assertEquals("SUB", rt.tableGroup[1].role)
        assertEquals("business_key", rt.tableGroup[1].joinColumn)
        assertEquals(7, rt.tableGroup[0].structureVersion)
    }

    @Test
    fun `独立表单零回归——空表组键零落 JSON（线格式与 R13 旧形一致）`() {
        val snapshot =
            SnapshotAssembler.assemble(
                def(),
                listOf(row("a")),
                buildJsonObject { put("node", "root") },
                nextVersion = 2,
                bizPrefix = null,
                bindings = emptyList(),
                tableVersions = emptyMap(),
                blocks = emptyList(),
            )
        val json = SnapshotAssembler.serialize(snapshot, emptyList(), emptyList()).jsonObject["json"]!!.jsonObject
        assertFalse(json.containsKey("tableGroup"), "空表组不得落线格式（encodeDefaults=false）")
        assertFalse(json.containsKey("blocks"), "空块目录同口径零落线")
        assertFalse(json.containsKey("tableVersions"), "空版本集同口径零落线")
        assertTrue(json.containsKey("layout"), "非空 layout 仍落线（既有成员不受影响）")
    }

    @Test
    fun `表组在场线格式——tableGroup 数组结构（tableName-role 结构面）`() {
        val snapshot =
            SnapshotAssembler.assemble(
                def(),
                emptyList(),
                null,
                nextVersion = 1,
                bizPrefix = null,
                bindings = emptyList(),
                tableVersions = emptyMap(),
                blocks = emptyList(),
                tableGroup =
                    listOf(
                        SnapshotTableGroupEntry(tableName = "wo_main", role = "MAIN", displayName = "主表", sortNo = 0, structureVersion = 5),
                    ),
            )
        val json = SnapshotAssembler.serialize(snapshot, emptyList(), emptyList()).jsonObject["json"]!!.jsonObject
        val group = json["tableGroup"]!!.jsonArray
        assertEquals(1, group.size)
        val entry = group[0].jsonObject
        assertEquals("wo_main", entry["tableName"]!!.jsonPrimitive.content)
        assertEquals("MAIN", entry["role"]!!.jsonPrimitive.content)
        assertEquals(5, entry["structureVersion"]!!.jsonPrimitive.int)
        // nullable 缺省成员零线格式扰动（explicitNulls=false）
        assertTrue(entry.containsKey("parentTableName").not())
    }
}
