package dev.yidafu.kortex.message.notification.web.mapper

import dev.yidafu.kortex.message.api.model.BatchReadResult
import dev.yidafu.kortex.message.api.model.JumpTarget
import dev.yidafu.kortex.message.api.model.Notification
import dev.yidafu.kortex.message.api.model.NotificationPage
import dev.yidafu.kortex.message.api.model.NotificationSummary
import dev.yidafu.kortex.message.api.model.NotificationSummaryGroupsInner
import dev.yidafu.kortex.message.api.model.UnreadCount
import dev.yidafu.kortex.message.delivery.web.mapper.toKxInstant
import dev.yidafu.kortex.message.notification.core.JumpTargetView
import dev.yidafu.kortex.message.notification.core.NotificationPageView
import dev.yidafu.kortex.message.notification.core.NotificationSummaryView
import dev.yidafu.kortex.message.notification.domain.table.NotificationRow

/*
 * 通知中心 wire ↔ 领域映射收口（规则 6——控制器薄层零映射散落；recipient 维度由服务层
 * ActorContext.require() 收口，wire 投影无授权面）。
 */

fun NotificationRow.toWire(): Notification =
    Notification(
        id = id,
        recipientId = recipientId,
        title = title,
        content = content,
        eventType = eventType,
        businessKey = businessKey,
        targetType = Notification.TargetType.forValue(targetType),
        taskId = taskId,
        sourceLink = sourceLink,
        readStatus = Notification.ReadStatus.forValue(readStatus),
        readAt = readAt?.toKxInstant(),
        createTime = createTime.toKxInstant(),
    )

fun NotificationPageView.toWirePage(page: Int): NotificationPage =
    NotificationPage(
        items = rows.map { it.toWire() },
        total = total,
        page = page,
    )

fun NotificationSummaryView.toWire(): NotificationSummary =
    NotificationSummary(
        total = total,
        unread = unread,
        groups = groups.map { NotificationSummaryGroupsInner(eventType = it.eventType, total = it.total, unread = it.unread) },
    )

fun unreadCountToWire(count: Long): UnreadCount = UnreadCount(count = count)

fun updatedToWire(updated: Int): BatchReadResult = BatchReadResult(updated = updated.toLong())

fun JumpTargetView.toWire(): JumpTarget =
    JumpTarget(
        targetType = JumpTarget.TargetType.forValue(targetType),
        businessKey = businessKey,
        taskId = taskId,
        sourceLink = sourceLink,
    )
