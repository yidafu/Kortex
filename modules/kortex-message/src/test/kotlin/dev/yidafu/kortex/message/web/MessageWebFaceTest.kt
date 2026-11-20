package dev.yidafu.kortex.message.web

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.message.api.RecipientRuleDef
import dev.yidafu.kortex.message.api.model.MessageRule
import dev.yidafu.kortex.message.api.model.MessageRuleUpsert
import dev.yidafu.kortex.message.api.model.MessageTemplateUpsert
import dev.yidafu.kortex.message.infra.MessageRegistrar
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.rule.core.ActiveRuleCache
import dev.yidafu.kortex.message.rule.core.RuleService
import dev.yidafu.kortex.message.rule.domain.repository.MsgRuleRepository
import dev.yidafu.kortex.message.rule.domain.repository.RuleCreateCommand
import dev.yidafu.kortex.message.rule.domain.repository.RuleUpdateCommand
import dev.yidafu.kortex.message.rule.domain.table.MsgRuleRow
import dev.yidafu.kortex.message.rule.domain.table.RuleStatus
import dev.yidafu.kortex.message.rule.web.MessageRuleController
import dev.yidafu.kortex.message.template.core.TemplateService
import dev.yidafu.kortex.message.template.domain.repository.MsgTemplateRepository
import dev.yidafu.kortex.message.template.domain.repository.TemplateDraftCommand
import dev.yidafu.kortex.message.template.domain.table.MsgTemplateRow
import dev.yidafu.kortex.message.template.domain.table.TemplateStatus
import dev.yidafu.kortex.message.template.web.MessageTemplateController
import java.time.Clock
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/*
 * 消息域管理端 web 面（§2.6.1 规则 5 path + 模板 3 path——控制器薄层 + wire↔领域映射单点直测；
 * 行为面 = 服务层（RuleServiceTest/TemplateServiceTest）+ 真库 IT（N2RuleMatchingIT）承载，本件
 * 只收口协议面：路由参数校验（status 值域 422 / PUT ruleKey 一致性 422）/ wire 投影 / 分页语义）。
 * 仓桩 = 手写 fake（Mockito 引用型匹配器与 Kotlin 非空参位不相容——N2 批既有口径）。
 */
class MessageWebFaceTest {
    private val ruleRepository = FakeRuleRepository()
    private val templateRepository = FakeTemplateRepository()
    private val clock = MessageClock(Clock.systemUTC())
    private val ruleService =
        RuleService(
            ruleRepository,
            TemplateService(templateRepository, NoOpAuditRecorder, MessageRegistrar(emptyList()), clock),
            ActiveRuleCache(ruleRepository, clock),
            NoOpAuditRecorder,
        )
    private val templateService = TemplateService(templateRepository, NoOpAuditRecorder, MessageRegistrar(emptyList()), clock)
    private val ruleController = MessageRuleController(ruleService)
    private val templateController = MessageTemplateController(templateService)

    // ------------------------------------------------------------------ 仓 fake（单测面，与 RuleServiceTest/TemplateServiceTest 同款）

    private class FakeRuleRepository : MsgRuleRepository() {
        val rows = mutableMapOf<String, MsgRuleRow>()
        var lastInsert: RuleCreateCommand? = null
        var lastUpdate: Pair<String, RuleUpdateCommand>? = null
        var lastPublish: Triple<String, Long, Int>? = null
        var lastStatus: Triple<String, Long, RuleStatus>? = null

        override fun insert(
            cmd: RuleCreateCommand,
            actor: String,
        ) {
            lastInsert = cmd
            rows[cmd.ruleKey] =
                MsgRuleRow(
                    id = (rows.size + 1).toLong(),
                    tenantId = "DEFAULT",
                    ruleKey = cmd.ruleKey,
                    name = cmd.name,
                    status = RuleStatus.DISABLED,
                    eventType = cmd.eventType,
                    scopeFormKey = cmd.scopeFormKey,
                    conditionScript = cmd.conditionScript,
                    channelKey = cmd.channelKey,
                    templateKey = cmd.templateKey,
                    lockedTemplateVersion = null,
                    recipientRules = cmd.recipientRules,
                    ccRules = cmd.ccRules,
                    sendMode = cmd.sendMode,
                    mergeWindowSec = cmd.mergeWindowSec,
                    version = 0,
                    versionNo = 0,
                    createBy = actor,
                    createTime = OffsetDateTime.now(),
                    updateBy = actor,
                    updateTime = OffsetDateTime.now(),
                )
        }

