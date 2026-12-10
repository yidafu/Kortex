package dev.yidafu.kortex.runtime.formdata.infra.gateway

import dev.yidafu.kortex.runtime.formdata.core.query.RowCondition
import dev.yidafu.kortex.runtime.formdata.core.query.RowSort
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.sql.DataSource
import org.postgresql.util.PGobject
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component

/*
 * 动态表行级读原语（原仓 DynamicTableGateway 读段熔断族与 FROM
 * 三分支承接；JDBC 参数绑定唯一收口）：值全参数绑定 + 标识符二次校验双闸；LIKE 注入
 * 收口（\ % _ 转义 + ESCAPE 声明）；HAS_ANY 逗号令牌；date-only 串绑 timestamp 午夜/末日展开；
 * 行级参与视角下推（kx_op_log actor_key 有界子查询）；缺省序主表 id DESC / 子表 row_no ASC。
 * 熔断族判定（fuzzyScan/exactCount）与白名单/基数守卫在 core 服务层——本网关只承接 SQL 构建与执行。
 */

/** 行查询执行计划（resolveCtx + 守卫后的已验证计划——网关不复判白名单，信任 core 前置闸） */
data class RowQueryPlan(
    val tableName: String,
    /** MAIN / SUB / ASSOC / MANAGED——FROM 分支选择位 */
    val tableType: String,
    /** SUB 挂接父表（JOIN 主表取 mainRowId）；非 SUB = null */
    val parentTable: String?,
    /** 物理列类型（information_schema data_type——CAST 与 date-only 展开依据） */
    val columnTypes: Map<String, String>,
    /** 有物理 business_key 列（行界/草稿行滤/单据维度 JOIN 前提） */
    val hasBusinessKeyColumn: Boolean,
    /** 有物理 row_no 列（子表缺省序） */
    val hasRowNoColumn: Boolean,
    /** 自列投影集（映射列 + business_key + row_no——已过白名单） */
    val projectionColumns: List<String>,
    /** 条件（列白名单已验证；含 wo_ 前缀单据维度列） */
    val conditions: List<RowCondition>,
    /** 排序（≤3；白名单已验证） */
    val sorts: List<RowSort>,
    /** 行级参与视角（null = SYSTEM/机器主体不限；非空 = actor_key 自证子查询下推） */
    val viewer: String?,
    /** 部门子树过滤码集（空 = 不过滤；非空 = o.dept_code IN 下推） */
    val deptCodes: List<String>,
    val page: Int,
    val size: Int,
)

/** 行页行数据（cells 值 = 字符串化线格式——dataType 渲染解释归前端；mainRowId/rowNo 仅子行位） */
data class RowData(
    val rowId: String,
    val cells: Map<String, String>,
    val businessKey: String?,
    val mainRowId: String?,
    val rowNo: Int?,
    val primary: Boolean,
    val docStatus: String?,
)

