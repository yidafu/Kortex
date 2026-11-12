package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.design.api.model.PgColumnType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 相容矩阵（唯一出处）完整性与消费面 */
class CompatMatrixTest {
    @Test
    fun `20 值 dataType 封闭集全覆盖`() {
        val dataTypes =
            setOf(
                "string",
                "text",
                "integer",
                "decimal",
                "money",
                "boolean",
                "date",
                "datetime",
                "enum",
                "enum_multi",
                "attachment",
                "richtext",
                "person",
                "person_multi",
                "org",
                "org_multi",
                "geo_point",
                "address",
                "region",
                "subtable",
            )
        assertEquals(dataTypes, CompatMatrix.entries.keys)
    }

    @Test
    fun `subtable 无列 geo_point 绑 jsonb`() {
        assertTrue(CompatMatrix.allowedTypesOf("subtable").isEmpty())
        assertEquals(setOf(PgColumnType.JSONB), CompatMatrix.allowedTypesOf("geo_point"))
    }

    @Test
    fun `isCompatible 抽查`() {
        assertTrue(CompatMatrix.isCompatible("string", PgColumnType.VARCHAR))
        assertTrue(CompatMatrix.isCompatible("integer", PgColumnType.BIGINT))
        assertTrue(!CompatMatrix.isCompatible("integer", PgColumnType.VARCHAR))
        assertTrue(CompatMatrix.isCompatible("datetime", PgColumnType.TIMESTAMPTZ))
        assertTrue(!CompatMatrix.isCompatible("boolean", PgColumnType.INT))
        assertTrue(CompatMatrix.isCompatible("unknown_type", PgColumnType.JSONB) == false)
    }

    @Test
    fun `checksum sha256 已知值`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Checksums.sha256Hex("abc"),
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Checksums.sha256Hex(""),
        )
    }
}
