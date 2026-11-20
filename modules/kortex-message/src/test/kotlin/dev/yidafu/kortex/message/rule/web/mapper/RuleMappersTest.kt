package dev.yidafu.kortex.message.rule.web.mapper

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.message.api.RecipientRuleDef
import dev.yidafu.kortex.message.api.model.MessageRule
import dev.yidafu.kortex.message.api.model.MessageRuleUpsert
import dev.yidafu.kortex.message.rule.domain.table.MsgRuleRow
import dev.yidafu.kortex.message.rule.domain.table.RuleStatus
import dev.yidafu.kortex.message.rule.domain.table.SendMode
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/*
 * 规则 wire ↔ 领域映射单点（规则 6——生成 wire 模型 ↔ Domain* 双向映射；本件收口映射纯函数的
 * 空接收/空值臂——控制器面由 MessageWebFaceTest 承载）。
 */
class RuleMappersTest {
    private fun row(
        ruleKey: String = "r-1",
        status: RuleStatus = RuleStatus.ENABLED,
        sendMode: SendMode = SendMode.MERGE,
        mergeWindowSec: Int? = 300,
        createTime: OffsetDateTime = OffsetDateTime.parse("2026-11-17T00:00:00Z"),
    ) = MsgRuleRow(
        id = 1,
        tenantId = "DEFAULT",
        ruleKey = ruleKey,
        name = "规则",
        status = status,
        eventType = "document.created",
        scopeFormKey = "form-a",
        conditionScript = null,
        channelKey = "in-site",
        templateKey = "tpl-x",
        lockedTemplateVersion = 1,
        recipientRules = listOf(RecipientRuleDef.Initiator),
        ccRules = null,
        sendMode = sendMode,
        mergeWindowSec = mergeWindowSec,
        version = 1,
        versionNo = 1,
        createBy = "alice",
        createTime = createTime,
        updateBy = "alice",
        updateTime = createTime,
    )

    private fun upsert(
        sendMode: MessageRuleUpsert.SendMode? = MessageRuleUpsert.SendMode.MERGE,
        mergeWindowSec: Int? = 300,
    ) = MessageRuleUpsert(
        ruleKey = "r-1",
        name = "规则",
        eventType = "document.created",
        channelKey = "in-site",
        templateKey = "tpl-x",
        recipientRules = listOf(RecipientRuleDef.Initiator),
        sendMode = sendMode,
        mergeWindowSec = mergeWindowSec,
        version = 1,
    )

    @Test
    fun `toWire 与 toWirePage——域行投影与时间载体换轨`() {
        val wire = row().toWire()
        assertEquals("r-1", wire.ruleKey)
        assertEquals(MessageRule.Status.ENABLED, wire.status)
        assertEquals(MessageRule.SendMode.MERGE, wire.sendMode)
        assertEquals("form-a", wire.scopeFormKey)
        assertEquals(300, wire.mergeWindowSec)
        assertEquals(1, wire.lockedTemplateVersion)
        assertEquals(1_794_873_600_000L, wire.createTime?.toEpochMilliseconds(), "2026-11-17T00:00:00Z 换轨")

        val page = (listOf(row(), row(ruleKey = "r-2")) to 9L).toWirePage(2, 1)
        assertEquals(2, page.items.size)
        assertEquals(9, page.total)
        assertEquals(2, page.page)
        assertEquals(1, page.propertySize)
    }

    @Test
    fun `toCreateCommand——upsert 全字段直传与枚举映射`() {
        val cmd = upsert().toCreateCommand()
        assertEquals("r-1", cmd.ruleKey)
        assertEquals(SendMode.MERGE, cmd.sendMode)
        assertEquals(300, cmd.mergeWindowSec)
        assertEquals(1, cmd.recipientRules.size)
    }

    @Test
    fun `空接收臂——null upsert 缺省 IMMEDIATE 空窗口 null status 空 null 双臂`() {
        // sendModeOrDefault / mergeWindowOrNull 空接收臂
        val nullUpsert: MessageRuleUpsert? = null
        assertEquals(SendMode.IMMEDIATE, nullUpsert.sendModeOrDefault(), "null 接收 → IMMEDIATE 缺省")
        assertNull(nullUpsert.mergeWindowOrNull())
        assertNull(upsert(mergeWindowSec = null).mergeWindowOrNull(), "载荷窗口缺位 = null")

        // toRuleStatusOrNull 三臂：null / 空白 / 合法值
        val nullStatus: String? = null
        assertNull(nullStatus.toRuleStatusOrNull())
        assertNull("   ".toRuleStatusOrNull(), "空白 = 不过滤")
        assertEquals(RuleStatus.ENABLED, "ENABLED".toRuleStatusOrNull())

        val ex = assertFailsWith<KortexException> { "BOGUS".toRuleStatusOrNull() }
        assertEquals(42201, ex.errorCode.code)
    }
}
