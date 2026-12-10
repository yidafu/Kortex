package dev.yidafu.kortex.audit.domain.repository

import dev.yidafu.kortex.audit.domain.table.FormDataChangeRow
import dev.yidafu.kortex.common.db.table.FormDataChangeTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Component

/*
 * kx_form_data_change 仓（只追加；仓不发起新事务）。批量插入 batch 50 分片；
 * 查询面（pageDataChanges / listDataChanges / countDataChanges——时间线与字段变更页签源族）
 * 随 A4/A5 批落码。
 */

/** 表单数据变更批量插入载体（掩码 + 截断后值——core record 管线装配） */
data class FormDataChangeInsert(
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
)

@Component
class FormDataChangeRepository {
    /** 主日志表单数据变更读（详情页；按 id 正序） */
    fun listByLogId(opLogId: Long): List<FormDataChangeRow> =
        FormDataChangeTable
            .selectAll()
            .where { FormDataChangeTable.opLogId eq opLogId }
            .orderBy(FormDataChangeTable.id to SortOrder.ASC)
            .map(FormDataChangeRow::of)

    /** 批量 INSERT（batch 50 分片，[OpDetailRepository.BATCH_SIZE] 同值单源） */
    fun insertBatch(rows: List<FormDataChangeInsert>) {
        rows.chunked(OpDetailRepository.BATCH_SIZE).forEach { chunk ->
            FormDataChangeTable.batchInsert(chunk, ignore = false, shouldReturnGeneratedValues = false) { values ->
                this[FormDataChangeTable.tenantId] = values.tenantId
                this[FormDataChangeTable.opLogId] = values.opLogId
                this[FormDataChangeTable.businessKey] = values.businessKey
                this[FormDataChangeTable.dataTable] = values.tableName
                this[FormDataChangeTable.rowKey] = values.rowKey
                this[FormDataChangeTable.parentRowKey] = values.parentRowKey
                this[FormDataChangeTable.columnName] = values.columnName
                this[FormDataChangeTable.fieldPath] = values.fieldPath
                this[FormDataChangeTable.fieldLabel] = values.fieldLabel
                this[FormDataChangeTable.changeType] = values.changeType
                this[FormDataChangeTable.beforeValue] = values.beforeValue
                this[FormDataChangeTable.afterValue] = values.afterValue
                this[FormDataChangeTable.masked] = values.masked
                this[FormDataChangeTable.createTime] = values.createTime
            }
        }
    }
}
