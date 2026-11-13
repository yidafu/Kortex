package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * 版本 diff 纯函数直测（键集增删 + 公共键投影变更；wire FormDiffEntry 同构语义）。
 */
class FormVersionDiffPureTest {
    private fun field(
        key: String,
        label: String = key,
        dataType: String = "string",
        sortNo: Int = 1,
        dictKey: String? = null,
    ): SnapshotField =
        SnapshotField(fieldKey = key, label = label, dataType = dataType, widget = "input", sortNo = sortNo, dictKey = dictKey)

    private fun varargOf(vararg fields: SnapshotField): Map<String, SnapshotField> = fields.associateBy { it.fieldKey }

    @Test
    fun `键集增删——REMOVED 在前 ADDED 随后按字典序`() {
        val entries = diffFieldMaps(varargOf(field("b"), field("a")), varargOf(field("c"), field("a")))
        assertEquals(listOf("b" to "REMOVED", "c" to "ADDED"), entries.map { it.path to it.change })
        assertNull(entries.first().after)
        assertNull(entries.last().before)
    }

    @Test
    fun `公共键投影变更——MODIFIED 且 before after 双载`() {
        val entries = diffFieldMaps(varargOf(field("a", label = "旧标")), varargOf(field("a", label = "新标")))
        assertEquals(1, entries.size)
        assertEquals("MODIFIED", entries.single().change)
        assertEquals(
            "旧标",
            entries
                .single()
                .before
                ?.split("|")
                ?.first(),
        )
        assertEquals(
            "新标",
            entries
                .single()
                .after
                ?.split("|")
                ?.first(),
        )
    }

    @Test
    fun `投影不变——空报告（dictKey 与 sortNo 进投影）`() {
        assertTrue(diffFieldMaps(varargOf(field("a", dictKey = "d1")), varargOf(field("a", dictKey = "d1"))).isEmpty())
        assertTrue(diffFieldMaps(varargOf(field("a")), varargOf(field("a", sortNo = 2))).isNotEmpty())
    }
}
