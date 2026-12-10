package dev.yidafu.kortex.message.rule.web.mapper

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.message.api.model.MessageRule
import dev.yidafu.kortex.message.api.model.MessageRulePage
import dev.yidafu.kortex.message.api.model.MessageRuleUpsert
import dev.yidafu.kortex.message.rule.domain.repository.RuleCreateCommand
import dev.yidafu.kortex.message.rule.domain.table.MsgRuleRow
import dev.yidafu.kortex.message.rule.domain.table.RuleStatus
import dev.yidafu.kortex.message.rule.domain.table.SendMode
import java.time.OffsetDateTime
import kotlinx.datetime.Instant

/*
 * 规则 wire ↔ 领域收口（规则 6——生成 wire 模型 ↔ Domain* 双向映射单点；时间载体换轨
 * OffsetDateTime → kotlinx.datetime.Instant；枚举以常量名同值集映射，形态不符即显式失败）。
 */

/** 领域行 → wire 投影（createTime/updateTime 资产审计面透出） */
fun MsgRuleRow.toWire(): MessageRule =
    MessageRule(
        ruleKey = ruleKey,
        name = name,
        status = MessageRule.Status.valueOf(status.name),
        eventType = eventType,
        channelKey = channelKey,
        templateKey = templateKey,
        recipientRules = recipientRules,
        sendMode = MessageRule.SendMode.valueOf(sendMode.name),
        version = version,
        versionNo = versionNo,
        scopeFormKey = scopeFormKey,
        conditionScript = conditionScript,
        lockedTemplateVersion = lockedTemplateVersion,
        ccRules = ccRules,
        mergeWindowSec = mergeWindowSec,
        createBy = createBy,
        createTime = createTime.toWireInstant(),
        updateBy = updateBy,
        updateTime = updateTime.toWireInstant(),
    )

fun Pair<List<MsgRuleRow>, Long>.toWirePage(
    page: Int,
    size: Int,
): MessageRulePage = MessageRulePage(items = first.map { it.toWire() }, total = second, page = page, propertySize = size)

/** upsert 载荷 → 创建命令（新建初始 DISABLED 固化在仓层） */
fun MessageRuleUpsert.toCreateCommand(): RuleCreateCommand =
    RuleCreateCommand(
        ruleKey = ruleKey,
        name = name,
        eventType = eventType,
        scopeFormKey = scopeFormKey,
        conditionScript = conditionScript,
        channelKey = channelKey,
        templateKey = templateKey,
        recipientRules = recipientRules,
        ccRules = ccRules,
        sendMode = sendMode.toDomainSendMode(),
        mergeWindowSec = mergeWindowSec,
    )

fun MessageRuleUpsert?.sendModeOrDefault(): SendMode = this?.sendMode.toDomainSendMode()

fun MessageRuleUpsert?.mergeWindowOrNull(): Int? = this?.mergeWindowSec

/** 查询参数 status → 领域枚举（未知值 422 显式拒——不静默吞；null/空白 = 不过滤） */
fun String?.toRuleStatusOrNull(): RuleStatus? {
    val raw = this ?: return null
    if (raw.isBlank()) return null
    return RuleStatus.entries.firstOrNull { it.wire == raw }
        ?: throw KortexException(ErrorCodes.VALIDATION_FAILED, "status 值域非法（ENABLED/DISABLED）：$raw")
}

private fun MessageRuleUpsert.SendMode?.toDomainSendMode(): SendMode =
    when (this) {
        null -> SendMode.IMMEDIATE
        else -> SendMode.entries.first { it.wire == value }
    }

private fun OffsetDateTime.toWireInstant(): Instant = Instant.fromEpochMilliseconds(this.toInstant().toEpochMilli())
