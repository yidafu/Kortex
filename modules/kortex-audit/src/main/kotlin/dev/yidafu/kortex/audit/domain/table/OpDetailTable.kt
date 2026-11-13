package dev.yidafu.kortex.audit.domain.table

import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/**
 * kx_op_detail 操作明细（审计域核心设计 §2-2-1；只追加）：意见类投影锚（comment / reason /
 * commentAttachments——时间线消费）与配置变更前后摘要；before/after 落库前脱敏（§2-3）+ 4000 截断。
 * 无审计四件套（仅 create_time——原仓同态）；复合主键 `(id, create_time)` 分区预留同款（V8__audit.sql）。
 */
object OpDetailTable : LongIdTable("kx_op_detail") {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")

    /** 主日志引用（kx_op_log.id） */
    val opLogId = long("op_log_id")
    val fieldPath = varchar("field_path", 256)
    val fieldLabel = varchar("field_label", 128).nullable()

    /** STRING / NUMBER / BOOLEAN / JSON / FILE / DATETIME…（调用方声明） */
    val valueType = varchar("value_type", 24)

    /** ADD / UPDATE / REMOVE / SWITCH */
    val changeType = varchar("change_type", 16)
    val beforeValue = text("before_value").nullable()
    val afterValue = text("after_value").nullable()

    /** before ∨ after 任一侧掩码即 true（AuditRecorderImpl 口径） */
    val masked = bool("masked").default(false)
    val createTime = timestampWithTimeZone("create_time")

    init {
        index(customIndexName = "idx_op_detail_log", isUnique = false, opLogId)
    }
}

/** kx_op_detail 行载体（纯数据；唯一持久化接触点 = 伴生 [of]） */
data class OpDetailRow(
    val id: Long,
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
) {
    companion object {
        fun of(row: ResultRow): OpDetailRow =
            OpDetailRow(
                id = row[OpDetailTable.id].value,
                tenantId = row[OpDetailTable.tenantId],
                opLogId = row[OpDetailTable.opLogId],
                fieldPath = row[OpDetailTable.fieldPath],
                fieldLabel = row[OpDetailTable.fieldLabel],
                valueType = row[OpDetailTable.valueType],
                changeType = row[OpDetailTable.changeType],
                beforeValue = row[OpDetailTable.beforeValue],
                afterValue = row[OpDetailTable.afterValue],
                masked = row[OpDetailTable.masked],
                createTime = row[OpDetailTable.createTime],
            )
    }
}
