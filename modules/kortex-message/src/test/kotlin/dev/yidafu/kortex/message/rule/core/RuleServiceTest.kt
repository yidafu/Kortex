package dev.yidafu.kortex.message.rule.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.message.api.RecipientRuleDef
import dev.yidafu.kortex.message.infra.MessageRegistrar
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.rule.domain.repository.MsgRuleRepository
import dev.yidafu.kortex.message.rule.domain.repository.RuleCreateCommand
import dev.yidafu.kortex.message.rule.domain.repository.RuleUpdateCommand
import dev.yidafu.kortex.message.rule.domain.table.MsgRuleRow
import dev.yidafu.kortex.message.rule.domain.table.RuleStatus
import dev.yidafu.kortex.message.rule.domain.table.SendMode
import dev.yidafu.kortex.message.template.core.TemplateService
import dev.yidafu.kortex.message.template.domain.repository.MsgTemplateRepository
import dev.yidafu.kortex.message.template.domain.repository.TemplateDraftCommand
import dev.yidafu.kortex.message.template.domain.table.MsgTemplateRow
import java.time.Clock
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/*
 * 规则资产服务单测（§2.5.9 状态机 + 42220 校验面 + CAS 0 行收口——并发臂经手写仓 fake 驱动：
 * Mockito 引用型匹配器与 Kotlin 非空参位不相容〔eq/any 返回 null 即 NPE〕，仓内测试一概手写 fake；
 * 仓层真库行为由 N2 IT 承载）。NoOpAuditRecorder 注入（审计真面 = kortex-audit 域 IT）。
 */
class RuleServiceTest {
    private val repository = FakeRuleRepository()
    private val templateRepository = FakeTemplateRepository()
    private val templateService =
        TemplateService(templateRepository, NoOpAuditRecorder, MessageRegistrar(emptyList()), MessageClock(Clock.systemUTC()))
    private val cache = ActiveRuleCache(repository, MessageClock(Clock.systemUTC()))
    private val service = RuleService(repository, templateService, cache, NoOpAuditRecorder)

    /** 规则仓 fake（内存单行 + 写路径回录；conflict = CAS 0 行臂开关） */
    class FakeRuleRepository : MsgRuleRepository() {
        var row: MsgRuleRow? = null
        var conflict = false
        var insertDropsRow = false
        var lastInsert: RuleCreateCommand? = null
        var lastUpdate: RuleUpdateCommand? = null
        var lastPublish: Triple<String, Long, Int>? = null
        var lastStatus: Triple<String, Long, RuleStatus>? = null

        override fun insert(
            cmd: RuleCreateCommand,
            actor: String,
        ) {
            lastInsert = cmd
            if (insertDropsRow) return
            // 新建初始态固化（真仓同款口径：DISABLED / locked=null / version=0 / version_no=0——服务层插入后回读可命中）
            row =
                MsgRuleRow(
                    id = 1,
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

        override fun findByKey(ruleKey: String): MsgRuleRow? = row?.takeIf { it.ruleKey == ruleKey }

        override fun updateDetails(
            ruleKey: String,
            cmd: RuleUpdateCommand,
            actor: String,
        ): MsgRuleRow? {
            lastUpdate = cmd
            if (conflict) return null
            val current = row ?: return null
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
                )
            row = updated
            return updated
        }

        override fun publish(
            ruleKey: String,
            expectedVersionNo: Long,
            lockedTemplateVersion: Int,
            actor: String,
        ): MsgRuleRow? {
            lastPublish = Triple(ruleKey, expectedVersionNo, lockedTemplateVersion)
            if (conflict) return null
            val current = row ?: return null
            val updated =
                current.copy(
                    lockedTemplateVersion = lockedTemplateVersion,
                    version = current.version + 1,
                    versionNo = expectedVersionNo + 1,
                )
            row = updated
            return updated
        }

        override fun setStatus(
            ruleKey: String,
            expectedVersionNo: Long,
            status: RuleStatus,
            actor: String,
        ): MsgRuleRow? {
            lastStatus = Triple(ruleKey, expectedVersionNo, status)
            if (conflict) return null
            val current = row ?: return null
            val updated = current.copy(status = status, versionNo = expectedVersionNo + 1)
            row = updated
            return updated
        }
    }

    /** 模板仓 fake（本测试只消费 findHighestPublishedVersion——CAS 0 行臂经 highestPublished 缺位承载） */
    class FakeTemplateRepository : MsgTemplateRepository() {
        var highestPublished: Int? = null

        override fun findHighestPublishedVersion(templateKey: String): Int? = highestPublished

        override fun insert(
            cmd: TemplateDraftCommand,
            version: Int,
            actor: String,
            now: OffsetDateTime,
        ) = throw UnsupportedOperationException("本测试未消费")

        override fun findByKeyAndVersion(
            templateKey: String,
            version: Int,
        ): MsgTemplateRow? = null

