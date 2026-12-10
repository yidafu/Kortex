package dev.yidafu.kortex.design.modeling.form.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_form_field_binding 表单字段↔列绑定（R6 换轨：语义承原仓 kx_field_mapping，裁 direction/transform_rule
 * 全绑定 = 恒双向，字段级转换由接管双载体 E1/E2 承载，换轨清单）。
 * 声明行哨兵（设计器选表落库）：主表 field_key="" + column_name=""；subtable 容器 field_key=<容器键> + column_name=""。
 * 声明行只作设计态表组声明，发布快照 / 运行态表组装载 / 绑定完备性校验均以 column_name 非空为列绑定判据。
 * 2026-11-12 P6.2 提前批落表 + 影响面反查读面；saveBindings 写面与 /forms/{formKey}/bindings 端点
 * 随表单子域（A2/C1）批次启用——form_key 实体（kx_form_def）落码前不开端点。
 */

object FieldBindingTable : LongIdTable("kx_form_field_binding"), AuditColumns {
    val formKey = varchar("form_key", 64)
    val fieldKey = varchar("field_key", 64)
    val dataTable = varchar("table_name", 63)
    val columnName = varchar("column_name", 63)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_field_binding", formKey, fieldKey)
        index(customIndexName = "idx_field_binding_table", isUnique = false, dataTable)
    }
}

data class FieldBindingRow(
    val id: Long,
    val formKey: String,
    val fieldKey: String,
    val tableName: String,
    val columnName: String,
) {
    /** 整表声明行（主表 fieldKey="" / subtable 容器 columnName=""）——发布快照/校验/影响面须排除 */
    val isDeclaration: Boolean get() = columnName.isEmpty()

    companion object {
        fun of(r: ResultRow): FieldBindingRow =
            FieldBindingRow(
                id = r[FieldBindingTable.id].value,
                formKey = r[FieldBindingTable.formKey],
                fieldKey = r[FieldBindingTable.fieldKey],
                tableName = r[FieldBindingTable.dataTable],
                columnName = r[FieldBindingTable.columnName],
            )
    }
}
