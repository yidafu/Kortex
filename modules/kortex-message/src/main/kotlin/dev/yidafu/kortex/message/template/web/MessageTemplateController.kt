package dev.yidafu.kortex.message.template.web

import dev.yidafu.kortex.message.api.model.MessageTemplate
import dev.yidafu.kortex.message.api.model.MessageTemplatePage
import dev.yidafu.kortex.message.api.model.MessageTemplateUpsert
import dev.yidafu.kortex.message.api.model.TestSendRequest
import dev.yidafu.kortex.message.api.model.TestSendResult
import dev.yidafu.kortex.message.api.rest.MessageTemplatesApi
import dev.yidafu.kortex.message.template.core.TemplateService
import dev.yidafu.kortex.message.template.web.mapper.toWire
import dev.yidafu.kortex.message.template.web.mapper.toWirePage
import kotlinx.serialization.json.JsonObject
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 通知模板管理端点（消息通知域核心设计 §2.6.1 #6-9——test-send 直投渠道不经发件箱零统计
 * 〔§2.5.7 TemplateService 方法面〕；信封包装由平台 converter 统一写路径）。
 */
@RestController
class MessageTemplateController(
    private val service: TemplateService,
) : MessageTemplatesApi {
    override fun listMessageTemplates(
        page: Int,
        size: Int,
        channelKey: String?,
    ): ResponseEntity<MessageTemplatePage> {
        // 每键最新版投影（资产数小全量装载 + channelKey 过滤 + 内存分页——§2.6.1 #6 口径）
        val all = service.listLatest().filter { channelKey == null || it.channelKey == channelKey }
        val items = all.drop(((page - 1).coerceAtLeast(0)) * size).take(size)
        return ResponseEntity.ok(items.toWirePage(page, size, all.size.toLong()))
    }

    override fun createMessageTemplate(
        messageTemplateUpsert: MessageTemplateUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<MessageTemplate> =
        ResponseEntity.ok(
            service
                .create(
                    templateKey = messageTemplateUpsert.templateKey,
                    channelKey = messageTemplateUpsert.channelKey,
                    title = messageTemplateUpsert.title,
                    body = messageTemplateUpsert.body,
                ).toWire(),
        )

    override fun getMessageTemplate(templateKey: String): ResponseEntity<MessageTemplate> =
        ResponseEntity.ok(service.get(templateKey).toWire())

    override fun updateMessageTemplate(
        templateKey: String,
        messageTemplateUpsert: MessageTemplateUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<MessageTemplate> =
        ResponseEntity.ok(
            service
                .update(
                    templateKey = templateKey,
                    channelKey = messageTemplateUpsert.channelKey,
                    title = messageTemplateUpsert.title,
                    body = messageTemplateUpsert.body,
                ).toWire(),
        )

    override fun publishMessageTemplate(
        templateKey: String,
        idempotencyKey: String?,
    ): ResponseEntity<MessageTemplate> = ResponseEntity.ok(service.publish(templateKey).toWire())

    override fun testSendMessage(
        templateKey: String,
        testSendRequest: TestSendRequest,
        idempotencyKey: String?,
    ): ResponseEntity<TestSendResult> {
        val outcome =
            service.testSend(
                templateKey = templateKey,
                recipientId = testSendRequest.recipientId,
                sampleContext = testSendRequest.sampleContext as? JsonObject ?: JsonObject(emptyMap()),
            )
        return ResponseEntity.ok(
            TestSendResult(
                success = outcome.success,
                channelKey = outcome.channelKey,
                title = outcome.title,
                body = outcome.body,
                errorCode = outcome.errorCode,
            ),
        )
    }
}
