package dev.yidafu.kortex.audit.domain.repository

import dev.yidafu.kortex.audit.domain.table.OpDetailRow
import dev.yidafu.kortex.audit.domain.table.OpDetailTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Component

/*
 * kx_op_detail 仓（只追加；仓不发起新事务）。批量插入按 batch 50 分片（P99 < 50ms 手段
 * ——原仓逐行 insert 改写）；意见类投影读族（commentsByLogIds / attachmentsByLogIds）随 A5 时间线批落码。
 */

/** 操作明细批量插入载体（掩码 + 截断后值——core record 管线装配） */
data class OpDetailInsert(
    val tenantId: String,
    val opLogId: Long,
    val fieldPath: String,
    val fieldLabel: String?,
    val valueType: String,
    val changeType: String,
    val beforeValue: String?,
    val afterValue: String?,
    val masked: Boolean,
    val createTime: OffsetDateTime,
)

@Component
class OpDetailRepository {
    /** 批量 INSERT（batch 50 分片；零回查——发号由库侧 identity 承担） */
    fun insertBatch(rows: List<OpDetailInsert>) {
        rows.chunked(BATCH_SIZE).forEach { chunk ->
            OpDetailTable.batchInsert(chunk, ignore = false, shouldReturnGeneratedValues = false) { values ->
                this[OpDetailTable.tenantId] = values.tenantId
                this[OpDetailTable.opLogId] = values.opLogId
                this[OpDetailTable.fieldPath] = values.fieldPath
                this[OpDetailTable.fieldLabel] = values.fieldLabel
                this[OpDetailTable.valueType] = values.valueType
                this[OpDetailTable.changeType] = values.changeType
                this[OpDetailTable.beforeValue] = values.beforeValue
                this[OpDetailTable.afterValue] = values.afterValue
                this[OpDetailTable.masked] = values.masked
                this[OpDetailTable.createTime] = values.createTime
            }
        }
    }

    /** 主日志明细读（详情页——只追加表，按 id 正序） */
    fun listByLogId(opLogId: Long): List<OpDetailRow> =
        OpDetailTable
            .selectAll()
            .where { OpDetailTable.opLogId eq opLogId }
            .orderBy(
                OpDetailTable.id to SortOrder.ASC,
            ).map(OpDetailRow::of)

    companion object {
        /** 批量插入分片大小（P99 手段；与 FormDataChangeRepository 同值钉）*/
        const val BATCH_SIZE = 50
    }
}
