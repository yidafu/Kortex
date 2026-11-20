package dev.yidafu.kortex.message.channel.web

import dev.yidafu.kortex.message.api.model.ChannelHealthRecordPage
import dev.yidafu.kortex.message.api.model.ChannelHealthResult
import dev.yidafu.kortex.message.api.model.ChannelUsage
import dev.yidafu.kortex.message.api.model.MessageChannel
import dev.yidafu.kortex.message.api.model.MessageChannelUpsert
import dev.yidafu.kortex.message.api.rest.MessageChannelsApi
import dev.yidafu.kortex.message.channel.core.ChannelAdminService
import dev.yidafu.kortex.message.channel.web.mapper.toWire
import dev.yidafu.kortex.message.channel.web.mapper.toWireHealthRecordPage
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 渠道管理端点（消息通知域核心设计 §2.6.1 #11-15——注册资产无新建/删除 D12；更新字段级合并
 * + version_no CAS；健康检查留痕；用量反查；健康记录倒序分页）。
 */
@RestController
class MessageChannelController(
    private val service: ChannelAdminService,
) : MessageChannelsApi {
    override fun listMessageChannels(): ResponseEntity<List<MessageChannel>> = ResponseEntity.ok(service.list().map { it.toWire() })

    override fun getMessageChannel(channelKey: String): ResponseEntity<MessageChannel> = ResponseEntity.ok(service.get(channelKey).toWire())

    override fun updateMessageChannel(
        channelKey: String,
        messageChannelUpsert: MessageChannelUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<MessageChannel> =
        ResponseEntity.ok(
            service
                .update(
                    channelKey = channelKey,
                    name = messageChannelUpsert.name,
                    defaultTemplateKey = messageChannelUpsert.defaultTemplateKey,
                    rateLimitPerMin = messageChannelUpsert.rateLimitPerMin,
                    retryMax = messageChannelUpsert.retryMax,
                    sendTimeoutSec = messageChannelUpsert.sendTimeoutSec,
                    status = messageChannelUpsert.status?.value,
                    expectedVersionNo = messageChannelUpsert.versionNo,
                ).toWire(),
        )

    override fun checkMessageChannelHealth(
        channelKey: String,
        idempotencyKey: String?,
    ): ResponseEntity<ChannelHealthResult> = ResponseEntity.ok(service.healthCheck(channelKey).toWire())

    override fun getChannelUsage(channelKey: String): ResponseEntity<ChannelUsage> = ResponseEntity.ok(service.usage(channelKey).toWire())

    override fun listChannelHealthRecords(
        channelKey: String,
        page: Int,
        size: Int,
    ): ResponseEntity<ChannelHealthRecordPage> =
        ResponseEntity.ok(
            service
                .healthRecords(channelKey, page, size)
                .toWireHealthRecordPage(page),
        )
}
