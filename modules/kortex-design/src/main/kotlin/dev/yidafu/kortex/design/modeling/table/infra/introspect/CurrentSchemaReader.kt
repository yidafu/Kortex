package dev.yidafu.kortex.design.modeling.table.infra.introspect

import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.modeling.table.core.LiveColumn
import dev.yidafu.kortex.design.modeling.table.core.LiveIndex
import dev.yidafu.kortex.design.modeling.table.core.LiveStructure
import java.sql.Connection
import javax.sql.DataSource
import org.springframework.stereotype.Component

/*
 * live 库结构读取器（diff / 执行后再比对 / drift 检测三方共用；M04 CurrentSchemaReader 承接）：
 * 经 information_schema / pg_catalog 只读探查（连接默认 schema）。
 */

@Component
class CurrentSchemaReader(
    private val dataSource: DataSource,
) {
    fun read(tableName: String): LiveStructure {
        dataSource.connection.use { conn ->
            val exists = tableExists(conn, tableName)
            if (!exists) return LiveStructure(exists = false)
            return LiveStructure(
                exists = true,
                columns = readColumns(conn, tableName),
                indexes = readIndexes(conn, tableName),
            )
        }
    }

    private fun tableExists(
        conn: Connection,
        tableName: String,
    ): Boolean =
        conn
            .prepareStatement(
                """
                SELECT EXISTS (
                    SELECT 1 FROM information_schema.tables
                    WHERE table_schema = current_schema() AND table_name = ?
                )
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, tableName)
                ps.executeQuery().use { rs -> rs.next() && rs.getBoolean(1) }
            }

    private fun readColumns(
        conn: Connection,
        tableName: String,
    ): List<LiveColumn> {
        val columns = mutableListOf<LiveColumn>()
        conn
            .prepareStatement(
                """
                SELECT column_name, data_type,
                       character_maximum_length, numeric_precision, numeric_scale, is_nullable
                FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = ?
                ORDER BY ordinal_position
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, tableName)
                ps.executeQuery().use { rs ->
                    while (rs.next()) {
                        // 调色板外类型（exotic）跳过——diff 域仅覆盖 11 值可映射列
                        val parsed = parseType(rs.getString("data_type")) ?: continue
                        // 整型族规范化：information_schema 对 smallint/int/bigint 也填
                        // numeric_precision（10/19 等）——调色板整型无参数位，置 null 防污染 spec 比较
                        val rawPrecision = rs.getInt("numeric_precision").takeIf { !rs.wasNull() }
                        val rawScale = rs.getInt("numeric_scale").takeIf { !rs.wasNull() }
                        val (precision, scale) =
                            when (parsed) {
                                PgColumnType.SMALLINT, PgColumnType.INT, PgColumnType.BIGINT -> null to null
                                else -> rawPrecision to rawScale
                            }
                        columns.add(
                            LiveColumn(
                                columnName = rs.getString("column_name"),
                                columnType = parsed,
                                length = rs.getInt("character_maximum_length").takeIf { !rs.wasNull() },
                                precision = precision,
                                scale = scale,
                                nullable = rs.getString("is_nullable") == "YES",
                            ),
                        )
                    }
                }
            }
        return columns
    }

    private fun readIndexes(
        conn: Connection,
        tableName: String,
    ): List<LiveIndex> {
        val indexes = mutableListOf<LiveIndex>()
        conn
            .prepareStatement(
                """
                SELECT i.relname AS index_name, ix.indisunique AS is_unique,
                       array_agg(a.attname ORDER BY a.attnum) AS columns
                FROM pg_class t
                JOIN pg_index ix ON ix.indrelid = t.oid
                JOIN pg_class i ON i.oid = ix.indexrelid
                JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = ANY(ix.indkey)
                JOIN pg_namespace n ON n.oid = t.relnamespace
                WHERE n.nspname = current_schema() AND t.relname = ?
                GROUP BY i.relname, ix.indisunique
                ORDER BY i.relname
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, tableName)
                ps.executeQuery().use { rs ->
                    while (rs.next()) {
                        indexes.add(
                            LiveIndex(
                                indexName = rs.getString("index_name"),
                                unique = rs.getBoolean("is_unique"),
                                columns = (rs.getArray("columns").array as Array<*>).map { it.toString() },
                            ),
                        )
                    }
                }
            }
        return indexes
    }

    /** information_schema 类型 → 调色板（11 值外返回 null = 非 diff 域列） */
    internal fun parseType(dataType: String): PgColumnType? =
        when (dataType) {
            "character varying" -> PgColumnType.VARCHAR
            "text" -> PgColumnType.TEXT
            "smallint" -> PgColumnType.SMALLINT
            "integer" -> PgColumnType.INT
            "bigint" -> PgColumnType.BIGINT
            "numeric" -> PgColumnType.DECIMAL
            "boolean" -> PgColumnType.BOOLEAN
            "date" -> PgColumnType.DATE
            "timestamp with time zone" -> PgColumnType.TIMESTAMPTZ
            "timestamp without time zone" -> PgColumnType.TIMESTAMP
            "jsonb" -> PgColumnType.JSONB
            else -> null
        }
}