@Component
class DataQueryGateway(
    private val dataSource: DataSource,
) {
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    companion object {
        /** 总表 JOIN 单据维度列（固定列族——label i18n 键 dataQuery.fixed.* 同名对齐归前端）*/
        val ORDER_JOINED_COLUMNS =
            listOf(
                Triple("wo_business_key", "business_key", "varchar"),
                Triple("wo_doc_status", "status", "varchar"),
                Triple("wo_priority", "priority", "varchar"),
                Triple("wo_deadline_at", "deadline_at", "timestamptz"),
                Triple("wo_started_at", "started_at", "timestamptz"),
                Triple("wo_started_by", "started_by", "varchar"),
                Triple("wo_handler_actor", "handler_actor", "varchar"),
            )

        val JOINED_ALIASES: Set<String> = ORDER_JOINED_COLUMNS.map { it.first }.toSet()

        private const val T = "t"
        private const val S = "s"
        private const val M = "m"
        private const val O = "o"

        private val DATE_ONLY = Regex("^\\d{4}-\\d{2}-\\d{2}$")
        private val IDENTIFIER = Regex("^\\w+$")
    }

    /** pg_class reltuples 估算（<0 = 估算不可得——按不熔断「宁准勿略」口径返回 null） */
    fun estimateRows(tableName: String): Long? {
        if (!identifierSafe(tableName)) return null
        val rows =
            jdbc.queryForList(
                "SELECT reltuples::bigint AS n FROM pg_class WHERE relname = ?",
                tableName,
            )
        val n = (rows.singleOrNull()?.get("n") as? Number)?.toLong() ?: return null
        return if (n < 0) null else n
    }

    /** 精确 COUNT（同 FROM/WHERE；深翻页估算顶替分流在 core 服务层） */
    @Suppress("SpreadOperator") // 绑定参数一次性构建（条件值 + 视角 + 部门集，几十量级）
    fun countRows(plan: RowQueryPlan): Long {
        val from = fromClause(plan)
        val (where, params) = whereClause(plan)
        return (
            jdbc
                .queryForList(
                    "SELECT COUNT(*) AS n $from WHERE $where",
                    *params.toTypedArray(),
                ).singleOrNull()
                ?.get("n") as? Number
        )?.toLong() ?: 0L
    }

    /** 行页（FROM 三分支 + 全 AND 条件 + 排序 tiebreaker + 分页；total 由调用方分流注入） */
    @Suppress("SpreadOperator") // 同 countRows——绑定参数一次性构建
    fun pageRows(plan: RowQueryPlan): List<RowData> {
        val from = fromClause(plan)
        val (where, params) = whereClause(plan)
        val order = orderClause(plan)
        val capped = plan.size.coerceAtLeast(0)
        val projection = projectionOf(plan)
        val sql = "SELECT $projection $from WHERE $where ORDER BY $order LIMIT $capped OFFSET ${(plan.page - 1) * capped}"
        return jdbc
            .queryForList(sql, *params.toTypedArray())
            .map { raw ->
                val cells = linkedMapOf<String, String>()
                plan.projectionColumns.forEach { col -> raw[col]?.let { v -> cells[col] = stringify(v) } }
                RowData(
                    rowId = (raw["__row_id"] as? Number)?.toString().orEmpty(),
                    cells = cells,
                    businessKey = raw["__business_key"] as? String,
                    mainRowId = (raw["__main_row_id"] as? Number)?.toString(),
                    rowNo = (raw["__row_no"] as? Number)?.toInt(),
                    primary = plan.tableType != "SUB",
                    docStatus = raw["__doc_status"] as? String,
                )
            }
    }

    // ------------------------------------------------------------ SQL 构建

    /** FROM 三分支（MAIN/ASSOC LEFT JOIN 保草稿行可见 / SUB JOIN 父表 / 裸表无边无维度列）*/
    private fun fromClause(plan: RowQueryPlan): String {
        val t = quote(plan.tableName)
        return when {
            plan.tableType == "SUB" && plan.parentTable != null -> {
                "FROM $t $S JOIN ${quote(plan.parentTable)} $M ON $S.business_key = $M.business_key" +
                    " LEFT JOIN kx_work_order $O ON $M.business_key = $O.business_key"
            }

            plan.hasBusinessKeyColumn -> {
                "FROM $t $T LEFT JOIN kx_work_order $O ON $T.business_key = $O.business_key"
            }

            else -> {
                "FROM $t $T"
            }
        }
    }

    private fun projectionOf(plan: RowQueryPlan): String {
        val own = if (plan.tableType == "SUB") S else T
        val parts = mutableListOf("$own.id AS __row_id")
        if (plan.hasBusinessKeyColumn) {
            parts.add("$own.business_key AS __business_key")
            ORDER_JOINED_COLUMNS.forEach { (alias, physical, _) -> parts.add("$O.$physical AS $alias") }
            parts.add("$O.status AS __doc_status")
        }
        if (plan.tableType == "SUB" && plan.parentTable != null) parts.add("$M.id AS __main_row_id")
        if (plan.tableType == "SUB" && plan.hasRowNoColumn) parts.add("$own.row_no AS __row_no")
        plan.projectionColumns.forEach { col -> parts.add("$own.${quote(col)} AS ${quote(col)}") }
        return parts.joinToString(", ")
    }

    /** WHERE（全 AND 条件 + 参与视角子查询 + 部门子树 IN + 草稿行不可见） */
    private fun whereClause(plan: RowQueryPlan): Pair<String, MutableList<Any?>> {
        val own = if (plan.tableType == "SUB") S else T
        val clauses = mutableListOf<String>()
        val params = mutableListOf<Any?>()
        plan.conditions.forEach { c ->
            val isJoined = c.field in JOINED_ALIASES
            if (isJoined && !plan.hasBusinessKeyColumn) return@forEach // 裸表无单据维度——条件不可达（schema 已不含）
            val physical = if (isJoined) physicalOf(c.field) else c.field
            val pgType = if (isJoined) typeOf(c.field) else plan.columnTypes[c.field]
            clauses.add(conditionSql(if (isJoined) O else own, physical, c.op, c.values, pgType, params))
        }
        if (plan.viewer != null && plan.hasBusinessKeyColumn) {
            val anchor = if (plan.tableType == "SUB") M else T
            clauses.add("EXISTS (SELECT 1 FROM kx_op_log p WHERE p.business_key = $anchor.business_key AND p.actor_key = ?)")
            params.add(plan.viewer)
        }
        if (plan.deptCodes.isNotEmpty() && plan.hasBusinessKeyColumn) {
            clauses.add("$O.dept_code IN (${plan.deptCodes.joinToString(", ") { "?" }})")
            params.addAll(plan.deptCodes)
        }
        if (plan.hasBusinessKeyColumn) {
            val anchor = if (plan.tableType == "SUB") S else T
            clauses.add("$anchor.business_key IS NOT NULL") // 草稿行恒不可见（原仓 :1999 空滤承接）
        }
        if (clauses.isEmpty()) clauses.add("TRUE")
        return Pair(clauses.joinToString(" AND "), params)
    }

    /** ORDER BY（缺省序 + 显式排序恒追加 id tiebreaker——缺省序行）*/
    private fun orderClause(plan: RowQueryPlan): String {
        val own = if (plan.tableType == "SUB") S else T
        val subDefault = plan.tableType == "SUB" && plan.hasRowNoColumn
        val tiebreak =
            if (subDefault) {
                "$own.row_no ASC, $own.id ASC"
            } else {
                "$own.id ${if (plan.tableType == "SUB") "ASC" else "DESC"}"
            }
        val explicit =
            plan.sorts.map { s ->
                val isJoined = s.field in JOINED_ALIASES
                val physical = if (isJoined) physicalOf(s.field) else s.field
                "${
                    if (isJoined) O else own
                }.${quote(physical)} ${if (s.descending) "DESC" else "ASC"}"
            }
        return (explicit + tiebreak).joinToString(", ")
    }

    /** 单条件 SQL（算子封闭十值——值全参数绑定 + CAST 与 date-only 展开按物理类型；params = 可变收集器封闭签名） */
    @Suppress("LongParameterList") // 条件 SQL 构建封闭签名（alias/column/op/values/pgType/params）——拆对象只加解包噪音
    private fun conditionSql(
        alias: String,
        column: String,
        op: String,
        values: List<String>,
        pgType: String?,
        params: MutableList<Any?>,
    ): String {
        val col = "$alias.${quote(column)}"
        val isTs = pgType?.startsWith("timestamp") == true
        return when (op) {
            "EQ" -> {
                params.add(values.single())
                "$col = ${placeholder(pgType)}"
            }

            "NE" -> {
                params.add(values.single())
                "$col <> ${placeholder(pgType)}"
            }

            "CONTAINS" -> {
                params.add("%${escapeLike(values.single())}%")
                "$col LIKE ? ESCAPE '\\'"
            }

            "GT" -> {
                params.add(expandDateOnly(values.single(), isTs))
                "$col > ${placeholder(pgType)}"
            }

            "GE" -> {
                params.add(expandDateOnly(values.single(), isTs))
                "$col >= ${placeholder(pgType)}"
            }

            "LT" -> {
                params.add(expandDateOnly(values.single(), isTs))
                "$col < ${placeholder(pgType)}"
            }

            "LE" -> {
                params.add(expandDateOnly(values.single(), isTs))
                "$col <= ${placeholder(pgType)}"
            }

            "BETWEEN" -> {
                params.add(expandDateOnly(values[0], isTs))
                params.add(expandDateOnly(values[1], isTs, endOfDay = true))
                "$col BETWEEN ${placeholder(pgType)} AND ${placeholder(pgType)}"
            }

            "IN" -> {
                values.forEach { params.add(it) }
                "$col IN (${values.joinToString(", ") { placeholder(pgType) }})"
            }

            "HAS_ANY" -> {
                val arms =
                    values.map { v ->
                        params.add("%,${escapeLike(v)},%")
                        "(',' || $col || ',') LIKE ? ESCAPE '\\'"
                    }
                "(${arms.joinToString(" OR ")})"
            }

            else -> {
                error("未知算子：$op（封闭十值矩阵外——core 守卫前置）")
            }
        }
    }

    /** 值绑定（date-only 串绑 timestamp 午夜/末日展开——:2304-2310；UTC 锚 OffsetDateTime 直绑，
     *  免会话时区漂移——原仓 toUtcOffsetNN 同口径 UTC 对齐） */
    private fun expandDateOnly(
        raw: String,
        isTimestamp: Boolean,
        endOfDay: Boolean = false,
    ): Any {
        if (!isTimestamp || !DATE_ONLY.matches(raw)) return raw
        val date = LocalDate.parse(raw)
        return if (endOfDay) {
            OffsetDateTime.of(date, LocalTime.of(23, 59, 59, 999_999_000), ZoneOffset.UTC)
        } else {
            OffsetDateTime.of(date, LocalTime.MIDNIGHT, ZoneOffset.UTC)
        }
    }

    private fun escapeLike(value: String): String = value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    /** 参数占位（数值族/时间族显式 CAST——PG 严格类型无隐式转换；DynamicTableGateway.placeholderOf 同源口径） */
    private fun placeholder(pgType: String?): String =
        when (pgType) {
            "smallint", "integer", "bigint", "numeric", "real", "double precision" -> "CAST(? AS numeric)"
            "timestamp with time zone", "timestamp without time zone" -> "CAST(? AS timestamptz)"
            else -> "?"
        }

    private fun physicalOf(alias: String): String = ORDER_JOINED_COLUMNS.first { it.first == alias }.second

    private fun typeOf(alias: String): String = ORDER_JOINED_COLUMNS.first { it.first == alias }.third

    private fun stringify(value: Any): String =
        when (value) {
            is PGobject -> value.value.orEmpty()
            is ByteArray -> String(value)
            else -> value.toString()
        }

    private fun quote(identifier: String): String = "\"${identifier.replace("\"", "\"\"")}\""

    /** 标识符二次校验（\w+ 闭集——pg_class 估算与 FROM 表名注入双闸之二） */
    internal fun identifierSafe(name: String): Boolean = name.matches(IDENTIFIER)
}
