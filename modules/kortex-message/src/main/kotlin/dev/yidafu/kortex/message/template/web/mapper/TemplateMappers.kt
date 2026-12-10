package dev.yidafu.kortex.message.template.web.mapper

import dev.yidafu.kortex.message.api.model.MessageTemplate
import dev.yidafu.kortex.message.api.model.MessageTemplatePage
import dev.yidafu.kortex.message.template.domain.table.MsgTemplateRow
import java.time.OffsetDateTime
import kotlinx.datetime.Instant

/*
 * 模板 wire ↔ 领域收口（规则 6——生成 wire 模型 ↔ Domain* 双向映射单点；时间载体换轨
 * OffsetDateTime → kotlinx.datetime.Instant）。
 */

fun MsgTemplateRow.toWire(): MessageTemplate =
    MessageTemplate(
        templateKey = templateKey,
        version = version,
        channelKey = channelKey,
        title = title,
        body = body,
        status = MessageTemplate.Status.valueOf(status.name),
        createBy = createBy,
        createTime = createTime.toWireInstant(),
        updateBy = updateBy,
        updateTime = updateTime.toWireInstant(),
    )

fun List<MsgTemplateRow>.toWirePage(
    page: Int,
    size: Int,
    total: Long,
): MessageTemplatePage = MessageTemplatePage(items = map { it.toWire() }, total = total, page = page, propertySize = size)

private fun OffsetDateTime.toWireInstant(): Instant = Instant.fromEpochMilliseconds(this.toInstant().toEpochMilli())
