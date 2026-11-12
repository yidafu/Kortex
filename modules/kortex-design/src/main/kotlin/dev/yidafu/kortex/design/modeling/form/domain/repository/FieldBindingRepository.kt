package dev.yidafu.kortex.design.modeling.form.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.design.modeling.form.domain.table.FieldBindingRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FieldBindingTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Component

/*
 * 绑定仓（R6 换轨 kx_form_field_binding；P6.2 提前批 = 反查读面，写面随 A2 启用——
 * 全量替换语义：deleteByFormKey + 逐条 insert，uk(form_key, field_key) 兜底行内重复）。
 */
@Component
class FieldBindingRepository {
    fun listByTableName(tableName: String): List<FieldBindingRow> =
        FieldBindingTable
            .selectAll()
            .where { FieldBindingTable.dataTable eq tableName }
            .map(FieldBindingRow::of)

    fun listByFormKey(formKey: String): List<FieldBindingRow> =
        FieldBindingTable
            .selectAll()
            .where { FieldBindingTable.formKey eq formKey }
            .map(FieldBindingRow::of)

    fun deleteByFormKey(formKey: String) {
        FieldBindingTable.deleteWhere { FieldBindingTable.formKey eq formKey }
    }

    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（actor/now 由 core 传入——表建模批同款口径）
    fun insert(
        formKey: String,
        fieldKey: String,
        tableName: String,
        columnName: String,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        FieldBindingTable
            .insert {
                it[FieldBindingTable.formKey] = formKey
                it[FieldBindingTable.fieldKey] = fieldKey
                it[FieldBindingTable.dataTable] = tableName
                it[FieldBindingTable.columnName] = columnName
                it.stampCreated(FieldBindingTable, actor, now)
            }.let { checkNotNull(it)[FieldBindingTable.id].value }

    fun deleteAllForTest(formKeys: Collection<String>) {
        if (formKeys.isEmpty()) return
        FieldBindingTable.deleteWhere { FieldBindingTable.formKey inList formKeys }
    }
}