        override fun findByKey(ruleKey: String): MsgRuleRow? = rows[ruleKey]

        override fun page(query: dev.yidafu.kortex.message.rule.domain.repository.RuleQuery): Pair<List<MsgRuleRow>, Long> {
            val filtered =
                rows.values
                    .filter { query.eventType == null || it.eventType == query.eventType }
                    .filter { query.status == null || it.status == query.status }
                    .sortedBy { it.id }
            return filtered to filtered.size.toLong()
        }

        override fun updateDetails(
            ruleKey: String,
            cmd: RuleUpdateCommand,
            actor: String,
        ): MsgRuleRow? {
            lastUpdate = ruleKey to cmd
            val current = rows[ruleKey] ?: return null
            val updated =
                current.copy(
                    name = cmd.name,
                    scopeFormKey = cmd.scopeFormKey,
                    conditionScript = cmd.conditionScript,
                    channelKey = cmd.channelKey,
                    templateKey = cmd.templateKey,
                    recipientRules = cmd.recipientRules,
                    ccRules = cmd.ccRules,
                    sendMode = cmd.sendMode,
                    mergeWindowSec = cmd.mergeWindowSec,
                    status = RuleStatus.DISABLED,
                    versionNo = cmd.expectedVersionNo + 1,
                    updateBy = actor,
                    updateTime = OffsetDateTime.now(),
                )
            rows[ruleKey] = updated
            return updated
        }

        override fun publish(
            ruleKey: String,
            expectedVersionNo: Long,
            lockedTemplateVersion: Int,
            actor: String,
        ): MsgRuleRow? {
            lastPublish = Triple(ruleKey, expectedVersionNo, lockedTemplateVersion)
            val current = rows[ruleKey] ?: return null
            val updated =
                current.copy(
                    lockedTemplateVersion = lockedTemplateVersion,
                    version = current.version + 1,
                    versionNo = expectedVersionNo + 1,
                    updateBy = actor,
                    updateTime = OffsetDateTime.now(),
                )
            rows[ruleKey] = updated
            return updated
        }

        override fun setStatus(
            ruleKey: String,
            expectedVersionNo: Long,
            status: RuleStatus,
            actor: String,
        ): MsgRuleRow? {
            lastStatus = Triple(ruleKey, expectedVersionNo, status)
            val current = rows[ruleKey] ?: return null
            val updated =
                current.copy(
                    status = status,
                    versionNo = expectedVersionNo + 1,
                    updateBy = actor,
                    updateTime = OffsetDateTime.now(),
                )
            rows[ruleKey] = updated
            return updated
        }
    }

    private class FakeTemplateRepository : MsgTemplateRepository() {
        val rows = mutableListOf<MsgTemplateRow>()
        var lastInsert: TemplateDraftCommand? = null

        override fun insert(
            cmd: TemplateDraftCommand,
            version: Int,
            actor: String,
            now: OffsetDateTime,
        ) {
            lastInsert = cmd
            rows.add(
                MsgTemplateRow(
                    id = (rows.size + 1).toLong(),
                    tenantId = "DEFAULT",
                    templateKey = cmd.templateKey,
                    version = version,
                    channelKey = cmd.channelKey,
                    title = cmd.title,
                    body = cmd.body,
                    status = TemplateStatus.DRAFT,
                    createBy = actor,
                    createTime = now,
                    updateBy = actor,
                    updateTime = now,
                ),
            )
        }

