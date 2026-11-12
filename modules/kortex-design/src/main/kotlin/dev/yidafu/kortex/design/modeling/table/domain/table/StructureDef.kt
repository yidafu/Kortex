package dev.yidafu.kortex.design.modeling.table.domain.table

import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.PgTypeSpec
import kotlinx.serialization.Serializable

/*
 * 表结构建模载体（R6 表结构先行，表单域核心设计 §4.10/§4.10.4）：
 * structure_def jsonb 的序列化形态 = [TableStructure]（草稿期自由编辑的建模定义唯一权威）。
 * 列类型/角色/状态枚举与 PgTypeSpec 直接复用契约 wire 模型（api.model @Serializable 生成物）——
 * 单一类型源贯穿 wire → 领域 → jsonb（ConditionNode 密封族同款口径，不另建 domain 双轨枚举）。
 */

/** 列定义（新增列一律可空、不回填默认值——M04 §4.3 承接） */
@Serializable
data class ColumnDef(
    val columnName: String,
    val columnType: PgColumnType,
    val length: Int? = null,
    val precision: Int? = null,
    val scale: Int? = null,
    val nullable: Boolean = true,
    val comment: String? = null,
) {
    fun spec(): PgTypeSpec = PgTypeSpec(columnType, length, precision, scale)
}

/** 索引定义（列成员有序；唯一索引含 uk 语义） */
@Serializable
data class IndexDef(
    val indexName: String,
    val unique: Boolean,
    val columns: List<String>,
)

/** 建模定义（kx_table_registry.structure_def 载体） */
@Serializable
data class TableStructure(
    val columns: List<ColumnDef> = emptyList(),
    val indexes: List<IndexDef> = emptyList(),
) {
    fun columnOf(name: String): ColumnDef? = columns.firstOrNull { it.columnName == name }

    fun indexOn(column: String): IndexDef? = indexes.firstOrNull { column in it.columns }
}

/** drift 检测报告（drift_report jsonb 载体；checkedAt = ISO-8601 展示形态） */
@Serializable
data class DriftReport(
    val checkedAt: String,
    val differences: List<String> = emptyList(),
)

/** 类型渲染形态（DDL 文本与 UI 展示同源）：varchar(64) / decimal(20,6) / bigint */
fun PgTypeSpec.render(): String =
    when (columnType) {
        PgColumnType.VARCHAR -> "varchar($length)"
        PgColumnType.DECIMAL -> "decimal($precision,$scale)"
        else -> columnType.name.lowercase()
    }
