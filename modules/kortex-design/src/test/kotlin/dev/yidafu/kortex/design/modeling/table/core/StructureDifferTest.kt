package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.design.api.SchemaPlanChange
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.PgTypeSpec
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.IndexDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** 白名单 diff 引擎全分支（S2 核心） */
class StructureDifferTest {
    private fun spec(
        type: PgColumnType,
        length: Int? = null,
        precision: Int? = null,
        scale: Int? = null,
    ) = PgTypeSpec(columnType = type, length = length, precision = precision, scale = scale)

    // ── isWidening 无损放大判定矩阵 ──

    @Test
    fun `varchar 长度放大合法 收窄与同值非法`() {
        assertTrue(StructureDiffer.isWidening(spec(PgColumnType.VARCHAR, 64), spec(PgColumnType.VARCHAR, 128)))
        assertTrue(!StructureDiffer.isWidening(spec(PgColumnType.VARCHAR, 128), spec(PgColumnType.VARCHAR, 64)))
        assertTrue(!StructureDiffer.isWidening(spec(PgColumnType.VARCHAR, 64), spec(PgColumnType.VARCHAR, 64)))
    }

    @Test
    fun `decimal 精度放大合法 收窄非法`() {
        assertTrue(
            StructureDiffer.isWidening(
                spec(PgColumnType.DECIMAL, precision = 10, scale = 2),
                spec(PgColumnType.DECIMAL, precision = 20, scale = 2),
            ),
        )
        assertTrue(
            !StructureDiffer.isWidening(
                spec(PgColumnType.DECIMAL, precision = 20, scale = 6),
                spec(PgColumnType.DECIMAL, precision = 10, scale = 6),
            ),
        )
        assertTrue(
            !StructureDiffer.isWidening(
                spec(PgColumnType.DECIMAL, precision = 10, scale = 2),
                spec(PgColumnType.DECIMAL, precision = 10, scale = 2),
            ),
        )
    }

    @Test
    fun `整型族升格合法 降格与跨类型族非法`() {
        assertTrue(StructureDiffer.isWidening(spec(PgColumnType.SMALLINT), spec(PgColumnType.INT)))
        assertTrue(StructureDiffer.isWidening(spec(PgColumnType.INT), spec(PgColumnType.BIGINT)))
        assertTrue(StructureDiffer.isWidening(spec(PgColumnType.SMALLINT), spec(PgColumnType.BIGINT)))
        assertTrue(!StructureDiffer.isWidening(spec(PgColumnType.BIGINT), spec(PgColumnType.INT)))
        assertTrue(!StructureDiffer.isWidening(spec(PgColumnType.VARCHAR, 64), spec(PgColumnType.INT)))
        assertTrue(!StructureDiffer.isWidening(spec(PgColumnType.INT), spec(PgColumnType.VARCHAR, 64)))
        assertTrue(!StructureDiffer.isWidening(spec(PgColumnType.TEXT), spec(PgColumnType.TEXT)))
    }

    // ── validateEvolution 演进白名单 ──

    private fun executed() =
        TableStructure(
            columns =
                listOf(
                    ColumnDef("device_no", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "设备编号"),
                    ColumnDef("device_name", PgColumnType.VARCHAR, length = 128, nullable = true, comment = "名称"),
                ),
            indexes = listOf(IndexDef("idx_no", unique = false, columns = listOf("device_no"))),
        )

    @Test
    fun `executed 为 null 时自由编辑`() {
        assertTrue(StructureDiffer.validateEvolution(null, executed()).isEmpty())
    }

    @Test
    fun `删列拒绝 错列须新增替代列`() {
        val next =
            TableStructure(
                columns = executed().columns.drop(1),
                indexes = executed().indexes,
            )
        val issues = StructureDiffer.validateEvolution(executed(), next)
        assertTrue(issues.any { it.second.contains("不可删除") })
    }

    @Test
    fun `列属性变更拒绝（可空性与注释）`() {
        val next =
            TableStructure(
                columns =
                    listOf(
                        ColumnDef("device_no", PgColumnType.VARCHAR, length = 64, nullable = true, comment = "设备编号"),
                        ColumnDef("device_name", PgColumnType.VARCHAR, length = 128, nullable = true, comment = "改名"),
                    ),
                indexes = executed().indexes,
            )
        val issues = StructureDiffer.validateEvolution(executed(), next)
        assertTrue(issues.any { it.second.contains("可空性不可变更") })
        assertTrue(issues.any { it.second.contains("注释不可变更") })
    }

