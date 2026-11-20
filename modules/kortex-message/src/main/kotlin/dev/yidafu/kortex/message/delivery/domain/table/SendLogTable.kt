package dev.yidafu.kortex.message.delivery.domain.table

import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_msg_send_log 发送日志（消息通知域核心设计 §2.3.1 列集 1:1——建表 = kortex-app V23）。
 * 只追加：每次【生效】尝试一条（作废尝试 = 回写被拒/续期失败，零日志零死信 §2.5.5）；
 * attempt_no 对消息单调 = max(attempt_no)+1（人工重发 retry_count 清零后仍递增——审计序号
 * 必须单调，防两条 attempt 1，原仓 DeliveryPipelineService.kt:433-437 锚）。
 * result 值域 = SUCCESS / FAIL（§2.5.5；errorCode 字符串不进五位错误码段——运行态失败语义
 * 走重试链路不进 HTTP 契约面）。
 */

object SendLogTable : LongIdTable("kx_msg_send_log") {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val uniqueId = varchar("unique_id", 64)
    val messageId = long("message_id")
    val eventId = varchar("event_id", 64)
    val businessKey = varchar("business_key", 64).nullable()
    val traceId = varchar("trace_id", 64).nullable()
    val ruleKey = varchar("rule_key", 64)
    val templateKey = varchar("template_key", 64)
    val channelKey = varchar("channel_key", 64)
    val recipientId = varchar("recipient_id", 64)

    /** 对消息单调递增尝试序号（max+1——重发清零 retry_count 不影响本序号） */
    val attemptNo = integer("attempt_no")
    val result = varchar("result", 16)
    val errorCode = varchar("error_code", 64).nullable()
    val errorMessage = varchar("error_message", 512).nullable()
    val sentAt = timestampWithTimeZone("sent_at")
    val createTime = timestampWithTimeZone("create_time")

    init {
        index(customIndexName = "idx_msg_send_log_unique", isUnique = false, uniqueId)
        index(customIndexName = "idx_msg_send_log_business", isUnique = false, businessKey)
        index(customIndexName = "idx_msg_send_log_channel_sent", isUnique = false, channelKey, sentAt)
    }
}

/** 发送日志行载体（纯数据类型——唯一持久化接触点 = 伴生 of(ResultRow)） */
data class SendLogRow(
    val id: Long,
    val tenantId: String,
    val uniqueId: String,
    val messageId: Long,
    val eventId: String,
    val businessKey: String?,
    val traceId: String?,
    val ruleKey: String,
    val templateKey: String,
    val channelKey: String,
    val recipientId: String,
    val attemptNo: Int,
    val result: String,
    val errorCode: String?,
    val errorMessage: String?,
    val sentAt: OffsetDateTime,
    val createTime: OffsetDateTime,
) {
    companion object {
        const val RESULT_SUCCESS = "SUCCESS"
        const val RESULT_FAIL = "FAIL"

        fun of(r: ResultRow): SendLogRow =
            SendLogRow(
                id = r[SendLogTable.id].value,
                tenantId = r[SendLogTable.tenantId],
                uniqueId = r[SendLogTable.uniqueId],
                messageId = r[SendLogTable.messageId],
                eventId = r[SendLogTable.eventId],
                businessKey = r[SendLogTable.businessKey],
                traceId = r[SendLogTable.traceId],
                ruleKey = r[SendLogTable.ruleKey],
                templateKey = r[SendLogTable.templateKey],
                channelKey = r[SendLogTable.channelKey],
                recipientId = r[SendLogTable.recipientId],
                attemptNo = r[SendLogTable.attemptNo],
                result = r[SendLogTable.result],
                errorCode = r[SendLogTable.errorCode],
                errorMessage = r[SendLogTable.errorMessage],
                sentAt = r[SendLogTable.sentAt],
                createTime = r[SendLogTable.createTime],
            )
    }
}
