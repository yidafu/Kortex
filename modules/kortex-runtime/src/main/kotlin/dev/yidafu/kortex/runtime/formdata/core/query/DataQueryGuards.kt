package dev.yidafu.kortex.runtime.formdata.core.query

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException

/*
 * 数据查询守卫族（工单工作台读面核心设计 §2-6-2 算子×类型矩阵与熔断阈值——纯函数 WB4 单测对象；
 * 原仓 DynamicTableGateway :1944-1955/:2219-2292 实码口径逐项承接）。
 */

/** 行查询条件（web 层 DataRowCondition 同构 core 载体） */
data class RowCondition(
    val field: String,
    val op: String,
    val values: List<String>,
)

/** 行查询排序 */
data class RowSort(
    val field: String,
    val descending: Boolean,
)

/** 熔断阈值族（§2-6-2 六项——双闸中 Gateway 侧保守值；spec maxItems 10/值 100 由契约先行收紧） */
object DataQueryLimits {
    const val MAX_CONDITIONS = 20
    const val MAX_IN_VALUES = 100
    const val MAX_DEPT_FILTER = 2000
    const val MIN_CONTAINS_LENGTH = 2
    const val FUZZY_SCAN_ROW_LIMIT = 200_000L
    const val EXACT_COUNT_ROW_LIMIT = 1_000_000L
}

/** 算子×类型矩阵与值基数守卫（§2-6-2 逐项——requireWellFormed/requireOpTypeMatch 同口径） */
object DataQueryGuards {
    /** 序关系可排序列族（pg_type——information_schema data_type 值） */
    private val ORDERABLE_TYPES =
        setOf(
            "smallint",
            "integer",
            "bigint",
            "numeric",
            "real",
            "double precision",
            "date",
            "timestamp with time zone",
            "timestamp without time zone",
        )

    fun requireWellFormed(
        conditions: List<RowCondition>,
        columnTypes: Map<String, String>,
    ) {
        if (conditions.size > DataQueryLimits.MAX_CONDITIONS) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "conditions 超限：${conditions.size} > ${DataQueryLimits.MAX_CONDITIONS}",
                listOf(FieldIssue("conditions", "条件数超限")),
            )
        }
        conditions.forEach { c ->
            val pgType = columnTypes[c.field]
            requireColumn(pgType, c.field)
            requireCardinality(c)
            requireOpTypeMatch(c.op, pgType)
            if (c.op == "CONTAINS" && c.values.single().length < DataQueryLimits.MIN_CONTAINS_LENGTH) {
                throw KortexException(
                    ErrorCodes.VALIDATION_FAILED,
                    "CONTAINS 检索串过短（<${DataQueryLimits.MIN_CONTAINS_LENGTH} 字符）",
                    listOf(FieldIssue(c.field, "检索串下限")),
                )
            }
        }
    }

    /** 值基数（BETWEEN 恰二 / IN 1..100 / 其余恰一；空值拒） */
    fun requireCardinality(c: RowCondition) {
        val size = c.values.size
        val valid =
            when (c.op) {
                "BETWEEN" -> size == 2 && c.values.all { it.isNotBlank() }
                "IN" -> size in 1..DataQueryLimits.MAX_IN_VALUES && c.values.all { it.isNotBlank() }
                "HAS_ANY" -> size >= 1 && c.values.all { it.isNotBlank() }
                else -> size == 1 && c.values.single().isNotBlank()
            }
        if (!valid) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "条件值基数非法：${c.field} ${c.op}（BETWEEN 恰二 / IN 1..${DataQueryLimits.MAX_IN_VALUES} / 其余恰一，空值拒）",
                listOf(FieldIssue(c.field, "值基数非法")),
            )
        }
    }

    /** 算子×列类型矩阵（序关系须可排序列 / 文本算子须文本列；EQ/NE/IN 不限） */
    fun requireOpTypeMatch(
        op: String,
        pgType: String?,
    ) {
        when (op) {
            "GT", "GE", "LT", "LE", "BETWEEN" -> {
                if (pgType !in ORDERABLE_TYPES) {
                    throw KortexException(
                        ErrorCodes.VALIDATION_FAILED,
                        "序关系算子不可作用于非排序列：$pgType",
                        listOf(FieldIssue("op", "算子×类型不匹配")),
                    )
                }
            }

            "CONTAINS" -> {
                if (!isTextual(pgType)) {
                    throw KortexException(
                        ErrorCodes.VALIDATION_FAILED,
                        "CONTAINS 不可作用于非文本列：$pgType",
                        listOf(FieldIssue("op", "算子×类型不匹配")),
                    )
                }
            }

            "HAS_ANY" -> {
                if (!isTextual(pgType)) {
                    throw KortexException(
                        ErrorCodes.VALIDATION_FAILED,
                        "HAS_ANY 不可作用于非文本列：$pgType",
                        listOf(FieldIssue("op", "算子×类型不匹配")),
                    )
                }
            }

            else -> {
                Unit
            } // EQ/NE/IN 封闭集余项——值全参数绑定无类型约束
        }
    }

    /** text / character 家族判定（varchar 即 character varying——information_schema 口径含别名） */
    fun isTextual(pgType: String?): Boolean = pgType == "text" || pgType == "character" || pgType == "character varying"

    /** 可排序列判定（矩阵共享——schema 列 sortable 位与条件守卫同源） */
    fun isOrderable(pgType: String?): Boolean = pgType in ORDERABLE_TYPES

    private fun requireColumn(
        pgType: String?,
        field: String,
    ) {
        if (pgType == null) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "列越白名单：$field",
                listOf(FieldIssue(field, "白名单外列")),
            )
        }
    }

    /** LIKE 通配转义（\ % _ 三字符 + ESCAPE 声明在 SQL 侧——:2319 注入口径） */
    fun escapeLike(value: String): String = value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    /**
     * date-only 串绑 timestamp 展开（:2304-2310——单值午夜 00:00:00 / BETWEEN 末日 23:59:59.999999；
     * 非日期形态原样出串交参数绑定 CAST）
     */
    fun bindValueFor(
        raw: String,
        isTimestamp: Boolean,
        endOfDay: Boolean,
    ): String {
        if (!isTimestamp) return raw
        if (!DATE_ONLY.matches(raw)) return raw
        return if (endOfDay) "${raw}T23:59:59.999999" else "${raw}T00:00:00"
    }

    /** 模糊算子判定（fuzzyScan 熔断触发面——CONTAINS/HAS_ANY） */
    fun isFuzzy(op: String): Boolean = op == "CONTAINS" || op == "HAS_ANY"

    private val DATE_ONLY = Regex("^\\d{4}-\\d{2}-\\d{2}$")
}
