package dev.yidafu.kortex.message.channel.web.mapper

import dev.yidafu.kortex.message.api.model.ChannelHealthRecord
import dev.yidafu.kortex.message.api.model.ChannelHealthRecordPage
import dev.yidafu.kortex.message.api.model.ChannelHealthResult
import dev.yidafu.kortex.message.api.model.ChannelUsage
import dev.yidafu.kortex.message.api.model.MessageChannel
import dev.yidafu.kortex.message.channel.core.ChannelHealthResult as DomainHealthResult
import dev.yidafu.kortex.message.channel.core.ChannelUsage as DomainChannelUsage
import dev.yidafu.kortex.message.channel.domain.table.MsgChannelRow
import dev.yidafu.kortex.message.channel.domain.table.MsgHealthLogRow
import dev.yidafu.kortex.message.delivery.web.mapper.toKxInstant

/*
 * 渠道面 wire ↔ 领域映射收口（规则 6）。凭证密文（config_ciphertext）不出契约面——脱敏纪律
 * （§2.6.1 #11「凭证密文脱敏」）；configSchema 自由 JSON 载体直传 JsonElement。
 */

fun MsgChannelRow.toWire(): MessageChannel =
    MessageChannel(
        channelKey = channelKey,
        source = source,
        name = name,
        defaultTemplateKey = defaultTemplateKey,
        configSchema = configSchema,
        rateLimitPerMin = rateLimitPerMin,
        retryMax = retryMax,
        sendTimeoutSec = sendTimeoutSec,
        status = MessageChannel.Status.forValue(status),
        healthStatus = MessageChannel.HealthStatus.forValue(healthStatus),
        lastHealthAt = lastHealthAt?.toKxInstant(),
        versionNo = versionNo,
        createBy = createBy,
        createTime = createTime.toKxInstant(),
        updateBy = updateBy,
        updateTime = updateTime.toKxInstant(),
    )

fun DomainHealthResult.toWire(): ChannelHealthResult =
    ChannelHealthResult(
        channelKey = channelKey,
        healthy = healthy,
        detail = detail,
        checkedAt = checkedAt.toKxInstant(),
    )

fun DomainChannelUsage.toWire(): ChannelUsage =
    ChannelUsage(
        channelKey = channelKey,
        ruleCount = ruleCount,
        templateCount = templateCount,
        deliverySentLast24h = deliverySentLast24h,
        deliveryFailedLast24h = deliveryFailedLast24h,
    )

fun MsgHealthLogRow.toWire(): ChannelHealthRecord =
    ChannelHealthRecord(
        channelKey = channelKey,
        healthy = healthy,
        detail = detail,
        checkedBy = checkedBy,
        checkedAt = checkedAt.toKxInstant(),
    )

fun Pair<List<MsgHealthLogRow>, Long>.toWireHealthRecordPage(page: Int): ChannelHealthRecordPage =
    ChannelHealthRecordPage(
        items = first.map { it.toWire() },
        total = second,
        page = page,
    )
