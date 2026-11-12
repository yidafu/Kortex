package dev.yidafu.kortex.runtime.formdata.infra.gateway

import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import javax.sql.DataSource
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component

/*
 * 表组 schema 装载（§4.3-23 三分之二）：成员表集 + 列白名单 + 管控列能力（一次性装载，
 * 调用方随提交事务持有）。K2 R6 物理现实适配（落地注记）：动态表由表建模器建表——平台仅注入
 * id 主键列，business_key/version_no/deleted 为建模声明列（ wo_alarm_record 形态）；管控列
 * 集按「声明即能力」降级：CAS 与逻辑删仅在表声明对应列时生效，未声明 = 物理删/无 CAS。
 * 白名单 = 本表单绑定列 ∪ 链接列 business_key（仅网关自盖，外部 cells 不可写）。
 */

/** 成员表 schema（列白名单 + 管控列能力 + 列类型投影） */
data class MemberTableSchema(
    val table: String,
    /** 绑定列白名单（含跨字段并集；id 与链接列由网关管控不进白名单） */
    val columns: Set<String>,
    /** 列物理类型（information_schema data_type——数值族比较算子的参数 CAST 依据） */
    val columnTypes: Map<String, String> = emptyMap(),
    /** 声明乐观锁列能力（CAS 可用） */
    val hasVersionColumn: Boolean,
    /** 声明逻辑删列能力 */
    val hasDeletedColumn: Boolean,
    /** 物理存在 business_key 链接列（行界 B1 谓词依赖——无此列的成员表行原语不可用） */
    val hasBusinessKeyColumn: Boolean,
)

/** 表组 schema（成员表集 + 主/子表结构投影 + 字段→列映射） */
data class TableGroupSchema(
    val members: Map<String, MemberTableSchema>,
    /** 主表集（无父字段绑定所在表——主行 upsert 锚） */
    val mainTables: Set<String>,
    /** 子表容器 → 子表名（两层，发布校验 #7 保证） */
    val subtableOf: Map<String, String>,
    /** 字段 → (表, 列)（树组装反向投影源） */
    val fieldColumns: Map<String, Pair<String, String>>,
    /** 主字段键集（parentFieldKey = null 的绑定字段） */
    val mainFieldKeys: Set<String>,
    /** 子表容器 → 子字段键集 */
    val subtableChildren: Map<String, List<String>>,
) {
    fun memberOf(table: String): MemberTableSchema? = members[table]

    /** 越域即拒（§4.3-22 读写域 = 本表组成员表白名单） */
    fun requireMember(table: String): MemberTableSchema = memberOf(table) ?: throw IllegalArgumentException("越域表：$table（不在本表单绑定表组内）")
}

@Component
class TableGroupSchemaLoader(
    private val dataSource: DataSource,
) {
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    /** 按发布快照装载表组（物理列来自 information_schema——运行时映射，不依赖设计域模块） */
    fun load(snapshot: PublishedSnapshot): TableGroupSchema {
        val bindingByField = snapshot.bindings.associateBy { it.fieldKey }
        val fieldByKey = snapshot.fields.associateBy { it.fieldKey }
        val mainTables = mutableSetOf<String>()
        val subtableOf = mutableMapOf<String, String>()
        val columnsByTable = mutableMapOf<String, MutableSet<String>>()
        val fieldColumns = mutableMapOf<String, Pair<String, String>>()
        val mainFieldKeys = mutableSetOf<String>()
        val subtableChildren = mutableMapOf<String, MutableList<String>>()
        snapshot.fields.forEach { field ->
            val binding = bindingByField[field.fieldKey] ?: return@forEach
            columnsByTable.getOrPut(binding.tableName) { mutableSetOf() }.add(binding.columnName)
            fieldColumns[field.fieldKey] = binding.tableName to binding.columnName
            val parent = field.parentFieldKey
            if (parent == null) {
                mainTables.add(binding.tableName)
                mainFieldKeys.add(field.fieldKey)
            } else {
                val container = fieldByKey[parent]
                if (container != null && container.dataType == "subtable") {
                    subtableOf[parent] = binding.tableName
                    subtableChildren.getOrPut(parent) { mutableListOf() }.add(field.fieldKey)
                }
            }
        }
        val physical = physicalColumns(columnsByTable.keys)
        val members =
            columnsByTable
                .map { (table, cols) ->
                    val phys = physical[table].orEmpty()
                    table to
                        MemberTableSchema(
                            table = table,
                            columns = cols,
                            columnTypes = phys,
                            hasVersionColumn = "version_no" in phys,
                            hasDeletedColumn = "deleted" in phys,
                            hasBusinessKeyColumn = "business_key" in phys,
                        )
                }.toMap()
        return TableGroupSchema(
            members = members,
            mainTables = mainTables,
            subtableOf = subtableOf,
            fieldColumns = fieldColumns,
            mainFieldKeys = mainFieldKeys,
            subtableChildren = subtableChildren,
        )
    }

    /** 物理列集（information_schema——列名 → data_type；public schema） */
    @Suppress("SpreadOperator") // 表名集动态 IN 参数——成员表数 = 表单绑定表数（个位数），拷贝代价可忽略
    private fun physicalColumns(tables: Set<String>): Map<String, Map<String, String>> =
        if (tables.isEmpty()) {
            emptyMap()
        } else {
            val placeholders = tables.joinToString(",") { "?" }
            val rows =
                jdbc.queryForList(
                    "SELECT table_name, column_name, data_type FROM information_schema.columns WHERE table_schema = 'public' AND table_name IN ($placeholders)",
                    *tables.toTypedArray(),
                )
            rows.groupBy({ it["table_name"] as String }).mapValues { (_, rs) ->
                rs.associate {
                    it["column_name"] as String to
                        it["data_type"] as String
                }
            }
        }
}
