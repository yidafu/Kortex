package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.design.api.SchemaPlanChange
import dev.yidafu.kortex.design.api.model.PgColumnDef
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.PgIndexDef
import dev.yidafu.kortex.design.api.model.PgTypeSpec
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.IndexDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.design.modeling.table.domain.table.render

/*
 * 白名单 diff 引擎（S2 方案生成核心；表单域 §4.10.4 定案⑤）：
 * structure_def（建模定义）vs live 库结构（CurrentSchemaReader 读回）→ 结构化变更集
 * （wire SchemaPlanChange 密封族——单一密封类贯穿 wire → 领域 → jsonb 边界，ConditionNode 同款）。
 * 演进白名单：列只增不删 · 不改名 · 类型仅无损放大（长度/精度放大、smallint→int→bigint 升格）；
 * DROP / RENAME / 收窄 / 跨类型族 = 保存即拒（编辑期 validateEvolution）+ diff 期防御复核。
 */

/** live 库结构（CurrentSchemaReader 读回形态） */
data class LiveStructure(
    val exists: Boolean,
    val columns: List<LiveColumn> = emptyList(),
    val indexes: List<LiveIndex> = emptyList(),
)

data class LiveColumn(
    val columnName: String,
    val columnType: PgColumnType,
    val length: Int? = null,
    val precision: Int? = null,
    val scale: Int? = null,
    val nullable: Boolean,
) {
    fun spec(): PgTypeSpec = PgTypeSpec(columnType, length, precision, scale)
}

data class LiveIndex(
    val indexName: String,
    val unique: Boolean,
    val columns: List<String>,
)

object StructureDiffer {
    /** 无损放大判定：同类型族内长度/精度放大，或整型族升格（smallint→int→bigint）；其余一律非法 */
    fun isWidening(
        from: PgTypeSpec,
        to: PgTypeSpec,
    ): Boolean {
        if (from.columnType == to.columnType) {
            return when (from.columnType) {
                PgColumnType.VARCHAR -> {
                    (to.length ?: 0) > (from.length ?: 0)
                }

                PgColumnType.DECIMAL -> {
                    (to.precision ?: 0) >= (from.precision ?: 0) &&
                        (to.scale ?: 0) >= (from.scale ?: 0) &&
                        (to.precision != from.precision || to.scale != from.scale)
                }

                else -> {
                    false
                }
            }
        }
        val fromRank = integralRank(from.columnType)
        val toRank = integralRank(to.columnType)
        return fromRank != null && toRank != null && toRank > fromRank
    }

    private fun integralRank(type: PgColumnType): Int? =
        when (type) {
            PgColumnType.SMALLINT -> 1
            PgColumnType.INT -> 2
            PgColumnType.BIGINT -> 3
            else -> null
        }

    /**
     * 演进白名单校验（S1 编辑期即时校验，保存即拒 42247/42248）：
     * [executed] = 已执行结构（ACTIVE 表当前 structure_def；null = DRAFT 自由编辑，全放行）。
     * 注：executed 非 null ⇔ ACTIVE 表——新增列可空约束在 DRAFT 自由编辑不适用（调用方约定）。
     */
    fun validateEvolution(
        executed: TableStructure?,
        next: TableStructure,
    ): List<Pair<String, String>> {
        if (executed == null) return emptyList()
        val issues = mutableListOf<Pair<String, String>>()
        val oldByName = executed.columns.associateBy { it.columnName }
        // ① 既有列不可删（错列处置 = 新增替代列重绑、旧列留存）；② 列名即键，删旧加新视同改名同拒
        executed.columns.forEach { old ->
            val now = next.columnOf(old.columnName)
            if (now == null) {
                issues.add("columns" to "列 ${old.columnName} 不可删除（白名单只增不删——错列请新增替代列重绑，旧列留存）")
                return@forEach
            }
            // ③ 属性不可变（nullable/comment——ALTER_COL_ATTR 已裁）；类型仅无损放大
            if (now.nullable != old.nullable) {
                issues.add("columns" to "列 ${old.columnName} 可空性不可变更（列属性修改不在白名单）")
            }
            if (now.comment != old.comment) {
                issues.add("columns" to "列 ${old.columnName} 注释不可变更（列属性修改不在白名单）")
            }
            if (now.spec() != old.spec() && !isWidening(old.spec(), now.spec())) {
                issues.add(
                    "columns" to "列 ${old.columnName} 类型 ${old.spec().render()} → ${now.spec().render()} 非无损放大" +
                        "（仅长度/精度放大、smallint→int→bigint 升格）",
                )
            }
        }
        // ④ 新增列一律可空（不回填默认值——避免大表在线回填；CREATE_TABLE 首建不受此约）
        next.columns
            .filter { it.columnName !in oldByName && !it.nullable }
            .forEach { issues.add("columns" to "新增列 ${it.columnName} 须可空（新增列不回填默认值）") }
        // ⑤ 索引只增：既有索引不可删改
        executed.indexes.forEach { old ->
            val now = next.indexes.firstOrNull { it.indexName == old.indexName }
            if (now == null) {
                issues.add("indexes" to "索引 ${old.indexName} 不可删除（白名单 CREATE_INDEX 只增）")
            } else if (now.unique != old.unique || now.columns != old.columns) {
                issues.add("indexes" to "索引 ${old.indexName} 定义不可变更（删改均不在白名单，请新建索引）")
            }
        }
        return issues
    }

