package dev.yidafu.kortex.message.outbox.domain.table

import dev.yidafu.kortex.common.json.JsonElementCarrier
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * kx_outbox_event 发件箱本体（消息通知域核心设计 §2.3.1——N1 收编 common PlatformTables 同表
 * 的域内 Table 对象；建表 = V3，匹配状态机列 = V11〔零新表 ALTER〕，本对象零建表职责 D21）。
 * 同表双 Table 对象临时并存（common 侧切片 A 版不动——物理收编由主会话集线批执行）。
 *
 * 与 §2.3.1 目标面的差异注记（列已存在/缺位的落位时序）：
 * - actor_snapshot 仍 varchar(128)（V3 面）——username 快照；jsonb ActorSnapshotCarrier 化随列宽需求增补；
 * - payload 仍 NOT NULL（V3 面）——KEvent.payload 可空 → 入箱空对象落库；
 * - doc_version 为切片 A 遗留列保留（common KEvent 载体面）——message.api KEvent 无此字段，恒 null；
 * - status 列 DEFAULT 仍 'PENDING'（V3 面）——本域入箱显式写 PENDING_MATCH；旧值 PENDING（common
 *   OutboxJdbcPublisher 写入）在拾取谓词兼容，收编完成后仅存三态；
 * - task_id 已建（V11）——站内信 target_type 推导取值源随任务面批启用（§2.3.1 注记）。
 */

/** 匹配三态（§2.5.5 迁移表；wire 即列值——枚举列 varchar 无 CHECK，值域权威 = 本 enum 就近声明） */
enum class EventMatchStatus(
    val wire: String,
) {
    PENDING_MATCH("PENDING_MATCH"),
    MATCHED("MATCHED"),
    FAILED("FAILED"),

    ;

    companion object {
        /** 切片 A 旧值（common OutboxJdbcPublisher 写入）——拾取谓词兼容位，收编后消亡 */
        const val LEGACY_PENDING = "PENDING"

        /** 拾取谓词值集：三态待匹配 + 切片 A 旧值 */
        val PICKABLE: List<String> = listOf(PENDING_MATCH.wire, LEGACY_PENDING)
    }
}

object OutboxEventTable : LongIdTable("kx_outbox_event") {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val eventId = varchar("event_id", 64)
    val eventType = varchar("event_type", 64)
    val occurredAt = timestampWithTimeZone("occurred_at")
    val actorSnapshot = varchar("actor_snapshot", 128).nullable()

    /** 事件载荷（自由 JSON 对象——跨域异构不建模强类型，§2.3.1 payload 行注记） */
    val payload = jsonb("payload", JsonElementCarrier::serialize, JsonElementCarrier::deserialize)
    val traceId = varchar("trace_id", 64).nullable()
    val businessKey = varchar("business_key", 64).nullable()
    val formKey = varchar("form_key", 64).nullable()
    val taskId = varchar("task_id", 64).nullable()
    val docVersion = integer("doc_version").nullable()
    val status = varchar("status", 16).default(EventMatchStatus.PENDING_MATCH.wire)

    /** 匹配摘要（note 串 `;` 连接：`ruleKey:N` / NO_RULE / `ruleKey:EMPTY_RECIPIENTS` / `ruleKey:TEMPLATE_MISSING`） */
    val matchResult = text("match_result").nullable()

    /** 匹配异常留痕（take(500)） */
    val matchError = varchar("match_error", 512).nullable()

    /** 匹配补偿计数（上限 8——超限保持 FAILED 终态不丢，§2.5.5） */
    val matchRetryCount = integer("match_retry_count").default(0)

    /** 退避时刻（now + 60s×2^n 封顶 30min；NULL = 立即到期） */
    val nextMatchAt = timestampWithTimeZone("next_match_at").nullable()
    val createTime = timestampWithTimeZone("create_time")

    init {
        uniqueIndex(customIndexName = "uk_outbox_event_id", eventId)
        index(customIndexName = "idx_outbox_event_business", isUnique = false, businessKey)
        index(customIndexName = "idx_outbox_event_status_next", isUnique = false, status, nextMatchAt)
    }
}

/** 发件箱行载体（纯数据类型——唯一持久化接触点 = 伴生 of(ResultRow)） */
data class OutboxEventRow(
    val id: Long,
    val tenantId: String,
    val eventId: String,
    val eventType: String,
    val occurredAt: OffsetDateTime,
    val actorSnapshot: String?,
    val payload: JsonObject,
    val traceId: String?,
    val businessKey: String?,
    val formKey: String?,
    val taskId: String?,
    val docVersion: Int?,
    val status: String,
    val matchResult: String?,
    val matchError: String?,
    val matchRetryCount: Int,
    val nextMatchAt: OffsetDateTime?,
    val createTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): OutboxEventRow =
            OutboxEventRow(
                id = r[OutboxEventTable.id].value,
                tenantId = r[OutboxEventTable.tenantId],
                eventId = r[OutboxEventTable.eventId],
                eventType = r[OutboxEventTable.eventType],
                occurredAt = r[OutboxEventTable.occurredAt],
                actorSnapshot = r[OutboxEventTable.actorSnapshot],
                payload = (r[OutboxEventTable.payload] as JsonObject),
                traceId = r[OutboxEventTable.traceId],
                businessKey = r[OutboxEventTable.businessKey],
                formKey = r[OutboxEventTable.formKey],
                taskId = r[OutboxEventTable.taskId],
                docVersion = r[OutboxEventTable.docVersion],
                status = r[OutboxEventTable.status],
                matchResult = r[OutboxEventTable.matchResult],
                matchError = r[OutboxEventTable.matchError],
                matchRetryCount = r[OutboxEventTable.matchRetryCount],
                nextMatchAt = r[OutboxEventTable.nextMatchAt],
                createTime = r[OutboxEventTable.createTime],
            )
    }
}
