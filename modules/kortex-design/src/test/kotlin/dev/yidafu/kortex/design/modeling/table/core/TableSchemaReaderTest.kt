package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.PgTypeSpec
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.IndexDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.design.modeling.table.infra.introspect.CurrentSchemaReader
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import javax.sql.DataSource
import org.postgresql.ds.PGSimpleDataSource

/**
 * 表结构读取纯函数族的行为契约（2026-11-15 审查重写口径）：
 * ① live 再比对的缺表 / 缺列 / 缺索引三类差异描述必须逐字稳定（SchemaExecutionService 依赖其文案）；
 * ② parseType 的 PG 类型映射全集与调色板外回落；③ isWidening 的 length / precision / scale 空位语义。
 * 文件名曾按「覆盖率补测第 N 轮」编号，现按被测面命名；断言一律锚内容，不以覆盖率命中为目标。
 */

private fun stubDataSource(): DataSource = PGSimpleDataSource()

class TableSchemaReaderTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // ── LiveVerifier（S4 再比对差异三类） ──

        test("live 不存在表") {
            LiveVerifier.failures(TableStructure(), LiveStructure(exists = false)) shouldBe listOf("live 库不存在表")
        }

        test("无差异空列表") {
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
            LiveVerifier.failures(def, live).shouldBeEmpty()
        }

        test("缺列与缺索引两类差异") {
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
            // 内容锚而非「两条 + 前缀匹配」：缺的具体列名/索引名、顺序、文案都要稳定
            LiveVerifier.failures(def, live) shouldBe listOf("缺列：[b]", "缺索引：[idx_b]")
        }

        // ── parseType 全枚举（internal 纯函数） ──

        test("parseType 十一值映射与调色板外 null") {
            val reader = CurrentSchemaReader(dataSource = stubDataSource())
            reader.parseType("character varying") shouldBe PgColumnType.VARCHAR
            reader.parseType("text") shouldBe PgColumnType.TEXT
            reader.parseType("smallint") shouldBe PgColumnType.SMALLINT
            reader.parseType("integer") shouldBe PgColumnType.INT
            reader.parseType("bigint") shouldBe PgColumnType.BIGINT
            reader.parseType("numeric") shouldBe PgColumnType.DECIMAL
            reader.parseType("boolean") shouldBe PgColumnType.BOOLEAN
            reader.parseType("date") shouldBe PgColumnType.DATE
            reader.parseType("timestamp with time zone") shouldBe PgColumnType.TIMESTAMPTZ
            reader.parseType("timestamp without time zone") shouldBe PgColumnType.TIMESTAMP
            reader.parseType("jsonb") shouldBe PgColumnType.JSONB
            reader.parseType("uuid").shouldBeNull()
            reader.parseType("ARRAY").shouldBeNull()
        }

        // ── isWidening 参数空位（null length/precision/scale）分支 ──

        test("isWidening 参数空位分支") {
            val spec =
                PgTypeSpec(PgColumnType.VARCHAR)
            // to.length = null（0）不大于 from.length = null（0）
            StructureDiffer.isWidening(spec, spec.copy()) shouldBe false
            // from null → to 64 = 放大
            StructureDiffer
                .isWidening(
                    spec,
                    spec.copy(length = 64),
                ) shouldBe true
            // decimal 参数空位：from precision null（0）≤ to 20 → 放大成立但需第三条不等——补 scale 不等
            val dec =
                PgTypeSpec(PgColumnType.DECIMAL)
            StructureDiffer
                .isWidening(
                    dec,
                    dec.copy(precision = 20, scale = 2),
                ) shouldBe true
            StructureDiffer
                .isWidening(
                    dec.copy(precision = 20, scale = 2),
                    dec,
                ) shouldBe false
        }
    })
