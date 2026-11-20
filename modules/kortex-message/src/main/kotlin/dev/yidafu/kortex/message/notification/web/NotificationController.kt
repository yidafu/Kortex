package dev.yidafu.kortex.message.notification.web

import dev.yidafu.kortex.message.api.model.BatchReadRequest
import dev.yidafu.kortex.message.api.model.BatchReadResult
import dev.yidafu.kortex.message.api.model.JumpTarget
import dev.yidafu.kortex.message.api.model.Notification
import dev.yidafu.kortex.message.api.model.NotificationPage
import dev.yidafu.kortex.message.api.model.NotificationSummary
import dev.yidafu.kortex.message.api.model.UnreadCount
import dev.yidafu.kortex.message.api.rest.NotificationsApi
import dev.yidafu.kortex.message.delivery.web.mapper.toOffsetDateTime
import dev.yidafu.kortex.message.notification.core.NotificationService
import dev.yidafu.kortex.message.notification.web.mapper.toWire
import dev.yidafu.kortex.message.notification.web.mapper.toWirePage
import dev.yidafu.kortex.message.notification.web.mapper.unreadCountToWire
import dev.yidafu.kortex.message.notification.web.mapper.updatedToWire
import kotlinx.datetime.Instant
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 通知中心消费面端点（消息通知域核心设计 §2.6.1 #22-29 / §2.5.6——全部读写在 recipient =
 * 当前操作人维度〔ActorContext.require()〕；越权/不存在同码 40406 不暴露存在性；已读回执
 * 三前置条件 UPDATE 重复幂等 M3；深链解析 jump-target 前端路由单形态 DETAIL 起步）。
 */
@RestController
class NotificationController(
    private val service: NotificationService,
) : NotificationsApi {
    override fun listNotifications(
        page: Int,
        size: Int,
        eventType: String?,
        readStatus: String?,
        createdFrom: Instant?,
        createdTo: Instant?,
    ): ResponseEntity<NotificationPage> =
        ResponseEntity.ok(
            service
                .page(
                    eventType = eventType,
                    readStatus = readStatus,
                    createdFrom = createdFrom?.toOffsetDateTime(),
                    createdTo = createdTo?.toOffsetDateTime(),
                    page = page,
                    size = size,
                ).toWirePage(page),
        )

    override fun getNotificationSummary(): ResponseEntity<NotificationSummary> = ResponseEntity.ok(service.summary().toWire())

    override fun getUnreadCount(): ResponseEntity<UnreadCount> = ResponseEntity.ok(unreadCountToWire(service.unreadCount()))

    override fun getNotification(id: Long): ResponseEntity<Notification> = ResponseEntity.ok(service.get(id).toWire())

    override fun markNotificationRead(
        id: Long,
        idempotencyKey: String?,
    ): ResponseEntity<Boolean> = ResponseEntity.ok(service.markRead(id))

    override fun batchMarkNotificationsRead(
        batchReadRequest: BatchReadRequest,
        idempotencyKey: String?,
    ): ResponseEntity<BatchReadResult> = ResponseEntity.ok(updatedToWire(service.batchRead(batchReadRequest.ids)))

    override fun markAllNotificationsRead(idempotencyKey: String?): ResponseEntity<BatchReadResult> =
        ResponseEntity.ok(updatedToWire(service.readAll()))

    override fun getNotificationJumpTarget(id: Long): ResponseEntity<JumpTarget> = ResponseEntity.ok(service.jumpTarget(id).toWire())
}
