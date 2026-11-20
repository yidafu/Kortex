package dev.yidafu.kortex.message.notification.domain.repository

import dev.yidafu.kortex.message.notification.domain.table.NotificationRow
import dev.yidafu.kortex.message.notification.domain.table.NotificationTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnoreAndGetId
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * 站内信仓（消息通知域核心设计 §2.5.7 notification/domain/repository 行为面：insertIgnoreIdempotent
 * UQ 冲突按幂等成功 / markRead 条件 UPDATE 族〔id + recipient_id + UNREAD 三前置，重复已读幂等 M3〕/
 * listByRecipientRead 主查询索引序 / 分类汇总分组计数 / participantScope 收件反查 / 留存清理批删）。
 * 仓不发起新事务（事务由 core 服务层收口，规则 5）。
 */

/** 站内信落库命令（InSiteChannelAdapter 直投——写面唯一入口，防旁路造数 §2.5.6） */
data class NotificationInsertCommand(
    val recipientId: String,
    val title: String,
    val content: String,
    val eventType: String,
    val businessKey: String?,
    val targetType: String,
    val taskId: String?,
    val sourceLink: String?,
    /** 三层幂等第三层（uk_notification_idempotent = kx_outbox_message.unique_id） */
    val idempotentId: String,
)

/** 分类汇总分组行（按 event_type 分组计数——total + unread 双口径，§2.5.6） */
data class NotificationGroupCount(
    val eventType: String,
    val total: Long,
    val unread: Long,
)

/** 通知分页筛选（event_type / read_status / createdFrom / createdTo 四筛选，§2.5.6） */
data class NotificationQuery(
    val eventType: String? = null,
    val readStatus: String? = null,
    val createdFrom: OffsetDateTime? = null,
    val createdTo: OffsetDateTime? = null,
    val page: Int,
    val size: Int,
)

@Repository
class NotificationRepository {
    /** 幂等落库（uk_notification_idempotent 冲突忽略——重投 UQ 冲突按幂等成功跳过，M-7）；返回 true = 本次新建 */
    fun insertIdempotent(
        cmd: NotificationInsertCommand,
        now: OffsetDateTime,
    ): Boolean =
        NotificationTable
            .insertIgnoreAndGetId { row ->
                row[tenantId] = "DEFAULT"
                row[recipientId] = cmd.recipientId
                row[title] = cmd.title
                row[content] = cmd.content
                row[eventType] = cmd.eventType
                row[businessKey] = cmd.businessKey
                row[targetType] = cmd.targetType
                row[taskId] = cmd.taskId
                row[sourceLink] = cmd.sourceLink
                row[idempotentId] = cmd.idempotentId
                row[readStatus] = NotificationRow.READ_STATUS_UNREAD
                row[createTime] = now
            } != null

    /** 列表主查询（recipient 维度 + 四筛选 + createTime DESC——主查询索引序 idx_notification_recipient_read） */
    fun page(
        recipientId: String,
        query: NotificationQuery,
    ): Pair<List<NotificationRow>, Long> {
        val predicate = listPredicate(recipientId, query)
        val rows =
            NotificationTable
                .selectAll()
                .where { predicate }
                .orderBy(NotificationTable.createTime to SortOrder.DESC, NotificationTable.id to SortOrder.DESC)
                .limit(query.size)
                .offset(((query.page - 1).coerceAtLeast(0)).toLong() * query.size)
                .map(NotificationRow::of)
        val total =
            NotificationTable
                .selectAll()
                .where { predicate }
                .count()
        return rows to total
    }

    /** 分类汇总分组计数（total + unread 双口径分组两查询，§2.5.6 read 面） */
    fun summaryGroups(recipientId: String): List<NotificationGroupCount> {
        val totalExpr = NotificationTable.id.count()
        val totals =
            NotificationTable
                .select(NotificationTable.eventType, totalExpr)
                .where { NotificationTable.recipientId eq recipientId }
                .groupBy(NotificationTable.eventType)
                .associate { it[NotificationTable.eventType] to it[totalExpr] }
        val unreadExpr = NotificationTable.id.count()
        val unreads =
            NotificationTable
                .select(NotificationTable.eventType, unreadExpr)
                .where {
                    (NotificationTable.recipientId eq recipientId) and
                        (NotificationTable.readStatus eq NotificationRow.READ_STATUS_UNREAD)
                }.groupBy(NotificationTable.eventType)
                .associate { it[NotificationTable.eventType] to it[unreadExpr] }
        return totals.map { (eventType, total) -> NotificationGroupCount(eventType, total, unreads[eventType] ?: 0L) }
    }

