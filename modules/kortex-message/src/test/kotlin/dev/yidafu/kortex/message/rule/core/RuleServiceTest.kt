package dev.yidafu.kortex.message.rule.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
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
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.Clock
import java.time.OffsetDateTime

/*
 * 规则资产服务单测（状态机 + 42220 校验面 + CAS 0 行收口——并发臂经手写仓 fake 驱动：
 * Mockito 引用型匹配器与 Kotlin 非空参位不相容〔eq/any 返回 null 即 NPE〕，仓内测试一概手写 fake；
 * 仓层真库行为由 N2 IT 承载）。NoOpAuditRecorder 注入（审计真面 = kortex-audit 域 IT）。
 */
class RuleServiceTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        /**
         * 模板仓 fake（本测试只消费 findHighestPublishedVersion——CAS 0 行臂经 highestPublished 缺位承载）。
         * 与同包 RuleMatcherPureTest 同名不同实现：提到文件级 private 会同包重声明
         * （Kotlin 对同包同名顶层类报 Redeclaration），故留作 spec 内局部类，名与签名与迁移前一致。
         */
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

        val repository = FakeRuleRepository()
        val templateRepository = FakeTemplateRepository()
        val templateService =
            TemplateService(templateRepository, NoOpAuditRecorder, MessageRegistrar(emptyList()), MessageClock(Clock.systemUTC()))
        val cache = ActiveRuleCache(repository, MessageClock(Clock.systemUTC()))
        val service = RuleService(repository, templateService, cache, NoOpAuditRecorder)

        fun row(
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

        fun createCommand(ruleKey: String = "r-1") =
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

        test("create 键冲突预查 40970") {
            repository.row = row()
            val ex = shouldThrow<KortexException> { service.create(createCommand()) }
            ex.errorCode.code shouldBe 40970
        }

        test("create 成功——仓命令单参回录 DISABLED 初始态固化") {
            val created = service.create(createCommand("r-new"))
            withClue("创建命令单参入仓") { repository.lastInsert?.ruleKey shouldBe "r-new" }
            withClue("新建初始 DISABLED（仓层固化）") { created.status shouldBe RuleStatus.DISABLED }
            created.lockedTemplateVersion.shouldBeNull()
            created.version shouldBe 0
        }

        test("接收人规则校验 42220——四类缺位全臂加全空白元素臂") {
            val ex =
                shouldThrow<KortexException> {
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
            ex.errorCode.code shouldBe 42220
            withClue("六臂各一条字段级 issue") { ex.issues?.size shouldBe 6 }
            ex.issues!!.all { it.field.startsWith("recipientRules[") }.shouldBeTrue()

            // cc_rules 独立校验面（独立配置块同语义）
            val ccEx =
                shouldThrow<KortexException> {
                    service.validateRecipientRules(listOf(RecipientRuleDef.Initiator))
                    service.create(createCommand().copy(ccRules = listOf(RecipientRuleDef.Expression(""))))
                }
            ccEx.errorCode.code shouldBe 42220
        }

        test("MERGE 窗口校验——缺窗口与零窗口双臂拒 IMMEDIATE 放行") {
            // 两臂同码面：缺窗口与零窗口均走 ErrorCodes.VALIDATION_FAILED（RuleService.kt:224/:227）
            val noWindow = shouldThrow<KortexException> { service.validateSendMode(SendMode.MERGE, null) }
            noWindow.errorCode.code shouldBe 42201
            val zeroWindow = shouldThrow<KortexException> { service.validateSendMode(SendMode.MERGE, 0) }
            zeroWindow.errorCode.code shouldBe 42201
            // IMMEDIATE 放行臂的语义 = 不抛（原为裸调用，写坏成也拒不可见）
            shouldNotThrowAny { service.validateSendMode(SendMode.IMMEDIATE, null) }
            shouldNotThrowAny { service.validateSendMode(SendMode.IMMEDIATE, -1) }
        }

        test("update eventType 不可改 422 versionNo 缺失 422") {
            repository.row = row()
            val ex =
                shouldThrow<KortexException> {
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
            withClue("eventType 与既有行不一致") { ex.errorCode.code shouldBe 42201 }
            val ex2 =
                shouldThrow<KortexException> {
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
            withClue("versionNo 缺失") { ex2.errorCode.code shouldBe 42201 }
        }

        test("update CAS 0 行 40902") {
            repository.row = row()
            repository.conflict = true
            val ex =
                shouldThrow<KortexException> {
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
            ex.errorCode.code shouldBe 40902
        }

        test("publish 锁定版不存在 422 CAS 0 行 40902") {
            repository.row = row()
            templateRepository.highestPublished = null
            val missingVersion = shouldThrow<KortexException> { service.publish("r-1") }
            missingVersion.errorCode.code shouldBe 42201

            templateRepository.highestPublished = 2
            repository.conflict = true
            val conflictEx = shouldThrow<KortexException> { service.publish("r-1") }
            conflictEx.errorCode.code shouldBe 40902
        }

        test("enable 未发布 40972 已启用幂等 CAS 0 行 40902") {
            repository.row = row(locked = null)
            val unpublished = shouldThrow<KortexException> { service.enable("r-1") }
            unpublished.errorCode.code shouldBe 40972

            repository.row = row(locked = 1, status = RuleStatus.ENABLED, versionNo = 3)
            withClue("已启用幂等短路") { service.enable("r-1").status shouldBe RuleStatus.ENABLED }

            repository.row = row(locked = 1, status = RuleStatus.DISABLED, versionNo = 3)
            repository.conflict = true
            val conflictEx = shouldThrow<KortexException> { service.enable("r-1") }
            conflictEx.errorCode.code shouldBe 40902
        }

        test("disable 成功路径——ENABLED 行停用落库置回 ccRules 编辑面 MERGE 正窗口放行") {
            // disable 成功路径（非幂等短路臂）：ENABLED 行 → CAS 停用落库
            repository.row = row(status = RuleStatus.ENABLED, versionNo = 5)
            val disabled = service.disable("r-1")
            disabled.status shouldBe RuleStatus.DISABLED
            withClue("乐观锁 = 既有 versionNo") { repository.lastStatus?.second shouldBe 5L }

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
            edited.status shouldBe RuleStatus.DISABLED
            edited.sendMode shouldBe SendMode.MERGE
            edited.mergeWindowSec shouldBe 300
            service.validateSendMode(SendMode.MERGE, 300)

            // ActorContext 在场 → 操作人快照盖戳（SYSTEM 兜底臂由无上下文用例承载）
            ActorContext
                .set(
                    ActorSnapshot(username = "alice", name = "甲"),
                )
            try {
                repository.row = row(versionNo = 7, status = RuleStatus.ENABLED)
                service.disable("r-1").status shouldBe RuleStatus.DISABLED
            } finally {
                ActorContext
                    .clear()
            }
        }

        test("create 回读缺失防御臂——插入后行缺失即IllegalStateException") {
            repository.insertDropsRow = true
            val ex =
                shouldThrow<IllegalStateException> { service.create(createCommand("r-drop")) }
            ex.message.orEmpty() shouldContain "r-drop"
        }

        test("disable 已停用幂等 CAS 0 行 40902 get 40403") {
            repository.row = row(status = RuleStatus.DISABLED)
            withClue("已停用幂等短路") { service.disable("r-1").status shouldBe RuleStatus.DISABLED }

            repository.row = row(status = RuleStatus.ENABLED, versionNo = 3)
            repository.conflict = true
            val conflictEx = shouldThrow<KortexException> { service.disable("r-1") }
            conflictEx.errorCode.code shouldBe 40902

            repository.row = null
            val missing = shouldThrow<KortexException> { service.get("r-1") }
            missing.errorCode.code shouldBe 40403
        }
    })

/** 规则仓 fake（内存单行 + 写路径回录；conflict = CAS 0 行臂开关） */
private class FakeRuleRepository : MsgRuleRepository() {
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
