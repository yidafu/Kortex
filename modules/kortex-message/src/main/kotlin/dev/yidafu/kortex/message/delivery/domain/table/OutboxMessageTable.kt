package dev.yidafu.kortex.message.delivery.domain.table

import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * kx_outbox_message 待发消息（消息通知域核心设计 §2.3.1 列集 1:1——建表 = kortex-app V23；
 * 本对象零建表职责 D21，运行时映射声明）。两表状态机第二表：四态状态机（§2.5.5）——
 * PENDING → SENDING（原子认领 SKIP LOCKED）/ SENDING → SENT / PENDING（失败退避·限速让路·
 * 悬挂回收）/ DEAD（失败超限）；DEAD → PENDING（人工死信重发，unique_id 不变）。
 * merge 行 unique_id = merge_group_key（窗口幂等锚，§2.5.10④）。
 */

/** 消息四态（§2.5.5 迁移表；wire 即列值——枚举列 varchar 无 CHECK，值域权威 = 本 enum 就近声明） */
enum class MessageStatus(
    val wire: String,
) {
    PENDING("PENDING"),
    SENDING("SENDING"),
    SENT("SENT"),
    DEAD("DEAD"),

    ;

    companion object {
        /** 留存清理可清除终态（在途 PENDING/SENDING 不清——在制工作不因时间窗丢失，§6-2） */
        val TERMINAL: List<String> = listOf(SENT.wire, DEAD.wire)
    }
}

object OutboxMessageTable : LongIdTable("kx_outbox_message") {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")

    /** 三层幂等第二层（uk 唯一）——独立行 = sha256(event_id ␀ rule_key ␀ recipient_id ␀ recipient_type)；合并行 = merge_group_key */
    val uniqueId = varchar("unique_id", 64)
    val eventId = varchar("event_id", 64)
    val businessKey = varchar("business_key", 64).nullable()
    val traceId = varchar("trace_id", 64).nullable()

    /** 命中规则快照（历史追溯冗余，M10 §3.1） */
    val ruleKey = varchar("rule_key", 64)
    val ruleVersion = integer("rule_version")

    /** 实际渲染模板（回退链命中后落回退模板键/版，非规则锁定键——§2.3.1 注记） */
    val templateKey = varchar("template_key", 64)
    val templateVersion = integer("template_version")

    /** 渠道分组投递键 */
    val channelKey = varchar("channel_key", 64)
    val recipientId = varchar("recipient_id", 64)

    /** 姓名快照（落库时点固化防主数据漂移） */
    val recipientName = varchar("recipient_name", 128).nullable()

    /** TO / CC（抄送独立幂等域——unique_id 含 recipient_type 语义位） */
    val recipientType = varchar("recipient_type", 8).default("TO")
    val title = varchar("title", 255)
    val body = text("body")

    /** 合并行窗口幂等锚 = merge_group_key（独立行 null） */
    val mergeGroupKey = varchar("merge_group_key", 64).nullable()

    /** 合并清单（MergedEventsCarrier；[0] = 主事件摘要，窗口追加行级锁内读改写） */
    val mergedEvents = jsonb("merged_events", MergedEventsCarrier::serialize, MergedEventsCarrier::deserialize).nullable()
    val status = varchar("status", 16).default(MessageStatus.PENDING.wire)

    /** 认领租约锚——心跳续期 CAS 推进（§2.5.4）；悬挂回收判据 < now−5min */
    val sendingSince = timestampWithTimeZone("sending_since").nullable()
    val retryCount = integer("retry_count").default(0)

    /** 创建时取渠道 retry_max（RuleMatcherService.kt:251-260 锚）；人工重发清零 */
    val maxRetry = integer("max_retry").default(5)

    /** 投递调度时刻（退避/窗口结束/限速让路 +15s/人工重发 now 共用列；NULL = 立即到期） */
    val nextAttemptAt = timestampWithTimeZone("next_attempt_at").nullable()

    /** 最近错误（errorCode: message take(500)） */
    val lastError = varchar("last_error", 512).nullable()
    val sentAt = timestampWithTimeZone("sent_at").nullable()

    /** 人工死信重发标记 */
    val manualResent = bool("manual_resent").default(false)
    val createTime = timestampWithTimeZone("create_time")
    val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_outbox_message_unique", uniqueId)
        index(customIndexName = "idx_outbox_message_status_next", isUnique = false, status, nextAttemptAt)
        index(customIndexName = "idx_outbox_message_event", isUnique = false, eventId)
        index(customIndexName = "idx_outbox_message_business", isUnique = false, businessKey)
        index(customIndexName = "idx_outbox_message_recipient", isUnique = false, recipientId, status)
        index(customIndexName = "idx_outbox_message_merge_group", isUnique = false, mergeGroupKey)
    }
}

/** 待发消息行载体（纯数据类型——唯一持久化接触点 = 伴生 of(ResultRow)） */
data class OutboxMessageRow(
    val id: Long,
    val tenantId: String,
    val uniqueId: String,
    val eventId: String,
    val businessKey: String?,
    val traceId: String?,
    val ruleKey: String,
    val ruleVersion: Int,
    val templateKey: String,
    val templateVersion: Int,
    val channelKey: String,
    val recipientId: String,
    val recipientName: String?,
    val recipientType: String,
    val title: String,
    val body: String,
    val mergeGroupKey: String?,
    val mergedEvents: List<MergedEventSummary>?,
    val status: String,
    val sendingSince: OffsetDateTime?,
    val retryCount: Int,
    val maxRetry: Int,
    val nextAttemptAt: OffsetDateTime?,
    val lastError: String?,
    val sentAt: OffsetDateTime?,
    val manualResent: Boolean,
    val createTime: OffsetDateTime,
    val updateTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): OutboxMessageRow =
            OutboxMessageRow(
                id = r[OutboxMessageTable.id].value,
                tenantId = r[OutboxMessageTable.tenantId],
                uniqueId = r[OutboxMessageTable.uniqueId],
                eventId = r[OutboxMessageTable.eventId],
                businessKey = r[OutboxMessageTable.businessKey],
                traceId = r[OutboxMessageTable.traceId],
                ruleKey = r[OutboxMessageTable.ruleKey],
                ruleVersion = r[OutboxMessageTable.ruleVersion],
                templateKey = r[OutboxMessageTable.templateKey],
                templateVersion = r[OutboxMessageTable.templateVersion],
                channelKey = r[OutboxMessageTable.channelKey],
                recipientId = r[OutboxMessageTable.recipientId],
                recipientName = r[OutboxMessageTable.recipientName],
                recipientType = r[OutboxMessageTable.recipientType],
                title = r[OutboxMessageTable.title],
                body = r[OutboxMessageTable.body],
                mergeGroupKey = r[OutboxMessageTable.mergeGroupKey],
                mergedEvents = r[OutboxMessageTable.mergedEvents],
                status = r[OutboxMessageTable.status],
                sendingSince = r[OutboxMessageTable.sendingSince],
                retryCount = r[OutboxMessageTable.retryCount],
                maxRetry = r[OutboxMessageTable.maxRetry],
                nextAttemptAt = r[OutboxMessageTable.nextAttemptAt],
                lastError = r[OutboxMessageTable.lastError],
                sentAt = r[OutboxMessageTable.sentAt],
                manualResent = r[OutboxMessageTable.manualResent],
                createTime = r[OutboxMessageTable.createTime],
                updateTime = r[OutboxMessageTable.updateTime],
            )
    }
}
