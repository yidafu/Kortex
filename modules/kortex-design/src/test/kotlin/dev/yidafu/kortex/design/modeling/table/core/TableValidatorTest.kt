package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.IndexDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** S1 编辑期校验全分支（42248 字段级明细） */
private fun KortexException.issueText(): String = issues!!.joinToString { it.message }

class TableValidatorTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        /**
         * 拒绝臂统一校验 42248 + 字段级明细，避免只断言异常类型。
         * `validateStructure` 全函数只有**单一抛点**（TableValidator.kt:135 → KortexValidation.issues），
         * 列形缺陷族（标识符/保留字/类型参数）与索引缺陷族（非法名/保留字/空列/悬空引用/重名）
         * **一律共用同一码** TABLE_DEF_INVALID = 42248（TableValidator.kt:188 + TableErrorCodes.kt:35）；
         * 故逐处如实钉同码，族内分支的可判别面 = 字段级明细文案，按各抛点逐处钉串。
         */
        fun assertInvalid(
            block: () -> Unit,
            vararg fragments: String,
        ) {
            val ex = shouldThrow<KortexException> { block() }
            (ex.errorCode.code) shouldBe (42248)
            fragments.forEach { (ex.issueText()) shouldContain (it) }
        }
        test("validateTableName 合法 snake_case") {
            // 合法臂逐项断言「不抛 42248」——原实现只调用、零断言
            listOf("wo_alarm_record", "a", "a_1", "x9_y", "v" + "x".repeat(62)).forEach { name ->
                withClue(
                    "合法 snake_case 表名不应被拒：$name",
                ) { (runCatching { TableValidator.validateTableName(name) }.exceptionOrNull()).shouldBeNull() }
            }
        }
        test("validateTableName 拒大写开头与数字开头") {
            val ex = shouldThrow<KortexException> { TableValidator.validateTableName("BadName") }
            (ex.errorCode.code) shouldBe (42248)
            val ex2 = shouldThrow<KortexException> { TableValidator.validateTableName("1abc") }
            (ex2.errorCode.code) shouldBe (42248)
        }
        test("validateTableName 拒保留字") {
            assertInvalid({ TableValidator.validateTableName("table") }, "保留字", "table")
            assertInvalid({ TableValidator.validateTableName("select") }, "保留字", "select")
        }

        fun structureOf(
            col: ColumnDef,
            indexes: List<IndexDef> = emptyList(),
        ) = TableStructure(columns = listOf(col), indexes = indexes)
        test("validateStructure 拒列名重复") {
            val dup =
                TableStructure(
                    columns =
                        listOf(
                            ColumnDef("device_no", PgColumnType.VARCHAR, length = 64, nullable = false),
                            ColumnDef("device_no", PgColumnType.VARCHAR, length = 64, nullable = false),
                        ),
                )
            assertInvalid({ TableValidator.validateStructure(dup) }, "列名重复：device_no")
        }
        test("validateStructure 拒索引引用不存在列") {
            val s =
                structureOf(
                    ColumnDef("a", PgColumnType.BIGINT, nullable = false),
                    indexes = listOf(IndexDef("idx_x", unique = false, columns = listOf("missing"))),
                )
            assertInvalid({ TableValidator.validateStructure(s) }, "索引 idx_x 引用不存在的列：missing")
        }
        test("validateStructure 拒索引空列与重复索引名") {
            val s =
                TableStructure(
                    columns = listOf(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
                    indexes =
                        listOf(
                            IndexDef("idx_x", unique = false, columns = emptyList()),
                            IndexDef("idx_x", unique = true, columns = listOf("a")),
                        ),
                )
            assertInvalid(
                { TableValidator.validateStructure(s) },
                "索引 idx_x 未指定列",
                "索引名重复：idx_x",
            )
        }
        test("validateStructure 拒 varchar 缺 length 与越界") {
            val noLen = structureOf(ColumnDef("a", PgColumnType.VARCHAR, nullable = true))
            assertInvalid({ TableValidator.validateStructure(noLen) }, "varchar 须带 length")
            val over = structureOf(ColumnDef("a", PgColumnType.VARCHAR, length = 2000, nullable = true))
            assertInvalid({ TableValidator.validateStructure(over) }, "varchar length 须 ∈ 1..1024")
        }
        test("validateStructure 拒 decimal precision 与 scale 越界") {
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
            withClue("precision=38 / scale=6 为合法边界") {
                (runCatching { TableValidator.validateStructure(precisionOk) }.exceptionOrNull()).shouldBeNull()
            }
        }
        test("validateStructure 拒大写列名与索引名（非保留字分支）与参数边界") {
            val upperCol =
                TableStructure(columns = listOf(ColumnDef("BadCol", PgColumnType.BIGINT, nullable = false)))
            assertInvalid({ TableValidator.validateStructure(upperCol) }, "列名须为 snake_case 标识符：BadCol")
            val upperIdx =
                TableStructure(
                    columns = listOf(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
                    indexes = listOf(IndexDef("IdxBad", unique = false, columns = listOf("a"))),
                )
            assertInvalid({ TableValidator.validateStructure(upperIdx) }, "索引名非法：IdxBad")
            // 边界内合法：varchar(1) / decimal(38,38)（precision 上界 + scale == precision 双重贴边）
            val inRange =
                TableStructure(
                    columns =
                        listOf(
                            ColumnDef("v", PgColumnType.VARCHAR, length = 1, nullable = true),
                            ColumnDef("d", PgColumnType.DECIMAL, precision = 38, scale = 38, nullable = true),
                        ),
                )
            withClue("varchar(1) / decimal(38,38) 为合法边界，不应被拒") {
                (runCatching { TableValidator.validateStructure(inRange) }.exceptionOrNull()).shouldBeNull()
            }
            val negScale =
                TableStructure(columns = listOf(ColumnDef("d", PgColumnType.DECIMAL, precision = 10, scale = -1, nullable = true)))
            assertInvalid({ TableValidator.validateStructure(negScale) }, "decimal 须满足 0 ≤ scale ≤ precision（列 d）")
            // 越界走 else-if 分支：length=0 / precision=39；保留字索引名（小写、匹配 snake 模式）
            val zeroLen = TableStructure(columns = listOf(ColumnDef("v", PgColumnType.VARCHAR, length = 0, nullable = true)))
            assertInvalid({ TableValidator.validateStructure(zeroLen) }, "varchar length 须 ∈ 1..1024（列 v）")
            // precision 上界外（39）与下界外（0）同落一个 else-if 抛臂 → 文案同串，如实钉同串
            val overPrecision =
                TableStructure(columns = listOf(ColumnDef("d", PgColumnType.DECIMAL, precision = 39, scale = 2, nullable = true)))
            assertInvalid({ TableValidator.validateStructure(overPrecision) }, "decimal precision 须 ∈ 1..38（列 d）")
            val zeroPrecision =
                TableStructure(columns = listOf(ColumnDef("d", PgColumnType.DECIMAL, precision = 0, scale = 0, nullable = true)))
            assertInvalid({ TableValidator.validateStructure(zeroPrecision) }, "decimal precision 须 ∈ 1..38（列 d）")
            val reservedIdx =
                TableStructure(
                    columns = listOf(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
                    indexes = listOf(IndexDef("order", unique = false, columns = listOf("a"))),
                )
            assertInvalid({ TableValidator.validateStructure(reservedIdx) }, "索引名为保留字：order")
        }
        test("validateStructure 拒保留字列名与非法索引名") {
            val s =
                TableStructure(
                    columns = listOf(ColumnDef("order", PgColumnType.BIGINT, nullable = false)),
                    indexes = listOf(IndexDef("SELECT_all", unique = false, columns = listOf("order"))),
                )
            val ex = shouldThrow<KortexException> { TableValidator.validateStructure(s) }
            (ex.errorCode.code) shouldBe (42248)
            (ex.issueText()) shouldContain ("列名为保留字：order")
            (ex.issueText()) shouldContain ("索引名非法：SELECT_all")
        }
    })