        override fun findByKeyAndVersion(
            templateKey: String,
            version: Int,
        ): MsgTemplateRow? = rows.firstOrNull { it.templateKey == templateKey && it.version == version }

        override fun findMaxVersion(templateKey: String): Int? = rows.filter { it.templateKey == templateKey }.maxOfOrNull { it.version }

        override fun findHighestPublishedVersion(templateKey: String): Int? =
            rows.filter { it.templateKey == templateKey && it.status == TemplateStatus.PUBLISHED }.maxOfOrNull { it.version }

        override fun findLatest(templateKey: String): MsgTemplateRow? =
            findByKeyAndVersion(templateKey, findMaxVersion(templateKey) ?: return null)

        override fun listAll(): List<MsgTemplateRow> = rows.toList()

        override fun listLatest(): List<MsgTemplateRow> = rows.groupBy { it.templateKey }.map { (_, group) -> group.maxBy { it.version } }

        override fun updateDraft(
            cmd: TemplateDraftCommand,
            version: Int,
            actor: String,
        ): MsgTemplateRow? {
            val index = rows.indexOfFirst { it.templateKey == cmd.templateKey && it.version == version }
            if (index >= 0 && rows[index].status == TemplateStatus.DRAFT) {
                rows[index] = rows[index].copy(channelKey = cmd.channelKey, title = cmd.title, body = cmd.body, updateBy = actor)
            }
            return findByKeyAndVersion(cmd.templateKey, version)
        }

        override fun publish(
            templateKey: String,
            version: Int,
            actor: String,
        ): MsgTemplateRow? {
            val index = rows.indexOfFirst { it.templateKey == templateKey && it.version == version }
            if (index >= 0 && rows[index].status == TemplateStatus.DRAFT) {
                rows[index] = rows[index].copy(status = TemplateStatus.PUBLISHED, updateBy = actor)
            }
            return findByKeyAndVersion(templateKey, version)
        }
    }

    // ------------------------------------------------------------------ 规则端点（5 path）

    private fun upsert(
        ruleKey: String = "wf-rule",
        sendMode: MessageRuleUpsert.SendMode? = null,
        mergeWindowSec: Int? = null,
        version: Long? = null,
    ) = MessageRuleUpsert(
        ruleKey = ruleKey,
        name = "规则",
        eventType = "document.created",
        channelKey = "in-site",
        templateKey = "tpl-x",
        recipientRules = listOf(RecipientRuleDef.Initiator),
        sendMode = sendMode,
        mergeWindowSec = mergeWindowSec,
        version = version,
    )

    @Test
    fun `规则全链——create get publish enable update disable page（wire 投影与命令直传）`() {
        val created = ruleController.createMessageRule(upsert(), null).body!!
        assertEquals("wf-rule", created.ruleKey)
        assertEquals(MessageRule.SendMode.IMMEDIATE, created.sendMode, "缺省 IMMEDIATE 经 sendModeOrDefault")
        assertEquals(RuleStatus.DISABLED.name, created.status.value)

        assertEquals("wf-rule", ruleController.getMessageRule("wf-rule").body!!.ruleKey)

        // 发布/启用走端点（锁定版来源 = 模板仓最高已发布版）
        templateService.create("tpl-x", "in-site", "标题 {{businessKey}}", "正文 {{businessKey}}")
        templateService.publish("tpl-x")
        assertEquals(1, ruleController.publishMessageRule("wf-rule", null).body!!.lockedTemplateVersion)
        assertEquals(
            RuleStatus.ENABLED.name,
            ruleController
                .enableMessageRule("wf-rule", null)
                .body!!
                .status.value,
        )

        // MERGE 载荷经 mergeWindowOrNull 直传（sendModeOrDefault MERGE 映射）
        val edited =
            ruleController
                .updateMessageRule(
                    "wf-rule",
                    upsert(sendMode = MessageRuleUpsert.SendMode.MERGE, mergeWindowSec = 300, version = created.versionNo + 1),
                    null,
                ).body!!
        assertEquals(RuleStatus.DISABLED.wire, edited.status.value, "编辑置回 DISABLED 待发布")
        assertEquals("MERGE", edited.sendMode.value, "MERGE 经 sendModeOrDefault 映射")
        assertEquals(300, edited.mergeWindowSec)
        assertEquals(1, ruleRepository.lastUpdate?.second?.expectedVersionNo, "乐观锁回传 = 载荷 version")

        assertEquals(
            "DISABLED",
            ruleController
                .disableMessageRule("wf-rule", null)
                .body!!
                .status.value,
        )

        // 分页（status/eventType 筛选直传——空页与命中页双臂）
        val page = ruleController.listMessageRules(1, 10, "document.created", "ENABLED").body!!
        assertEquals(0, page.items.size, "已停用不混入 ENABLED 页")
        assertEquals(0, page.total)
        val hitPage = ruleController.listMessageRules(1, 10, "document.created", "DISABLED").body!!
        assertEquals(listOf("wf-rule"), hitPage.items.map { it.ruleKey }, "命中页 wire 投影")
        assertEquals(1, hitPage.total)
    }