    @Test
    fun `类型收窄拒绝 无损放大放行`() {
        val narrowed =
            TableStructure(
                columns =
                    listOf(
                        ColumnDef("device_no", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "设备编号"),
                        ColumnDef("device_name", PgColumnType.VARCHAR, length = 32, nullable = true, comment = "名称"),
                    ),
                indexes = executed().indexes,
            )
        val issues = StructureDiffer.validateEvolution(executed(), narrowed)
        assertTrue(issues.any { it.second.contains("非无损放大") })

        val widened =
            TableStructure(
                columns =
                    listOf(
                        ColumnDef("device_no", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "设备编号"),
                        ColumnDef("device_name", PgColumnType.VARCHAR, length = 256, nullable = true, comment = "名称"),
                    ),
                indexes = executed().indexes,
            )
        assertTrue(StructureDiffer.validateEvolution(executed(), widened).isEmpty())
    }

    @Test
    fun `新增列须可空 CREATE_TABLE 首建除外`() {
        val withNewNotNull =
            TableStructure(
                columns = executed().columns + ColumnDef("extra", PgColumnType.JSONB, nullable = false),
                indexes = executed().indexes,
            )
        val issues = StructureDiffer.validateEvolution(executed(), withNewNotNull)
        assertTrue(issues.any { it.second.contains("须可空") })
        // 首建（无已执行结构）NOT NULL 合法
        assertTrue(StructureDiffer.validateEvolution(null, withNewNotNull).isEmpty())
    }

    @Test
    fun `索引删改均拒绝`() {
        val deleted =
            TableStructure(columns = executed().columns, indexes = emptyList())
        val issues1 = StructureDiffer.validateEvolution(executed(), deleted)
        assertTrue(issues1.any { it.second.contains("不可删除") })

        val changed =
            TableStructure(
                columns = executed().columns,
                indexes = listOf(IndexDef("idx_no", unique = true, columns = listOf("device_no"))),
            )
        val issues2 = StructureDiffer.validateEvolution(executed(), changed)
        assertTrue(issues2.any { it.second.contains("定义不可变更") })
    }

    // ── diff 变更集生成 ──

    @Test
    fun `live 无表 生成 CREATE_TABLE 全列`() {
        val def = executed()
        val changes = StructureDiffer.diff("t", null, TableRole.MAIN, def, LiveStructure(exists = false))
        val create = assertIs<SchemaPlanChange.CreateTable>(changes[0])
        assertEquals(2, create.columns.size)
        assertEquals(TableRole.MAIN, create.role)
        // 非唯一索引拆为独立 CREATE INDEX（CREATE TABLE 只内联 unique 具名约束）——
        // 漏渲染曾致「执行后 live 比对缺索引」整案失败回滚
        assertEquals(
            def.indexes.count { !it.unique },
            changes.filterIsInstance<SchemaPlanChange.CreateIndex>().size,
        )
    }

    @Test
    fun `新增列与新增索引 生成 ADD_COLUMN 与 CREATE_INDEX`() {
        val def =
            TableStructure(
                columns = executed().columns + ColumnDef("photo", PgColumnType.JSONB, nullable = true),
                indexes = executed().indexes + IndexDef("idx_name", unique = false, columns = listOf("device_name")),
            )
        val live =
            LiveStructure(
                exists = true,
                columns =
                    executed().columns.map {
                        LiveColumn(
                            it.columnName,
                            it.columnType,
                            it.length,
                            it.precision,
                            it.scale,
                            it.nullable,
                        )
                    },
                indexes = executed().indexes.map { LiveIndex(it.indexName, it.unique, it.columns) },
            )
        val changes = StructureDiffer.diff("t", null, TableRole.MAIN, def, live)
        assertEquals(2, changes.size)
        assertIs<SchemaPlanChange.AddColumn>(changes[0])
        assertIs<SchemaPlanChange.CreateIndex>(changes[1])
    }

