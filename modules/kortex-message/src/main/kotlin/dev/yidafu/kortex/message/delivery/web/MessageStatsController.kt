package dev.yidafu.kortex.message.delivery.web

import dev.yidafu.kortex.message.api.model.MessageStatsSummary
import dev.yidafu.kortex.message.api.rest.MessageStatsApi
import dev.yidafu.kortex.message.delivery.core.MessageStatsService
import dev.yidafu.kortex.message.delivery.web.mapper.toWire
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 管理端统计端点（11 字段摘要，KPI 条 + 状态分布条消费面）。
 */
@RestController
class MessageStatsController(
    private val service: MessageStatsService,
) : MessageStatsApi {
    override fun getMessageStatsSummary(): ResponseEntity<MessageStatsSummary> = ResponseEntity.ok(service.summary().toWire())
}
