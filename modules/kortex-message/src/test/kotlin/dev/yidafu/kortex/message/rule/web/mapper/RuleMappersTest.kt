package dev.yidafu.kortex.message.rule.web.mapper

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.message.api.RecipientRuleDef
import dev.yidafu.kortex.message.api.model.MessageRule
import dev.yidafu.kortex.message.api.model.MessageRuleUpsert
import dev.yidafu.kortex.message.rule.domain.table.MsgRuleRow
import dev.yidafu.kortex.message.rule.domain.table.RuleStatus
import dev.yidafu.kortex.message.rule.domain.table.SendMode
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime

/*
 * 规则 wire ↔ 领域映射单点（规则 6——生成 wire 模型 ↔ Domain* 双向映射；本件收口映射纯函数的
 * 空接收/空值臂——控制器面由 MessageWebFaceTest 承载）。
 */
class RuleMappersTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun row(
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

        fun upsert(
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

        test("toWire 与 toWirePage——域行投影与时间载体换轨") {
            val wire = row().toWire()
            wire.ruleKey shouldBe "r-1"
            wire.status shouldBe MessageRule.Status.ENABLED
            wire.sendMode shouldBe MessageRule.SendMode.MERGE
            wire.scopeFormKey shouldBe "form-a"
            wire.mergeWindowSec shouldBe 300
            wire.lockedTemplateVersion shouldBe 1
            wire.createTime
                ?.toEpochMilliseconds()
                .shouldBe(1_794_873_600_000L, "2026-11-17T00:00:00Z 换轨")

            val page = (listOf(row(), row(ruleKey = "r-2")) to 9L).toWirePage(2, 1)
            page.items.size shouldBe 2
            page.total shouldBe 9
            page.page shouldBe 2
            page.propertySize shouldBe 1
        }

        test("toCreateCommand——upsert 全字段直传与枚举映射") {
            val cmd = upsert().toCreateCommand()
            cmd.ruleKey shouldBe "r-1"
            cmd.sendMode shouldBe SendMode.MERGE
            cmd.mergeWindowSec shouldBe 300
            cmd.recipientRules.size shouldBe 1
        }

        test("空接收臂——null upsert 缺省 IMMEDIATE 空窗口 null status 空 null 双臂") {
            // sendModeOrDefault / mergeWindowOrNull 空接收臂
            val nullUpsert: MessageRuleUpsert? = null
            withClue("null 接收 → IMMEDIATE 缺省") { nullUpsert.sendModeOrDefault() shouldBe SendMode.IMMEDIATE }
            nullUpsert.mergeWindowOrNull().shouldBeNull()
            withClue("载荷窗口缺位 = null") { upsert(mergeWindowSec = null).mergeWindowOrNull().shouldBeNull() }

            // toRuleStatusOrNull 三臂：null / 空白 / 合法值
            val nullStatus: String? = null
            nullStatus.toRuleStatusOrNull().shouldBeNull()
            withClue("空白 = 不过滤") { "   ".toRuleStatusOrNull().shouldBeNull() }
            "ENABLED".toRuleStatusOrNull() shouldBe RuleStatus.ENABLED

            val ex = shouldThrow<KortexException> { "BOGUS".toRuleStatusOrNull() }
            ex.errorCode.code shouldBe 42201
        }
    })
