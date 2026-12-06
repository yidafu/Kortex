package dev.yidafu.kortex.runtime.formdata.infra.gateway

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.runtime.api.PortRowOp
import javax.sql.DataSource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import org.postgresql.util.PGobject
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component

/*
 * 动态表 SQL 原语（§4.3-23 三分之一——业务动态表无静态 ORM，JDBC 参数绑定唯一收口，AGENTS 规则 7）：
 * 行原语全部强制单据行界 B1（WHERE business_key 谓词——他单行 = 40490）；列白名单闸（管控列
 * id/business_key 写硬拒）；事务随调用方（JdbcTemplate 经 DataSourceUtils 连接 = Spring 编排事务）。
 * 值过界：JsonPrimitive 标量原生绑定、对象/数组 → jsonb PGobject、null → SQL NULL。
 */

/** 行变更（审计 diff 载体——与 kx_form_data_change 列级前后值同构） */
data class ColumnDiff(
    val table: String,
    val rowKey: Long,
    val column: String,
    val before: String?,
    val after: String?,
)

@Component
class DynamicTableGateway(
    private val dataSource: DataSource,
) {
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    /** 读单行（B1 谓词；返回 id → 列值集 + 声明乐观锁值） */
    fun findRow(
        schema: MemberTableSchema,
        businessKey: String,
        rowId: Long,
    ): Pair<Long, JsonObject>? {
        requireLinkColumn(schema)
        val cols = listOf("id") + schema.columns.toList().sorted()
        val selectList = cols.joinToString(", ") { quote(it) } + if (schema.hasVersionColumn) ", " + quote("version_no") else ""
        val rows =
            jdbc.queryForList(
                "SELECT $selectList FROM ${quote(schema.table)} WHERE ${quote("id")} = ? AND ${quote("business_key")} = ?",
                rowId,
                businessKey,
            )
        val row = rows.singleOrNull() ?: return null
        val id = (row["id"] as Number).toLong()
        return id to cellsOf(row, cols.drop(1))
    }

    /** 行查询（B1 + conditions 全 AND + sorts；limit 钳制 1..MAX） */
    @Suppress("SpreadOperator") // 参数绑定数组一次性构建（行数 = 列数+条件值，个位数量级）
    fun queryRows(
        schema: MemberTableSchema,
        businessKey: String,
        conditions: List<Triple<String, String, List<String>>>,
        sorts: List<Pair<String, Boolean>>,
        limit: Int,
    ): List<Pair<Long, JsonObject>> {
        requireLinkColumn(schema)
        conditions.forEach { (column, _, _) -> requireColumn(schema, column) }
        sorts.forEach { (column, _) -> requireColumn(schema, column) }
        val cols = listOf("id") + schema.columns.toList().sorted()
        val selectList = cols.joinToString(", ") { quote(it) }
        val where = StringBuilder("${quote("business_key")} = ?")
        val params = mutableListOf<Any?>(businessKey)
        conditions.forEach { (column, op, values) ->
            where.append(" AND ").append(
                schema.conditionSql(
                    column,
                    dev.yidafu.kortex.runtime.api.PortRowOp
                        .valueOf(op),
                    values,
                    params,
                ),
            )
        }
        val order =
            if (sorts.isEmpty()) {
                quote("id")
            } else {
                sorts.joinToString(", ") { (column, desc) -> "${quote(column)}${if (desc) " DESC" else ""}" }
            }
        val capped = limit.coerceIn(1, 1000)
        return jdbc
            .queryForList(
                "SELECT $selectList FROM ${quote(schema.table)} WHERE $where ORDER BY $order LIMIT $capped",
                *params.toTypedArray(),
            ).map { row -> (row["id"] as Number).toLong() to cellsOf(row, cols.drop(1)) }
    }

    /** 插行（cells 列须在白名单；链接列由本方法自盖——外部不可写）；返回生成 id 与审计 diff */
    @Suppress("SpreadOperator") // 同上——绑定列个位数量级
    fun insertRow(
        schema: MemberTableSchema,
        businessKey: String,
        cells: JsonObject,
    ): Pair<Long, List<ColumnDiff>> {
        requireLinkColumn(schema)
        val writable = writableCells(schema, cells)
        val columns = writable.keys.toList() + "business_key"
        val placeholders = columns.joinToString(", ") { if (it == "business_key") "?" else schema.placeholderOf(it) }
        val params = writable.values.toMutableList<Any?>().also { it.add(businessKey) }
        val id =
            jdbc
                .queryForList(
                    "INSERT INTO ${quote(
                        schema.table,
                    )} (${columns.joinToString(", ") { quote(it) }}) VALUES ($placeholders) RETURNING ${quote("id")}",
                    Long::class.java,
                    *params.toTypedArray(),
                ).singleOrNull() ?: error("INSERT 未返回 id")
        val diffs =
            cells.entries.filter { writable.containsKey(it.key) }.map { (column, value) ->
                ColumnDiff(schema.table, id, column, null, value.stringify())
            }
        return id to diffs
    }

    /** 更新行（B1 + 可选 CAS；返回 diff——行缺失 40490 / CAS 失配 40902） */
    @Suppress("SpreadOperator") // 参数绑定数组一次性构建（列数 = 绑定列数，个位数量级）
    fun updateRow(
        schema: MemberTableSchema,
        businessKey: String,
        rowId: Long,
        cells: JsonObject,
        expectedVersionNo: Long?,
    ): List<ColumnDiff> {
        requireLinkColumn(schema)
        val existing =
            findRow(schema, businessKey, rowId) ?: throw KortexException(ErrorCodes.WO_NOT_FOUND, "行不存在或越界：${schema.table}#$rowId")
        val writable = writableCells(schema, cells)
        if (writable.isEmpty()) return emptyList()
        val sets = writable.keys.map { "${quote(it)} = ${schema.placeholderOf(it)}" }.toMutableList()
        val params = writable.values.toMutableList<Any?>()
        if (schema.hasVersionColumn) {
            if (expectedVersionNo != null) {
                // CAS：锁期望值 +1（单一赋值——增量与锁值并存会双赋值同列被 PG 拒）
                sets.add("${quote("version_no")} = ?")
                params.add(expectedVersionNo + 1)
            } else {
                sets.add("${quote("version_no")} = ${quote("version_no")} + 1")
            }
        }
        val casClause = if (expectedVersionNo != null && schema.hasVersionColumn) " AND ${quote("version_no")} = ?" else ""
        val updated =
            jdbc.update(
                "UPDATE ${quote(
                    schema.table,
                )} SET ${sets.joinToString(", ")} WHERE ${quote("id")} = ? AND ${quote("business_key")} = ?$casClause",
                *params
                    .also {
                        it.add(rowId)
                        it.add(businessKey)
                        if (casClause.isNotEmpty()) it.add(expectedVersionNo)
                    }.toTypedArray(),
            )
        if (updated == 0) {
            throw if (expectedVersionNo != null && schema.hasVersionColumn) {
                KortexException(ErrorCodes.VERSION_CONFLICT, "行乐观锁失配：${schema.table}#$rowId")
            } else {
                KortexException(ErrorCodes.WO_NOT_FOUND, "行不存在或越界：${schema.table}#$rowId")
            }
        }
        return writable.keys.map { column ->
            ColumnDiff(schema.table, rowId, column, existing.second[column]?.stringify(), cells[column]?.stringify())
        }
    }

    /** 删行（声明逻辑删列 = 逻辑删，否则物理删；B1 谓词；行缺失 40490） */
    fun deleteRow(
        schema: MemberTableSchema,
        businessKey: String,
        rowId: Long,
    ): List<ColumnDiff> {
        requireLinkColumn(schema)
        val existing =
            findRow(schema, businessKey, rowId) ?: throw KortexException(ErrorCodes.WO_NOT_FOUND, "行不存在或越界：${schema.table}#$rowId")
        val sql =
            if (schema.hasDeletedColumn) {
                "UPDATE ${quote(schema.table)} SET ${quote("deleted")} = TRUE WHERE ${quote("id")} = ? AND ${quote("business_key")} = ?"
            } else {
                "DELETE FROM ${quote(schema.table)} WHERE ${quote("id")} = ? AND ${quote("business_key")} = ?"
            }
        jdbc.update(sql, rowId, businessKey)
        return existing.second.map { (column, value) -> ColumnDiff(schema.table, rowId, column, value.stringify(), null) }
    }

    /** 主行 id 探查（upsert 锚——主表行按 business_key 单行语义） */
    fun findMainRowId(
        schema: MemberTableSchema,
        businessKey: String,
    ): Long? {
        requireLinkColumn(schema)
        val ids =
            jdbc.queryForList(
                "SELECT ${quote("id")} FROM ${quote(schema.table)} WHERE ${quote("business_key")} = ? ORDER BY ${quote("id")} LIMIT 1",
                businessKey,
            )
        return (ids.singleOrNull()?.get("id") as? Number)?.toLong()
    }

    // ------------------------------------------------------------ 内部原语

    private fun requireLinkColumn(schema: MemberTableSchema) {
        if (!schema.hasBusinessKeyColumn) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "成员表 ${schema.table} 未声明 business_key 链接列——行原语不可用（建模声明列口径）",
            )
        }
    }

    /** 管控列闸：id/business_key/version_no/deleted 写硬拒（§4.3-22——列白名单外的也拒） */
    private fun writableCells(
        schema: MemberTableSchema,
        cells: JsonObject,
    ): Map<String, Any?> =
        cells.entries.associate { (column, value) ->
            requireColumn(schema, column)
            if (column in MANAGED_COLUMNS) {
                throw KortexException(ErrorCodes.VALIDATION_FAILED, "管控列写硬拒：$column（${schema.table}）")
            }
            column to bindValue(value)
        }

    private companion object {
        /** 管控列集（§4.3-22 双闸——id 主键/链接列/声明乐观锁列/声明逻辑删列） */
        val MANAGED_COLUMNS = setOf("id", "business_key", "version_no", "deleted")

        /** 数值族物理类型（比较算子参数 CAST 依据——information_schema data_type 值） */
        val NUMERIC_TYPES = setOf("numeric", "integer", "bigint", "smallint", "real", "double precision")
    }

    private fun requireColumn(
        schema: MemberTableSchema,
        column: String,
    ) {
        if (column !in schema.columns) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "列越白名单：$column（${schema.table}）")
        }
    }

    private fun MemberTableSchema.conditionSql(
        column: String,
        op: dev.yidafu.kortex.runtime.api.PortRowOp,
        values: List<String>,
        params: MutableList<Any?>,
    ): String {
        val col = quote(column)

        // 比较算子参数按列物理类型 CAST（与写占位同源——PG 严格类型无隐式转换）
        fun ph(): String = placeholderOf(column)
        // 算子值域由 PortRowOp 枚举封闭（穷尽 when——未知算子在类型面不可达）
        return when (op) {
            PortRowOp.EQ -> {
                "$col = ${ph()}".also { params.add(values.single()) }
            }

            PortRowOp.NE -> {
                "$col <> ${ph()}".also { params.add(values.single()) }
            }

            PortRowOp.CONTAINS -> {
                "$col LIKE ?".also { params.add("%${values.single()}%") }
            }

            PortRowOp.GT -> {
                "$col > ${ph()}".also { params.add(values.single()) }
            }

            PortRowOp.GE -> {
                "$col >= ${ph()}".also { params.add(values.single()) }
            }

            PortRowOp.LT -> {
                "$col < ${ph()}".also { params.add(values.single()) }
            }

            PortRowOp.LE -> {
                "$col <= ${ph()}".also { params.add(values.single()) }
            }

            PortRowOp.BETWEEN -> {
                "$col BETWEEN ${ph()} AND ${ph()}".also {
                    params.add(values[0])
                    params.add(values[1])
                }
            }

            PortRowOp.IN -> {
                "$col IN (${values.joinToString(", ") { "?" }})".also { params.addAll(values) }
            }

            PortRowOp.HAS_ANY -> {
                "(${values.joinToString(" OR ") { "$col::text LIKE ?" }})".also {
                    params.addAll(
                        values.map { v ->
                            "%$v%"
                        },
                    )
                }
            }
        }
    }

    private fun cellsOf(
        row: Map<String, Any?>,
        columns: List<String>,
    ): JsonObject = JsonObject(columns.associateWith { column -> jdbcValue(row[column]) })

    internal fun jdbcValue(value: Any?): JsonElement =
        when (value) {
            null -> {
                JsonNull
            }

            is Number -> {
                JsonPrimitive(value)
            }

            is Boolean -> {
                JsonPrimitive(value)
            }

            is java.sql.Timestamp -> {
                JsonPrimitive(value.toInstant().toString())
            }

            is java.time.OffsetDateTime -> {
                JsonPrimitive(value.toString())
            }

            is PGobject -> {
                kotlinx.serialization.json.Json
                    .parseToJsonElement(value.value ?: "null")
            }

            else -> {
                JsonPrimitive(value.toString())
            }
        }

    internal fun bindValue(value: JsonElement): Any? =
        when (value) {
            is JsonNull -> {
                null
            }

            is JsonPrimitive -> {
                when {
                    value.isString -> value.content
                    value.booleanOrNull != null -> value.booleanOrNull
                    value.longOrNull != null -> value.longOrNull
                    else -> value.content.toDoubleOrNull() ?: value.content
                }
            }

            is JsonObject, is JsonArray -> {
                PGobject().apply {
                    type = "jsonb"
                    this.value = value.toString()
                }
            }
        }

    private fun JsonElement.stringify(): String? =
        when (this) {
            is JsonNull -> null
            else -> toString()
        }

    internal fun quote(identifier: String): String = "\"${identifier.replace("\"", "\"\"")}\""

    /** 写占位符（按列物理类型 CAST——PG 严格类型：varchar 参数无隐式转 numeric/timestamptz/boolean；jsonb 由 PGobject 自带类型） */
    internal fun MemberTableSchema.placeholderOf(column: String): String =
        when (columnTypes[column]) {
            in NUMERIC_TYPES -> "CAST(? AS numeric)"
            "timestamp with time zone", "timestamp without time zone" -> "CAST(? AS timestamptz)"
            "boolean" -> "CAST(? AS boolean)"
            else -> "?"
        }
}
