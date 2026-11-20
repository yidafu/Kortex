package dev.yidafu.kortex.message.delivery.domain.table

import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_msg_dead_letter 死信留痕（消息通知域核心设计 §2.3.1 列集 1:1——建表 = kortex-app V23）。
 * 只追加 + 人工处理更新：uk_msg_dead_letter_message 一消息一行——再死亡 UPSERT 更新既有行
 * （fail_reason/retry_count/dead_at 刷新 + 处理面复位 UNHANDLED + 留痕清空，createTime 保持
 * 首次死亡；无条件 INSERT 撞唯一键 → DEAD 推进整体回滚 → 无限重复外发循环，U6 #1 critical）。
 */

/** 死信处理三态（§2.3.1——UNHANDLED 待处理 / RESENT 已重发 / DISCARDED 已丢弃） */
enum class HandleStatus(
    val wire: String,
) {
    UNHANDLED("UNHANDLED"),
    RESENT("RESENT"),
    DISCARDED("DISCARDED"),

    ;

    companion object {
        fun fromWire(wire: String): HandleStatus? = entries.firstOrNull { it.wire == wire }
    }
}

object DeadLetterTable : LongIdTable("kx_msg_dead_letter") {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")

    /** 一消息一行（uk 唯一——再死亡 UPSERT 锚） */
    val messageId = long("message_id")

    /** 冗余快照（消息本体保留在 kx_outbox_message，状态机连续 unique_id 不变——M10 §3.5） */
    val uniqueId = varchar("unique_id", 64)
    val eventId = varchar("event_id", 64)
    val businessKey = varchar("business_key", 64).nullable()
    val ruleKey = varchar("rule_key", 64)
    val channelKey = varchar("channel_key", 64)
    val recipientId = varchar("recipient_id", 64)
    val title = varchar("title", 255)

    /** 最后失败原因（errorCode: message take(500)） */
    val failReason = varchar("fail_reason", 512)

    /** 死亡时重试计数 */
    val retryCount = integer("retry_count")
    val deadAt = timestampWithTimeZone("dead_at")
    val handleStatus = varchar("handle_status", 16).default(HandleStatus.UNHANDLED.wire)

    /** 人工处理留痕（resend/discard 写入；再死亡复位清空） */
    val handledBy = varchar("handled_by", 64).nullable()
    val handleNote = varchar("handle_note", 255).nullable()
    val handleTime = timestampWithTimeZone("handle_time").nullable()
    val createTime = timestampWithTimeZone("create_time")

    init {
        uniqueIndex(customIndexName = "uk_msg_dead_letter_message", messageId)
        index(customIndexName = "idx_msg_dead_letter_status_dead", isUnique = false, handleStatus, deadAt)
    }
}

/** 死信行载体（纯数据类型——唯一持久化接触点 = 伴生 of(ResultRow)） */
data class DeadLetterRow(
    val id: Long,
    val tenantId: String,
    val messageId: Long,
    val uniqueId: String,
    val eventId: String,
    val businessKey: String?,
    val ruleKey: String,
    val channelKey: String,
    val recipientId: String,
    val title: String,
    val failReason: String,
    val retryCount: Int,
    val deadAt: OffsetDateTime,
    val handleStatus: String,
    val handledBy: String?,
    val handleNote: String?,
    val handleTime: OffsetDateTime?,
    val createTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): DeadLetterRow =
            DeadLetterRow(
                id = r[DeadLetterTable.id].value,
                tenantId = r[DeadLetterTable.tenantId],
                messageId = r[DeadLetterTable.messageId],
                uniqueId = r[DeadLetterTable.uniqueId],
                eventId = r[DeadLetterTable.eventId],
                businessKey = r[DeadLetterTable.businessKey],
                ruleKey = r[DeadLetterTable.ruleKey],
                channelKey = r[DeadLetterTable.channelKey],
                recipientId = r[DeadLetterTable.recipientId],
                title = r[DeadLetterTable.title],
                failReason = r[DeadLetterTable.failReason],
                retryCount = r[DeadLetterTable.retryCount],
                deadAt = r[DeadLetterTable.deadAt],
                handleStatus = r[DeadLetterTable.handleStatus],
                handledBy = r[DeadLetterTable.handledBy],
                handleNote = r[DeadLetterTable.handleNote],
                handleTime = r[DeadLetterTable.handleTime],
                createTime = r[DeadLetterTable.createTime],
            )
    }
}
