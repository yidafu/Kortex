package dev.yidafu.kortex.message.notification.domain.table

import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_notification 站内信（消息通知域核心设计 §2.3.1 列集 1:1——建表 = kortex-app V23）。
 * 通知中心数据权威；写面唯一入口 = InSiteChannelAdapter（防旁路造数——通知行只由投递管道
 * 落库，§2.5.6）。idempotent_id UQ = kx_outbox_message.unique_id（M-7 三层幂等第三层；
 * UQ 冲突按幂等成功跳过）。已读回执 = 原子条件 UPDATE（id + recipient_id + UNREAD 前置），
 * 重复已读幂等（M3）。target_type 值域 START/TODO/DETAIL——现役收窄 DETAIL（§7-5；
 * task_id 非空 → TODO 推导逻辑保留随任务面批启用）。
 */

object NotificationTable : LongIdTable("kx_notification") {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val recipientId = varchar("recipient_id", 64)
    val title = varchar("title", 255)

    /** 渲染结果落库（重试不重渲染，F-M10-06） */
    val content = text("content")

    /** 列表类型筛选（低基数——索引内过滤不单列索引，原仓同款口径） */
    val eventType = varchar("event_type", 64)
    val businessKey = varchar("business_key", 64).nullable()

    /** 深链类型（现役恒 DETAIL——task_id 推导随任务面批展开） */
    val targetType = varchar("target_type", 16).default("DETAIL")
    val taskId = varchar("task_id", 64).nullable()

    /** 域名可配源链接（与结构化定位互备） */
    val sourceLink = varchar("source_link", 512).nullable()

    /** 三层幂等第三层（uk 唯一 = kx_outbox_message.unique_id；冲突按幂等成功） */
    val idempotentId = varchar("idempotent_id", 64)
    val readStatus = varchar("read_status", 16).default("UNREAD")
    val readAt = timestampWithTimeZone("read_at").nullable()
    val createTime = timestampWithTimeZone("create_time")

    init {
        uniqueIndex(customIndexName = "uk_notification_idempotent", idempotentId)
        index(customIndexName = "idx_notification_recipient_read", isUnique = false, recipientId, readStatus, createTime)
    }
}

/** 站内信行载体（纯数据类型——唯一持久化接触点 = 伴生 of(ResultRow)） */
data class NotificationRow(
    val id: Long,
    val tenantId: String,
    val recipientId: String,
    val title: String,
    val content: String,
    val eventType: String,
    val businessKey: String?,
    val targetType: String,
    val taskId: String?,
    val sourceLink: String?,
    val idempotentId: String,
    val readStatus: String,
    val readAt: OffsetDateTime?,
    val createTime: OffsetDateTime,
) {
    companion object {
        const val READ_STATUS_UNREAD = "UNREAD"
        const val READ_STATUS_READ = "READ"
        const val TARGET_TYPE_DETAIL = "DETAIL"
        const val TARGET_TYPE_TODO = "TODO"

        fun of(r: ResultRow): NotificationRow =
            NotificationRow(
                id = r[NotificationTable.id].value,
                tenantId = r[NotificationTable.tenantId],
                recipientId = r[NotificationTable.recipientId],
                title = r[NotificationTable.title],
                content = r[NotificationTable.content],
                eventType = r[NotificationTable.eventType],
                businessKey = r[NotificationTable.businessKey],
                targetType = r[NotificationTable.targetType],
                taskId = r[NotificationTable.taskId],
                sourceLink = r[NotificationTable.sourceLink],
                idempotentId = r[NotificationTable.idempotentId],
                readStatus = r[NotificationTable.readStatus],
                readAt = r[NotificationTable.readAt],
                createTime = r[NotificationTable.createTime],
            )
    }
}