    @Test
    fun `规则端点守卫——PUT ruleKey 错配 422 status 值域非法 422 get 缺失 40403`() {
        val ex =
            assertFailsWith<KortexException> {
                ruleController.updateMessageRule("path-key", upsert(ruleKey = "body-key"), null)
            }
        assertEquals(42201, ex.errorCode.code, "载荷 ruleKey 与路径不一致")

        val ex2 = assertFailsWith<KortexException> { ruleController.listMessageRules(1, 10, null, "BOGUS") }
        assertEquals(42201, ex2.errorCode.code, "status 值域非法显式拒")

        val ex3 = assertFailsWith<KortexException> { ruleController.getMessageRule("ghost") }
        assertEquals(40403, ex3.errorCode.code)
    }

    // ------------------------------------------------------------------ 模板端点（3 path + 分页）

    @Test
    fun `模板全链——create get update publish list（channelKey 过滤 + 内存分页）`() {
        val created =
            templateController
                .createMessageTemplate(
                    MessageTemplateUpsert("tpl-a", "in-site", "标题 {{businessKey}}", "正文"),
                    null,
                ).body!!
        assertEquals("tpl-a", created.templateKey)
        assertEquals(TemplateStatus.DRAFT.name, created.status.value)

        val updated =
            templateController
                .updateMessageTemplate(
                    "tpl-a",
                    MessageTemplateUpsert("tpl-a", "in-site", "标题 v2 {{businessKey}}", "正文 v2"),
                    null,
                ).body!!
        assertEquals("标题 v2 {{businessKey}}", updated.title)

        assertEquals(
            TemplateStatus.PUBLISHED.name,
            templateController
                .publishMessageTemplate("tpl-a", null)
                .body!!
                .status.value,
        )

        assertEquals("tpl-a", templateController.getMessageTemplate("tpl-a").body!!.templateKey, "get 成功路径 wire 投影")

        templateService.create("tpl-b", "other-channel", "B", "B")
        val all = templateController.listMessageTemplates(1, 10, null).body!!
        assertEquals(2, all.items.size, "channelKey 缺省 = 不过滤")
        assertEquals(2, all.total)
        val filtered = templateController.listMessageTemplates(1, 10, "other-channel").body!!
        assertEquals(listOf("tpl-b"), filtered.items.map { it.templateKey })
        // 内存分页（size 截断 + offset 越界空页）
        assertEquals(
            1,
            templateController
                .listMessageTemplates(1, 1, null)
                .body!!
                .items.size,
        )
        assertTrue(
            templateController
                .listMessageTemplates(9, 10, null)
                .body!!
                .items
                .isEmpty(),
            "offset 越界空页",
        )
    }

    @Test
    fun `模板 get 缺失 40404`() {
        assertEquals(40404, assertFailsWith<KortexException> { templateController.getMessageTemplate("ghost") }.errorCode.code)
    }
}
