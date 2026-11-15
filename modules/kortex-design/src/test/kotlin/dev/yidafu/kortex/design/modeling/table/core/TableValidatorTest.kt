package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.IndexDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** S1 编辑期校验全分支（42248 字段级明细） */
private fun dev.yidafu.kortex.common.api.KortexException.issueText(): String = issues!!.joinToString { it.message }

class TableValidatorTest {
    /** 拒绝臂统一校验 42248 + 字段级明细，避免只断言异常类型 */
    private fun assertInvalid(
        block: () -> Unit,
        vararg fragments: String,
    ) {
        val ex = assertFailsWith<KortexException> { block() }
        assertEquals(42248, ex.errorCode.code)
        fragments.forEach { assertContains(ex.issueText(), it) }
    }

    @Test
    fun `validateTableName 合法 snake_case`() {
        // 合法臂逐项断言「不抛 42248」——原实现只调用、零断言
        listOf("wo_alarm_record", "a", "a_1", "x9_y", "v" + "x".repeat(62)).forEach { name ->
            assertNull(
                runCatching { TableValidator.validateTableName(name) }.exceptionOrNull(),
                "合法 snake_case 表名不应被拒：$name",
            )
        }
    }

    @Test
    fun `validateTableName 拒大写开头与数字开头`() {
        val ex = assertFailsWith<KortexException> { TableValidator.validateTableName("BadName") }
        assertEquals(42248, ex.errorCode.code)
        val ex2 = assertFailsWith<KortexException> { TableValidator.validateTableName("1abc") }
        assertEquals(42248, ex2.errorCode.code)
    }

    @Test
    fun `validateTableName 拒保留字`() {
        assertInvalid({ TableValidator.validateTableName("table") }, "保留字", "table")
        assertInvalid({ TableValidator.validateTableName("select") }, "保留字", "select")
    }

    private fun structureOf(
        col: ColumnDef,
        indexes: List<IndexDef> = emptyList(),
    ) = TableStructure(columns = listOf(col), indexes = indexes)

    @Test
    fun `validateStructure 拒列名重复`() {
        val dup =
            TableStructure(
                columns =
                    listOf(
                        ColumnDef("device_no", PgColumnType.VARCHAR, length = 64, nullable = false),
                        ColumnDef("device_no", PgColumnType.VARCHAR, length = 64, nullable = false),
                    ),
            )
        val ex = assertFailsWith<KortexException> { TableValidator.validateStructure(dup) }
        assertContains(ex.issueText(), "列名重复")
    }

    @Test
    fun `validateStructure 拒索引引用不存在列`() {
        val s =
            structureOf(
                ColumnDef("a", PgColumnType.BIGINT, nullable = false),
                indexes = listOf(IndexDef("idx_x", unique = false, columns = listOf("missing"))),
            )
        val ex = assertFailsWith<KortexException> { TableValidator.validateStructure(s) }
        assertContains(ex.issueText(), "引用不存在的列")
    }

