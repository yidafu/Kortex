package dev.yidafu.kortex.message.delivery.web

import dev.yidafu.kortex.message.api.model.AuditMessagePage
import dev.yidafu.kortex.message.api.model.MessageAuditDetail
import dev.yidafu.kortex.message.api.rest.MessageAuditApi
import dev.yidafu.kortex.message.delivery.core.MessageAuditService
import dev.yidafu.kortex.message.delivery.domain.repository.AuditQuery
import dev.yidafu.kortex.message.delivery.web.mapper.toOffsetDateTime
import dev.yidafu.kortex.message.delivery.web.mapper.toWireAuditPage
import dev.yidafu.kortex.message.delivery.web.mapper.toWireDetail
import kotlinx.datetime.Instant
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 审计三段端点（消息通知域核心设计 §2.6.1 #16-17——businessKey 限定查询参与关系自证 40302
 * 收口在服务层；四键检索 = businessKey/recipientId/ruleKey/channelKey + createdFrom/createdTo 窗口）。
 */
@RestController
class MessageAuditController(
    private val service: MessageAuditService,
) : MessageAuditApi {
    override fun listMessageAudit(
        page: Int,
        size: Int,
        businessKey: String?,
        recipientId: String?,
        ruleKey: String?,
        channelKey: String?,
        status: String?,
        createdFrom: Instant?,
        createdTo: Instant?,
    ): ResponseEntity<AuditMessagePage> =
        ResponseEntity.ok(
            service
                .page(
                    AuditQuery(
                        businessKey = businessKey,
                        recipientId = recipientId,
                        ruleKey = ruleKey,
                        channelKey = channelKey,
                        status =
                            dev.yidafu.kortex.message.delivery.web.mapper
                                .messageStatusOrNull(status),
                        createdFrom = createdFrom?.toOffsetDateTime(),
                        createdTo = createdTo?.toOffsetDateTime(),
                        page = page,
                        size = size,
                    ),
                ).toWireAuditPage(page),
        )

    override fun getMessageAuditDetail(id: Long): ResponseEntity<MessageAuditDetail> = ResponseEntity.ok(service.detail(id).toWireDetail())
}
