package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.IndexDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.design.modeling.table.infra.introspect.CurrentSchemaReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 覆盖缺口收口轮：LiveVerifier 纯函数 + CurrentSchemaReader.parseType 全枚举 + isWidening 参数空位分支 */
class CoverageGapsTest {
    // ── LiveVerifier（S4 再比对差异三类） ──

    @Test
    fun `live 不存在表`() {
        assertEquals(listOf("live 库不存在表"), LiveVerifier.failures(TableStructure(), LiveStructure(exists = false)))
    }

    @Test
    fun `无差异空列表`() {
        val def =
            TableStructure(
                columns = listOf(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
                indexes = listOf(IndexDef("idx_a", unique = false, columns = listOf("a"))),
            )
        val live =
            LiveStructure(
                exists = true,
                columns = listOf(LiveColumn("a", PgColumnType.BIGINT, nullable = false)),
                indexes = listOf(LiveIndex("idx_a", unique = false, columns = listOf("a"))),
            )
        assertTrue(LiveVerifier.failures(def, live).isEmpty())
    }

    @Test
    fun `缺列与缺索引两类差异`() {
        val def =
            TableStructure(
                columns =
                    listOf(
                        ColumnDef("a", PgColumnType.BIGINT, nullable = false),
                        ColumnDef("b", PgColumnType.BIGINT, nullable = true),
                    ),
                indexes =
                    listOf(
                        IndexDef("idx_a", unique = false, columns = listOf("a")),
                        IndexDef("idx_b", unique = false, columns = listOf("b")),
                    ),
            )
        val live =
            LiveStructure(
                exists = true,
                columns = listOf(LiveColumn("a", PgColumnType.BIGINT, nullable = false)),
                indexes = listOf(LiveIndex("idx_a", unique = false, columns = listOf("a"))),
            )
        val failures = LiveVerifier.failures(def, live)
        assertEquals(2, failures.size)
        assertTrue(failures.any { it.startsWith("缺列") })
        assertTrue(failures.any { it.startsWith("缺索引") })
    }

    // ── parseType 全枚举（internal 纯函数） ──

    @Test
    fun `parseType 十一值映射与调色板外 null`() {
        val reader = CurrentSchemaReader(dataSource = stubDataSource())
        assertEquals(PgColumnType.VARCHAR, reader.parseType("character varying"))
        assertEquals(PgColumnType.TEXT, reader.parseType("text"))
        assertEquals(PgColumnType.SMALLINT, reader.parseType("smallint"))
        assertEquals(PgColumnType.INT, reader.parseType("integer"))
        assertEquals(PgColumnType.BIGINT, reader.parseType("bigint"))
        assertEquals(PgColumnType.DECIMAL, reader.parseType("numeric"))
        assertEquals(PgColumnType.BOOLEAN, reader.parseType("boolean"))
        assertEquals(PgColumnType.DATE, reader.parseType("date"))
        assertEquals(PgColumnType.TIMESTAMPTZ, reader.parseType("timestamp with time zone"))
        assertEquals(PgColumnType.TIMESTAMP, reader.parseType("timestamp without time zone"))
        assertEquals(PgColumnType.JSONB, reader.parseType("jsonb"))
        assertNull(reader.parseType("uuid"))
        assertNull(reader.parseType("ARRAY"))
    }

    private fun stubDataSource(): javax.sql.DataSource = org.postgresql.ds.PGSimpleDataSource()

    // ── isWidening 参数空位（null length/precision/scale）分支 ──

    @Test
    fun `isWidening 参数空位分支`() {
        val spec =
            dev.yidafu.kortex.design.api.model
                .PgTypeSpec(PgColumnType.VARCHAR)
        // to.length = null（0）不大于 from.length = null（0）
        assertFalse(StructureDiffer.isWidening(spec, spec.copy()))
        // from null → to 64 = 放大
        assertTrue(
            StructureDiffer.isWidening(
                spec,
                spec.copy(length = 64),
            ),
        )
        // decimal 参数空位：from precision null（0）≤ to 20 → 放大成立但需第三条不等——补 scale 不等
        val dec =
            dev.yidafu.kortex.design.api.model
                .PgTypeSpec(PgColumnType.DECIMAL)
        assertTrue(
            StructureDiffer.isWidening(
                dec,
                dec.copy(precision = 20, scale = 2),
            ),
        )
        assertFalse(
            StructureDiffer.isWidening(
                dec.copy(precision = 20, scale = 2),
                dec,
            ),
        )
    }
}