    @Test
    fun `类型无损放大生成 ALTER_COL_TYPE 非放大防御拒绝`() {
        val widened =
            TableStructure(
                columns =
                    listOf(
                        ColumnDef("device_no", PgColumnType.VARCHAR, length = 128, nullable = false, comment = "设备编号"),
                        executed().columns[1],
                    ),
                indexes = executed().indexes,
            )
        val live =
            LiveStructure(
                exists = true,
                columns =
                    executed().columns.map {
                        LiveColumn(it.columnName, it.columnType, it.length, it.precision, it.scale, it.nullable)
                    },
                indexes = executed().indexes.map { LiveIndex(it.indexName, it.unique, it.columns) },
            )
        val changes = StructureDiffer.diff("t", null, TableRole.MAIN, widened, live)
        assertEquals(1, changes.size)
        val alter = assertIs<SchemaPlanChange.AlterColumnType>(changes[0])
        assertEquals(64, alter.from.length)
        assertEquals(128, alter.to.length)

        val narrowed =
            TableStructure(
                columns =
                    listOf(
                        ColumnDef("device_no", PgColumnType.VARCHAR, length = 32, nullable = false, comment = "设备编号"),
                        executed().columns[1],
                    ),
                indexes = emptyList(),
            )
        val ex =
            assertFailsWith<dev.yidafu.kortex.common.api.KortexException> {
                StructureDiffer.diff("t", null, TableRole.MAIN, narrowed, live)
            }
        assertContains(ex.message!!, "非无损放大")
    }

    @Test
    fun `scale 单独放大合法与索引唯一性变更是防御分支`() {
        assertTrue(
            StructureDiffer.isWidening(
                spec(PgColumnType.DECIMAL, precision = 10, scale = 2),
                spec(PgColumnType.DECIMAL, precision = 10, scale = 4),
            ),
        )
        // 索引 unique 翻转 → 定义变更分支
        val next =
            TableStructure(
                columns = executed().columns,
                indexes = listOf(IndexDef("idx_no", unique = true, columns = listOf("device_no"))),
            )
        val issues = StructureDiffer.validateEvolution(executed(), next)
        assertTrue(issues.any { it.second.contains("定义不可变更") })
        // 既有 NOT NULL 列保持（组合中 oldByName 命中 + !nullable 恒 false 路径）
        assertTrue(StructureDiffer.validateEvolution(executed(), executed()).isEmpty())
    }

    @Test
    fun `to scale 空位与索引双属性变体`() {
        // to.scale 空位（null → 0）小于 from.scale(2) → 收窄拒（scale 丢失不算放大）
        assertTrue(
            !StructureDiffer.isWidening(
                spec(PgColumnType.DECIMAL, precision = 10, scale = 2),
                spec(PgColumnType.DECIMAL, precision = 20),
            ),
        )
        // 索引 unique 与 columns 双变（(T,T) 组合）
        val next =
            TableStructure(
                columns = executed().columns,
                indexes = listOf(IndexDef("idx_no", unique = true, columns = listOf("device_name"))),
            )
        val issues = StructureDiffer.validateEvolution(executed(), next)
        assertTrue(issues.any { it.second.contains("定义不可变更") })
        // (T,F)：仅 unique 翻转；(F,T)：仅 columns 变
        val onlyUnique =
            TableStructure(
                columns = executed().columns,
                indexes = listOf(IndexDef("idx_no", unique = true, columns = listOf("device_no"))),
            )
        assertTrue(StructureDiffer.validateEvolution(executed(), onlyUnique).any { it.second.contains("定义不可变更") })
        val onlyColumns =
            TableStructure(
                columns = executed().columns,
                indexes = listOf(IndexDef("idx_no", unique = false, columns = listOf("device_name"))),
            )
        assertTrue(StructureDiffer.validateEvolution(executed(), onlyColumns).any { it.second.contains("定义不可变更") })
    }

    @Test
    fun `无差异时空变更集`() {
        val def = executed()
        val live =
            LiveStructure(
                exists = true,
                columns =
                    def.columns.map {
                        LiveColumn(it.columnName, it.columnType, it.length, it.precision, it.scale, it.nullable)
                    },
                indexes = def.indexes.map { LiveIndex(it.indexName, it.unique, it.columns) },
            )
        assertTrue(StructureDiffer.diff("t", null, TableRole.MAIN, def, live).isEmpty())
    }
}