    /** diff：建模定义 vs live → 变更集（CREATE_TABLE 首方案 / 增列 / 建索引 / 无损放大；空 = NO_CHANGE 短路） */
    fun diff(
        tableName: String,
        displayName: String?,
        role: TableRole,
        structure: TableStructure,
        live: LiveStructure,
    ): List<SchemaPlanChange> {
        if (!live.exists) {
            // 首建 = CREATE TABLE（唯一索引内联为具名 UNIQUE 约束）+ 非唯一索引的独立 CREATE INDEX。
            // 非唯一索引漏进变更集曾致「执行后 live 比对缺索引」整案失败回滚（索引建不出来 = 白建表）。
            val createTable =
                SchemaPlanChange.CreateTable(
                    tableName = tableName,
                    displayName = displayName,
                    role = role,
                    columns = structure.columns.map { it.toWire() },
                    indexes = structure.indexes.map { it.toWire() },
                )
            val indexChanges =
                structure.indexes
                    .filterNot { it.unique }
                    .map { SchemaPlanChange.CreateIndex(tableName = tableName, index = it.toWire()) }
            return listOf(createTable) + indexChanges
        }
        val changes = mutableListOf<SchemaPlanChange>()
        val liveByName = live.columns.associateBy { it.columnName }
        structure.columns.forEach { col ->
            val lc = liveByName[col.columnName]
            when {
                lc == null -> {
                    changes.add(SchemaPlanChange.AddColumn(tableName = tableName, column = col.toWire()))
                }

                lc.spec() != col.spec() -> {
                    // diff 期防御复核（编辑期已拦，双防线）
                    if (!isWidening(lc.spec(), col.spec())) {
                        throw KortexValidation.invalid(
                            "columns",
                            "列 ${col.columnName} 类型变化非无损放大，不入方案（编辑期 42247 拦截的同源防御）",
                        )
                    }
                    changes.add(
                        SchemaPlanChange.AlterColumnType(
                            tableName = tableName,
                            columnName = col.columnName,
                            from = lc.spec(),
                            to = col.spec(),
                        ),
                    )
                }
            }
        }
        val liveIndexNames = live.indexes.map { it.indexName }.toSet()
        structure.indexes.forEach { idx ->
            if (idx.indexName !in liveIndexNames) {
                changes.add(SchemaPlanChange.CreateIndex(tableName = tableName, index = idx.toWire()))
            }
        }
        return changes
    }
}

/** 领域载体 → wire 载体（diff 直产密封族成员；jsonb change_spec 与 wire 线格式同源） */
private fun ColumnDef.toWire(): PgColumnDef =
    PgColumnDef(
        columnName = columnName,
        columnType = columnType,
        length = length,
        precision = precision,
        scale = scale,
        nullable = nullable,
        comment = comment,
    )

private fun IndexDef.toWire(): PgIndexDef =
    PgIndexDef(
        indexName = indexName,
        unique = unique,
        columns = columns,
    )
