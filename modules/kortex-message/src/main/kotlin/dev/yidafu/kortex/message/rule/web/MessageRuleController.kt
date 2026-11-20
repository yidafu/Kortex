package dev.yidafu.kortex.message.rule.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.message.api.model.MessageRule
import dev.yidafu.kortex.message.api.model.MessageRulePage
import dev.yidafu.kortex.message.api.model.MessageRuleUpsert
import dev.yidafu.kortex.message.api.rest.MessageRulesApi
import dev.yidafu.kortex.message.rule.core.RuleService
import dev.yidafu.kortex.message.rule.web.mapper.mergeWindowOrNull
import dev.yidafu.kortex.message.rule.web.mapper.sendModeOrDefault
import dev.yidafu.kortex.message.rule.web.mapper.toCreateCommand
import dev.yidafu.kortex.message.rule.web.mapper.toRuleStatusOrNull
import dev.yidafu.kortex.message.rule.web.mapper.toWire
import dev.yidafu.kortex.message.rule.web.mapper.toWirePage
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 通知规则管理端点（消息通知域核心设计 §2.6.1 #1-5——信封包装由平台 converter 统一写路径）。
 * PUT 一致性守卫（载荷 ruleKey 须与路径一致）收口在本薄层（422——路径/载荷身份错配为协议错误）。
 */
@RestController
class MessageRuleController(
    private val service: RuleService,
) : MessageRulesApi {
    override fun listMessageRules(
        page: Int,
        size: Int,
        eventType: String?,
        status: String?,
    ): ResponseEntity<MessageRulePage> =
        ResponseEntity.ok(service.page(eventType, status.toRuleStatusOrNull(), page, size).toWirePage(page, size))

    override fun createMessageRule(
        messageRuleUpsert: MessageRuleUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<MessageRule> = ResponseEntity.ok(service.create(messageRuleUpsert.toCreateCommand()).toWire())

    override fun getMessageRule(ruleKey: String): ResponseEntity<MessageRule> = ResponseEntity.ok(service.get(ruleKey).toWire())

    override fun updateMessageRule(
        ruleKey: String,
        messageRuleUpsert: MessageRuleUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<MessageRule> {
        if (messageRuleUpsert.ruleKey != ruleKey) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "载荷 ruleKey 与路径不一致（rule_key 创建后不可改）")
        }
        return ResponseEntity.ok(
            service
                .update(
                    ruleKey = ruleKey,
                    name = messageRuleUpsert.name,
                    eventType = messageRuleUpsert.eventType,
                    scopeFormKey = messageRuleUpsert.scopeFormKey,
                    conditionScript = messageRuleUpsert.conditionScript,
                    channelKey = messageRuleUpsert.channelKey,
                    templateKey = messageRuleUpsert.templateKey,
                    recipientRules = messageRuleUpsert.recipientRules,
                    ccRules = messageRuleUpsert.ccRules,
                    sendMode = messageRuleUpsert.sendModeOrDefault(),
                    mergeWindowSec = messageRuleUpsert.mergeWindowOrNull(),
                    expectedVersionNo = messageRuleUpsert.version,
                ).toWire(),
        )
    }

    override fun publishMessageRule(
        ruleKey: String,
        idempotencyKey: String?,
    ): ResponseEntity<MessageRule> = ResponseEntity.ok(service.publish(ruleKey).toWire())

    override fun enableMessageRule(
        ruleKey: String,
        idempotencyKey: String?,
    ): ResponseEntity<MessageRule> = ResponseEntity.ok(service.enable(ruleKey).toWire())

    override fun disableMessageRule(
        ruleKey: String,
        idempotencyKey: String?,
    ): ResponseEntity<MessageRule> = ResponseEntity.ok(service.disable(ruleKey).toWire())
}
