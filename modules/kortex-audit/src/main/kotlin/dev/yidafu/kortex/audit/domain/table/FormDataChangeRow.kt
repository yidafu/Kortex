package dev.yidafu.kortex.audit.domain.table

import dev.yidafu.kortex.common.db.table.FormDataChangeTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow

/*
 * kx_form_data_change 行载体（纯数据；唯一持久化接触点 = 伴生 [of]）。
 * Table 权威对象 = common PlatformTables.FormDataChangeTable（C2 收编定案——runtime 写接管审计壳
 * 与审计域读面双消费的平台表，域间零依赖裁定下唯一权威落 common；本域原过渡对象已删，
 * 列集/索引/主键与 V3 建表逐项核对一致零偏离）。
 */

/** kx_form_data_change 行载体（纯数据；唯一持久化接触点 = 伴生 [of]） */
data class FormDataChangeRow(
    val id: Long,
    val tenantId: String,
    val opLogId: Long,
    val businessKey: String,
    val tableName: String,
    val rowKey: String,
    val parentRowKey: String?,
    val columnName: String,
    val fieldPath: String?,
    val fieldLabel: String?,
    val changeType: String,
    val beforeValue: String?,
    val afterValue: String?,
    val masked: Boolean,
    val createTime: OffsetDateTime,
) {
    companion object {
        fun of(row: ResultRow): FormDataChangeRow =
            FormDataChangeRow(
                id = row[FormDataChangeTable.id].value,
                tenantId = row[FormDataChangeTable.tenantId],
                opLogId = row[FormDataChangeTable.opLogId],
                businessKey = row[FormDataChangeTable.businessKey],
                tableName = row[FormDataChangeTable.dataTable],
                rowKey = row[FormDataChangeTable.rowKey],
                parentRowKey = row[FormDataChangeTable.parentRowKey],
                columnName = row[FormDataChangeTable.columnName],
                fieldPath = row[FormDataChangeTable.fieldPath],
                fieldLabel = row[FormDataChangeTable.fieldLabel],
                changeType = row[FormDataChangeTable.changeType],
                beforeValue = row[FormDataChangeTable.beforeValue],
                afterValue = row[FormDataChangeTable.afterValue],
                masked = row[FormDataChangeTable.masked],
                createTime = row[FormDataChangeTable.createTime],
            )
    }
}
