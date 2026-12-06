package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure

/*
 * 建模定义校验器（S1 编辑期即时校验；表单域 §4.10.4 定案⑤）：
 * 标识符合法性（snake_case + PG 保留字拒绝）/ 类型参数域 / 结构完整性。
 * 演进白名单校验（ACTIVE 表相对已执行结构的合法变更）见 [StructureDiffer.validateEvolution]。
 */

object TableValidator {
    private val IDENTIFIER_PATTERN = Regex("^[a-z][a-z0-9_]{0,62}$")

    /** 保留字判定（form 子域 FieldKeySpecs 字段键末段同源消费——M04 SqlKeywords 单一出处） */
    fun isReservedWord(word: String): Boolean = word in RESERVED_WORDS

    /**
     * PG 保留字关键集（取材 M04 SqlKeywords 101 集合中标识符场景高频段——建模面拒绝即防呆，
     * 引号渲染兜底见 DdlRenderer.quoteIdentifier，双防线）。
     */
    private val RESERVED_WORDS =
        setOf(
            "all",
            "and",
            "any",
            "array",
            "as",
            "asc",
            "authorization",
            "between",
            "both",
            "case",
            "cast",
            "check",
            "collate",
            "column",
            "constraint",
            "create",
            "cross",
            "current_date",
            "current_time",
            "current_timestamp",
            "current_user",
            "default",
            "deferrable",
            "desc",
            "distinct",
            "do",
            "else",
            "end",
            "except",
            "false",
            "for",
            "foreign",
            "from",
            "full",
            "grant",
            "group",
            "having",
            "in",
            "initially",
            "inner",
            "intersect",
            "into",
            "is",
            "isnull",
            "join",
            "leading",
            "left",
            "like",
            "limit",
            "natural",
            "not",
            "notnull",
            "null",
            "offset",
            "on",
            "only",
            "or",
            "order",
            "outer",
            "primary",
            "references",
            "right",
            "select",
            "session_user",
            "some",
            "table",
            "then",
            "to",
            "trailing",
            "true",
            "union",
            "unique",
            "user",
            "using",
            "when",
            "where",
            "with",
        )

    /** 表名（业务表 snake_case；PG 长度上限 63） */
    fun validateTableName(name: String) {
        if (!IDENTIFIER_PATTERN.matches(name) || name in RESERVED_WORDS) {
            throw KortexValidation.invalid("tableName", "表名须为 snake_case 标识符且非保留字：$name")
        }
    }

    /** 建模定义整体校验（新建/编辑共用；失败抛 42248 携字段级明细） */
    fun validateStructure(structure: TableStructure) {
        val issues = mutableListOf<Pair<String, String>>()
        structure.columns.forEach { col -> issues.addAll(columnIssues(col)) }
        val names = structure.columns.map { it.columnName }
        names.groupBy { it }.filterValues { it.size > 1 }.keys.forEach {
            issues.add("columns" to "列名重复：$it")
        }
        structure.indexes.forEach { idx ->
            if (!IDENTIFIER_PATTERN.matches(idx.indexName)) {
                issues.add("indexes" to "索引名非法：${idx.indexName}")
            } else if (idx.indexName in RESERVED_WORDS) {
                issues.add("indexes" to "索引名为保留字：${idx.indexName}")
            }
            if (idx.columns.isEmpty()) issues.add("indexes" to "索引 ${idx.indexName} 未指定列")
            idx.columns.forEach { c ->
                if (c !in names) issues.add("indexes" to "索引 ${idx.indexName} 引用不存在的列：$c")
            }
        }
        structure.indexes.map { it.indexName }.groupBy { it }.filterValues { it.size > 1 }.keys.forEach {
            issues.add("indexes" to "索引名重复：$it")
        }
        if (issues.isNotEmpty()) throw KortexValidation.issues(issues)
    }

    private fun columnIssues(col: ColumnDef): List<Pair<String, String>> {
        val issues = mutableListOf<Pair<String, String>>()
        if (!IDENTIFIER_PATTERN.matches(col.columnName)) {
            issues.add("columnName" to "列名须为 snake_case 标识符：${col.columnName}")
        } else if (col.columnName in RESERVED_WORDS) {
            issues.add("columnName" to "列名为保留字：${col.columnName}")
        }
        when (col.columnType) {
            PgColumnType.VARCHAR -> {
                if (col.length == null) {
                    issues.add("length" to "varchar 须带 length（列 ${col.columnName}）")
                } else if (col.length !in 1..1024) {
                    issues.add("length" to "varchar length 须 ∈ 1..1024（列 ${col.columnName}）")
                }
            }

            PgColumnType.DECIMAL -> {
                if (col.precision == null) {
                    issues.add("precision" to "decimal 须带 precision（列 ${col.columnName}）")
                } else if (col.precision !in 1..38) {
                    issues.add("precision" to "decimal precision 须 ∈ 1..38（列 ${col.columnName}）")
                }
                val scale = col.scale ?: 0
                if (scale < 0 || (col.precision != null && scale > col.precision)) {
                    issues.add("scale" to "decimal 须满足 0 ≤ scale ≤ precision（列 ${col.columnName}）")
                }
            }

            else -> {
                Unit
            }
        }
        return issues
    }
}

/** 校验异常构造助手（42248 TABLE_DEF_INVALID → GlobalExceptionHandler 同构信封 + FieldIssue 明细） */
object KortexValidation {
    fun invalid(
        field: String,
        message: String,
    ): KortexException =
        KortexException(
            TableErrorCodes.TABLE_DEF_INVALID,
            message,
            listOf(FieldIssue(field, message)),
        )

    fun issues(issues: List<Pair<String, String>>): KortexException =
        KortexException(
            TableErrorCodes.TABLE_DEF_INVALID,
            "建模定义非法（${issues.size} 项）",
            issues.map { FieldIssue(it.first, it.second) },
        )
}