        override fun findMaxVersion(templateKey: String): Int? = null

        override fun findLatest(templateKey: String): MsgTemplateRow? = null

        override fun listAll(): List<MsgTemplateRow> = emptyList()

        override fun updateDraft(
            cmd: TemplateDraftCommand,
            version: Int,
            actor: String,
        ): MsgTemplateRow? = null

        override fun publish(
            templateKey: String,
            version: Int,
            actor: String,
        ): MsgTemplateRow? = null
    }

    private fun row(
        ruleKey: String = "r-1",
        status: RuleStatus = RuleStatus.DISABLED,
        locked: Int? = null,
        versionNo: Long = 0,
        eventType: String = "document.created",
    ) = MsgRuleRow(
        id = 1,
        tenantId = "DEFAULT",
        ruleKey = ruleKey,
        name = "规则",
        status = status,
        eventType = eventType,
        scopeFormKey = null,
        conditionScript = null,
        channelKey = "in-site",
        templateKey = "tpl-x",
        lockedTemplateVersion = locked,
        recipientRules = listOf(RecipientRuleDef.Initiator),
        ccRules = null,
        sendMode = SendMode.IMMEDIATE,
        mergeWindowSec = null,
        version = if (locked == null) 0 else 1,
        versionNo = versionNo,
        createBy = "seed",
        createTime = OffsetDateTime.now(),
        updateBy = "seed",
        updateTime = OffsetDateTime.now(),
    )

    private fun createCommand(ruleKey: String = "r-1") =
        RuleCreateCommand(
            ruleKey = ruleKey,
            name = "规则",
            eventType = "document.created",
            scopeFormKey = null,
            conditionScript = null,
            channelKey = "in-site",
            templateKey = "tpl-x",
            recipientRules = listOf(RecipientRuleDef.Initiator),
            ccRules = null,
            sendMode = SendMode.IMMEDIATE,
            mergeWindowSec = null,
        )

    @Test
    fun `create 键冲突预查 40970`() {
        repository.row = row()
        val ex = assertFailsWith<KortexException> { service.create(createCommand()) }
        assertEquals(40970, ex.errorCode.code)
    }

    @Test
    fun `create 成功——仓命令单参回录 DISABLED 初始态固化`() {
        val created = service.create(createCommand("r-new"))
        assertEquals("r-new", repository.lastInsert?.ruleKey, "创建命令单参入仓")
        assertEquals(RuleStatus.DISABLED, created.status, "新建初始 DISABLED（仓层固化）")
        assertEquals(null, created.lockedTemplateVersion)
        assertEquals(0, created.version)
    }

    @Test
    fun `接收人规则校验 42220——四类缺位全臂加全空白元素臂`() {
        val ex =
            assertFailsWith<KortexException> {
                service.validateRecipientRules(
                    listOf(
                        RecipientRuleDef.FixedUsers(emptyList()),
                        RecipientRuleDef.FixedUsers(listOf(" ")),
                        RecipientRuleDef.DispatchResult(""),
                        RecipientRuleDef.OrgRole("", "keeper"),
                        RecipientRuleDef.OrgRole("org-a", ""),
                        RecipientRuleDef.Expression(" "),
                    ),
                )
            }
        assertEquals(42220, ex.errorCode.code)
        assertEquals(6, ex.issues?.size, "六臂各一条字段级 issue")
        assertTrue(ex.issues!!.all { it.field.startsWith("recipientRules[") })

        // cc_rules 独立校验面（独立配置块同语义）
        val ccEx =
            assertFailsWith<KortexException> {
                service.validateRecipientRules(listOf(RecipientRuleDef.Initiator))
                service.create(createCommand().copy(ccRules = listOf(RecipientRuleDef.Expression(""))))
            }
        assertEquals(42220, ccEx.errorCode.code)
    }

    @Test
    fun `MERGE 窗口校验——缺窗口与零窗口双臂拒 IMMEDIATE 放行`() {
        assertFailsWith<KortexException> { service.validateSendMode(SendMode.MERGE, null) }
        assertFailsWith<KortexException> { service.validateSendMode(SendMode.MERGE, 0) }
        service.validateSendMode(SendMode.IMMEDIATE, null)
        service.validateSendMode(SendMode.IMMEDIATE, -1)
    }

    @Test
    fun `update eventType 不可改 422 versionNo 缺失 422`() {
        repository.row = row()
        val ex =
            assertFailsWith<KortexException> {
                service.update(
                    "r-1",
                    "名",
                    "task.created",
                    null,
                    null,
                    "in-site",
                    "tpl-x",
                    listOf(RecipientRuleDef.Initiator),
                    null,
                    SendMode.IMMEDIATE,
                    null,
                    0L,
                )
            }
        assertEquals(42201, ex.errorCode.code, "eventType 与既有行不一致")
        val ex2 =
            assertFailsWith<KortexException> {
                service.update(
                    "r-1",
                    "名",
                    "document.created",
                    null,
                    null,
                    "in-site",
                    "tpl-x",
                    listOf(RecipientRuleDef.Initiator),
                    null,
                    SendMode.IMMEDIATE,
                    null,
                    null,
                )
            }
        assertEquals(42201, ex2.errorCode.code, "versionNo 缺失")
    }