    /** 未读数角标（轮询） */
    fun unreadCount(recipientId: String): Long =
        NotificationTable
            .selectAll()
            .where {
                (NotificationTable.recipientId eq recipientId) and
                    (NotificationTable.readStatus eq NotificationRow.READ_STATUS_UNREAD)
            }.count()

    /** 单条归属读（越权/不存在同按 null——服务层同码 40406 拒绝，§2.5.6） */
    fun findByIdAndRecipient(
        id: Long,
        recipientId: String,
    ): NotificationRow? =
        NotificationTable
            .selectAll()
            .where { (NotificationTable.id eq id) and (NotificationTable.recipientId eq recipientId) }
            .limit(1)
            .firstOrNull()
            ?.let(NotificationRow::of)

    /**
     * 已读回执（三前置条件 UPDATE：id + recipient_id + UNREAD 前置置 READ + read_at——重复已读 0 行
     * 幂等，M3）；返回 true = 本调用推进（false = 已读态幂等）。
     */
    fun markRead(
        id: Long,
        recipientId: String,
        readAt: OffsetDateTime,
    ): Boolean =
        NotificationTable.update({
            (NotificationTable.id eq id) and
                (NotificationTable.recipientId eq recipientId) and
                (NotificationTable.readStatus eq NotificationRow.READ_STATUS_UNREAD)
        }) {
            it[NotificationTable.readStatus] = NotificationRow.READ_STATUS_READ
            it[NotificationTable.readAt] = readAt
        } > 0

    /** 批量已读（同前置 id IN 集合——返回推进条数） */
    fun markBatchRead(
        ids: List<Long>,
        recipientId: String,
        readAt: OffsetDateTime,
    ): Int =
        NotificationTable.update({
            (NotificationTable.id inList ids) and
                (NotificationTable.recipientId eq recipientId) and
                (NotificationTable.readStatus eq NotificationRow.READ_STATUS_UNREAD)
        }) {
            it[NotificationTable.readStatus] = NotificationRow.READ_STATUS_READ
            it[NotificationTable.readAt] = readAt
        }

    /** 全部已读（当前操作人维度全量 UNREAD → READ——返回推进条数） */
    fun markAllRead(
        recipientId: String,
        readAt: OffsetDateTime,
    ): Int =
        NotificationTable.update({
            (NotificationTable.recipientId eq recipientId) and
                (NotificationTable.readStatus eq NotificationRow.READ_STATUS_UNREAD)
        }) {
            it[NotificationTable.readStatus] = NotificationRow.READ_STATUS_READ
            it[NotificationTable.readAt] = readAt
        }

    /** 站内信回执反查（审计详情 readStatus/readAt——idempotent_id = 消息 unique_id 双形态覆盖，§2.5.5） */
    fun findByIdempotentId(idempotentId: String): NotificationRow? =
        NotificationTable
            .selectAll()
            .where { NotificationTable.idempotentId eq idempotentId }
            .limit(1)
            .firstOrNull()
            ?.let(NotificationRow::of)

    /** 参与关系自证收件反查（审计 participantScope RECEIVED_ONLY 判据，§2.5.10⑨） */
    fun existsByRecipientAndBusinessKey(
        recipientId: String,
        businessKey: String,
    ): Boolean =
        NotificationTable
            .selectAll()
            .where { (NotificationTable.recipientId eq recipientId) and (NotificationTable.businessKey eq businessKey) }
            .limit(1)
            .any()

    /** 留存清理批删（§6-2——kx_notification 同批时间窗，清理窗单独核 = §7-6 既有项） */
    fun purgeCreatedBefore(
        cut: OffsetDateTime,
        batch: Int,
    ): Int =
        NotificationTable.deleteWhere {
            NotificationTable.id inSubQuery
                NotificationTable
                    .select(NotificationTable.id)
                    .where { NotificationTable.createTime less cut }
                    .orderBy(NotificationTable.id to SortOrder.ASC)
                    .limit(batch)
        }

    // ------------------------------------------------------------------ internals

    private fun listPredicate(
        recipientId: String,
        query: NotificationQuery,
    ): Op<Boolean> {
        var predicate: Op<Boolean> = NotificationTable.recipientId eq recipientId
        query.eventType?.let { predicate = predicate and (NotificationTable.eventType eq it) }
        query.readStatus?.let { predicate = predicate and (NotificationTable.readStatus eq it) }
        query.createdFrom?.let { predicate = predicate and (NotificationTable.createTime greaterEq it) }
        query.createdTo?.let { predicate = predicate and (NotificationTable.createTime less it) }
        return predicate
    }
}