    @Test
    fun `validateStructure 拒索引空列与重复索引名`() {
        val s =
            TableStructure(
                columns = listOf(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
                indexes =
                    listOf(
                        IndexDef("idx_x", unique = false, columns = emptyList()),
                        IndexDef("idx_x", unique = true, columns = listOf("a")),
                    ),
            )
        val ex = assertFailsWith<KortexException> { TableValidator.validateStructure(s) }
        assertContains(ex.issueText(), "未指定列")
        assertContains(ex.issueText(), "索引名重复")
    }

    @Test
    fun `validateStructure 拒 varchar 缺 length 与越界`() {
        val noLen = structureOf(ColumnDef("a", PgColumnType.VARCHAR, nullable = true))
        assertInvalid({ TableValidator.validateStructure(noLen) }, "varchar 须带 length")
        val over = structureOf(ColumnDef("a", PgColumnType.VARCHAR, length = 2000, nullable = true))
        assertInvalid({ TableValidator.validateStructure(over) }, "varchar length 须 ∈ 1..1024")
    }

    @Test
    fun `validateStructure 拒 decimal precision 与 scale 越界`() {
        val noPrecision = structureOf(ColumnDef("a", PgColumnType.DECIMAL, nullable = true))
        assertInvalid({ TableValidator.validateStructure(noPrecision) }, "decimal 须带 precision")
        val scaleOver =
            structureOf(
                ColumnDef("a", PgColumnType.DECIMAL, precision = 10, scale = 11, nullable = true),
            )
        assertInvalid({ TableValidator.validateStructure(scaleOver) }, "0 ≤ scale ≤ precision")
        val precisionOk =
            structureOf(
                ColumnDef("a", PgColumnType.DECIMAL, precision = 38, scale = 6, nullable = true),
            )
        assertNull(
            runCatching { TableValidator.validateStructure(precisionOk) }.exceptionOrNull(),
            "precision=38 / scale=6 为合法边界",
        )
    }

    @Test
    fun `validateStructure 拒大写列名与索引名（非保留字分支）与参数边界`() {
        val upperCol =
            TableStructure(columns = listOf(ColumnDef("BadCol", PgColumnType.BIGINT, nullable = false)))
        assertFailsWith<KortexException> { TableValidator.validateStructure(upperCol) }
        val upperIdx =
            TableStructure(
                columns = listOf(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
                indexes = listOf(IndexDef("IdxBad", unique = false, columns = listOf("a"))),
            )
        assertFailsWith<KortexException> { TableValidator.validateStructure(upperIdx) }
        // 边界内合法：varchar(1) / decimal(38,38) / scale=0
        TableValidator.validateStructure(
            TableStructure(
                columns =
                    listOf(
                        ColumnDef("v", PgColumnType.VARCHAR, length = 1, nullable = true),
                        ColumnDef("d", PgColumnType.DECIMAL, precision = 38, scale = 38, nullable = true),
                    ),
            ),
        )
        val negScale =
            TableStructure(columns = listOf(ColumnDef("d", PgColumnType.DECIMAL, precision = 10, scale = -1, nullable = true)))
        assertFailsWith<KortexException> { TableValidator.validateStructure(negScale) }
        // 越界走 else-if 分支：length=0 / precision=39；保留字索引名（小写、匹配 snake 模式）
        val zeroLen = TableStructure(columns = listOf(ColumnDef("v", PgColumnType.VARCHAR, length = 0, nullable = true)))
        assertFailsWith<KortexException> { TableValidator.validateStructure(zeroLen) }
        val overPrecision =
            TableStructure(columns = listOf(ColumnDef("d", PgColumnType.DECIMAL, precision = 39, scale = 2, nullable = true)))
        assertFailsWith<KortexException> { TableValidator.validateStructure(overPrecision) }
        val zeroPrecision =
            TableStructure(columns = listOf(ColumnDef("d", PgColumnType.DECIMAL, precision = 0, scale = 0, nullable = true)))
        assertFailsWith<KortexException> { TableValidator.validateStructure(zeroPrecision) }
        val reservedIdx =
            TableStructure(
                columns = listOf(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
                indexes = listOf(IndexDef("order", unique = false, columns = listOf("a"))),
            )
        val ex = assertFailsWith<KortexException> { TableValidator.validateStructure(reservedIdx) }
        assertContains(ex.issues!!.joinToString { it.message }, "保留字")
    }

    @Test
    fun `validateStructure 拒保留字列名与非法索引名`() {
        val s =
            TableStructure(
                columns = listOf(ColumnDef("order", PgColumnType.BIGINT, nullable = false)),
                indexes = listOf(IndexDef("SELECT_all", unique = false, columns = listOf("order"))),
            )
        val ex = assertFailsWith<KortexException> { TableValidator.validateStructure(s) }
        assertContains(ex.issueText(), "保留字")
    }
}