    @Test
    fun `update CAS 0 行 40902`() {
        repository.row = row()
        repository.conflict = true
        val ex =
            assertFailsWith<KortexException> {
                service.update(
                    "r-1",
                    "名",
                    "document.created",
                    null,
                    null,
                    "in-site",
                    "tpl-x",
                    listOf(RecipientRuleDef.Initiator),
                    null,
                    SendMode.IMMEDIATE,
                    null,
                    7L,
                )
            }
        assertEquals(40902, ex.errorCode.code)
    }

    @Test
    fun `publish 锁定版不存在 422 CAS 0 行 40902`() {
        repository.row = row()
        templateRepository.highestPublished = null
        assertEquals(42201, assertFailsWith<KortexException> { service.publish("r-1") }.errorCode.code)

        templateRepository.highestPublished = 2
        repository.conflict = true
        assertEquals(40902, assertFailsWith<KortexException> { service.publish("r-1") }.errorCode.code)
    }

    @Test
    fun `enable 未发布 40972 已启用幂等 CAS 0 行 40902`() {
        repository.row = row(locked = null)
        assertEquals(40972, assertFailsWith<KortexException> { service.enable("r-1") }.errorCode.code)

        repository.row = row(locked = 1, status = RuleStatus.ENABLED, versionNo = 3)
        assertEquals(RuleStatus.ENABLED, service.enable("r-1").status, "已启用幂等短路")

        repository.row = row(locked = 1, status = RuleStatus.DISABLED, versionNo = 3)
        repository.conflict = true
        assertEquals(40902, assertFailsWith<KortexException> { service.enable("r-1") }.errorCode.code)
    }

    @Test
    fun `disable 成功路径——ENABLED 行停用落库置回 ccRules 编辑面 MERGE 正窗口放行`() {
        // disable 成功路径（非幂等短路臂）：ENABLED 行 → CAS 停用落库
        repository.row = row(status = RuleStatus.ENABLED, versionNo = 5)
        val disabled = service.disable("r-1")
        assertEquals(RuleStatus.DISABLED, disabled.status)
        assertEquals(5L, repository.lastStatus?.second, "乐观锁 = 既有 versionNo")

        // cc_rules 独立校验面（update 通道）+ 合法 FIXED_USERS / DISPATCH_RESULT 双臂
        repository.row = row(versionNo = 6)
        val edited =
            service.update(
                "r-1",
                "规则 v2",
                "document.created",
                null,
                null,
                "in-site",
                "tpl-x",
                listOf(RecipientRuleDef.FixedUsers(listOf("alice")), RecipientRuleDef.DispatchResult("handler")),
                listOf(RecipientRuleDef.Initiator),
                SendMode.MERGE,
                300,
                6L,
            )
        assertEquals(RuleStatus.DISABLED, edited.status)
        assertEquals(SendMode.MERGE, edited.sendMode)
        assertEquals(300, edited.mergeWindowSec)
        service.validateSendMode(SendMode.MERGE, 300)

        // ActorContext 在场 → 操作人快照盖戳（SYSTEM 兜底臂由无上下文用例承载）
        dev.yidafu.kortex.common.actor.ActorContext
            .set(
                dev.yidafu.kortex.common.actor
                    .ActorSnapshot(username = "alice", name = "甲"),
            )
        try {
            repository.row = row(versionNo = 7, status = RuleStatus.ENABLED)
            assertEquals(RuleStatus.DISABLED, service.disable("r-1").status)
        } finally {
            dev.yidafu.kortex.common.actor.ActorContext
                .clear()
        }
    }

    @Test
    fun `create 回读缺失防御臂——插入后行缺失即IllegalStateException`() {
        repository.insertDropsRow = true
        val ex =
            assertFailsWith<IllegalStateException> { service.create(createCommand("r-drop")) }
        assertTrue(ex.message.orEmpty().contains("r-drop"))
    }

    @Test
    fun `disable 已停用幂等 CAS 0 行 40902 get 40403`() {
        repository.row = row(status = RuleStatus.DISABLED)
        assertEquals(RuleStatus.DISABLED, service.disable("r-1").status, "已停用幂等短路")

        repository.row = row(status = RuleStatus.ENABLED, versionNo = 3)
        repository.conflict = true
        assertEquals(40902, assertFailsWith<KortexException> { service.disable("r-1") }.errorCode.code)

        repository.row = null
        assertEquals(40403, assertFailsWith<KortexException> { service.get("r-1") }.errorCode.code)
    }
}
