package dev.yidafu.kortex.message.rule.core

import dev.yidafu.kortex.message.api.RecipientRuleDef
import dev.yidafu.kortex.message.channel.core.ChannelDirectory
import dev.yidafu.kortex.message.channel.domain.repository.MsgChannelRepository
import dev.yidafu.kortex.message.channel.domain.table.MsgChannelRow
import dev.yidafu.kortex.message.infra.MessageRegistrar
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.rule.domain.repository.MsgRuleRepository
import dev.yidafu.kortex.message.rule.domain.table.MsgRuleTable
import dev.yidafu.kortex.message.template.core.TemplateService
import dev.yidafu.kortex.message.template.domain.repository.MsgTemplateRepository
import dev.yidafu.kortex.message.template.domain.repository.TemplateDraftCommand
import dev.yidafu.kortex.message.template.domain.table.MsgTemplateRow
import dev.yidafu.kortex.message.template.domain.table.TemplateStatus
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.time.Clock
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.springframework.beans.factory.ObjectProvider

/*
 * 匹配决策内核纯 JVM 单测（§2.5.1 匹配算法细臂——IT 真库不便触达的隔离/缺省臂）：
 * ① 逐规则异常隔离（onFailure 臂——渠道仓抛异常 → 单规则跳过不塌整事件）；
 * ② 空白条件脚本视同无条件（isNotBlank 守卫短路面）；③ 仅 CC 收件（TO 空集 + CC 非空）；
 * ④ locked 缺位 → 渠道默认模板回退（primary null 臂）；⑤ 无 MeterRegistry 装配态（观测面缺省静默）；
 * ⑥ ctx/渲染上下文纯函数键值矩阵。行载体 = ResultRow.createAndFillValues 直构（仓 fake 同款手写形态）。
 */
class RuleMatcherPureTest {
    private class FixedProvider<T : Any>(
        private val value: T?,
    ) : ObjectProvider<T> {
        override fun getIfAvailable(): T? = value
    }

    private class FakeRuleRowSource(
        private val rows: List<ResultRow>,
    ) : MsgRuleRepository() {
        override fun listActiveRows(): List<ResultRow> = rows
    }

    private class FakeTemplateRepository : MsgTemplateRepository() {
        val rows = mutableListOf<MsgTemplateRow>()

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

        override fun insert(
            cmd: TemplateDraftCommand,
            version: Int,
            actor: String,
            now: OffsetDateTime,
        ) {
            rows.add(
                MsgTemplateRow(
                    id = version.toLong(),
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

        override fun updateDraft(
            cmd: TemplateDraftCommand,
            version: Int,
            actor: String,
        ): MsgTemplateRow? = null

        override fun publish(
            templateKey: String,
            version: Int,
            actor: String,
        ): MsgTemplateRow? {
            val index = rows.indexOfFirst { it.templateKey == templateKey && it.version == version }
            if (index >= 0 && rows[index].status == TemplateStatus.DRAFT) {
                rows[index] = rows[index].copy(status = TemplateStatus.PUBLISHED)
            }
            return findByKeyAndVersion(templateKey, version)
        }
    }

    private class FakeChannelRepository(
        private val rows: List<MsgChannelRow> = emptyList(),
        private val failListAll: Boolean = false,
    ) : MsgChannelRepository() {
        override fun listAll(): List<MsgChannelRow> {
            if (failListAll) error("渠道仓异常注入")
            return rows
        }
    }

    private class StubEvaluator(
        private val result: Any?,
    ) : ExpressionEvaluator {
        override fun evaluate(
            script: String,
            variables: Map<String, Any?>,
        ): Any? = result
    }

    private fun channelRow(
        channelKey: String,
        defaultTemplateKey: String?,
        enabled: Boolean = true,
    ) = MsgChannelRow(
        id = 1,
        tenantId = "DEFAULT",
        channelKey = channelKey,
        source = "CORE",
        name = channelKey,
        defaultTemplateKey = defaultTemplateKey,
        configSchema = null,
        configCiphertext = null,
        rateLimitPerMin = 0,
        retryMax = 5,
        sendTimeoutSec = 60,
        status = if (enabled) "ENABLED" else "DISABLED",
        healthStatus = "OK",
        lastHealthAt = null,
        versionNo = 1,
        createBy = "t",
        createTime = NOW,
        updateBy = "t",
        updateTime = NOW,
    )

    /** 规则行直构（ResultRow 工厂——MsgRuleRow.of 全字段投影面） */
    private fun ruleRow(
        ruleKey: String,
        conditionScript: String?,
        recipientRules: List<RecipientRuleDef>,
        ccRules: List<RecipientRuleDef>? = null,
        locked: Int? = 1,
        templateKey: String = "tpl-1",
        channelKey: String = "in-site",
        sendMode: String = "IMMEDIATE",
        mergeWindowSec: Int? = null,
    ): ResultRow =
        ResultRow.createAndFillValues(
            buildMap {
                put(MsgRuleTable.id, EntityID(1L, MsgRuleTable))
                put(MsgRuleTable.tenantId, "DEFAULT")
                put(MsgRuleTable.ruleKey, ruleKey)
                put(MsgRuleTable.name, "规则")
                put(MsgRuleTable.status, "ENABLED")
                put(MsgRuleTable.eventType, "it.event.pure")
                put(MsgRuleTable.scopeFormKey, null)
                put(MsgRuleTable.conditionScript, conditionScript)
                put(MsgRuleTable.channelKey, channelKey)
                put(MsgRuleTable.templateKey, templateKey)
                put(MsgRuleTable.lockedTemplateVersion, locked)
                put(MsgRuleTable.recipientRules, recipientRules)
                put(MsgRuleTable.ccRules, ccRules)
                put(MsgRuleTable.sendMode, sendMode)
                put(MsgRuleTable.mergeWindowSec, mergeWindowSec)
                put(MsgRuleTable.version, 1)
                put(MsgRuleTable.versionNo, 1L)
                put(MsgRuleTable.createBy, "t")
                put(MsgRuleTable.createTime, NOW)
                put(MsgRuleTable.updateBy, "t")
                put(MsgRuleTable.updateTime, NOW)
            },
        )

    private fun templateRow(
        templateKey: String,
        title: String,
        body: String,
    ) = MsgTemplateRow(
        id = 1,
        tenantId = "DEFAULT",
        templateKey = templateKey,
        version = 1,
        channelKey = "in-site",
        title = title,
        body = body,
        status = TemplateStatus.PUBLISHED,
        createBy = "t",
        createTime = NOW,
        updateBy = "t",
        updateTime = NOW,
    )

    private fun matcher(
        rules: List<ResultRow>,
        templates: List<MsgTemplateRow>,
        channels: List<MsgChannelRow> = emptyList(),
        channelFail: Boolean = false,
        registry: SimpleMeterRegistry? = SimpleMeterRegistry(),
    ): RuleMatcher {
        val clock = MessageClock(Clock.systemUTC())
        val templateService =
            TemplateService(
                FakeTemplateRepository().apply { rows.addAll(templates) },
                dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder,
                MessageRegistrar(emptyList()),
                clock,
            )
        return RuleMatcher(
            ActiveRuleCache(FakeRuleRowSource(rules), clock),
            RecipientResolver(StubEvaluator(null), FixedProvider(null), FixedProvider(null)),
            templateService,
            ChannelDirectory(FakeChannelRepository(channels, channelFail), clock),
            StubEvaluator(null),
            FixedProvider(registry),
        )
    }

    private fun event(
        payload: kotlinx.serialization.json.JsonObject = buildJsonObject { put("initiator", JsonPrimitive("alice")) },
        businessKey: String? = "BK-1",
        formKey: String? = null,
        taskId: String? = null,
        actor: String? = "alice",
    ) = MessageRoutingEvent(
        eventId = "e-1",
        eventType = "it.event.pure",
        occurredAt = NOW,
        actorUsername = actor,
        traceId = null,
        businessKey = businessKey,
        formKey = formKey,
        taskId = taskId,
        payload = payload,
    )

    @Test
    fun `逐规则异常隔离——渠道仓抛异常单规则跳过整事件不塌`() {
        val m =
            matcher(
                rules = listOf(ruleRow("r-1", null, listOf(RecipientRuleDef.Initiator))),
                templates = listOf(templateRow("tpl-1", "标题 {{businessKey}}", "正文")),
                channelFail = true,
            )
        val outcome = m.route(event())
        assertTrue(outcome.messages.isEmpty() && outcome.notes.isEmpty(), "决策异常规则静默跳过（WARN 留痕）——不塌整事件")
    }

    @Test
    fun `空白条件脚本视同无条件守卫短路面`() {
        val m =
            matcher(
                rules = listOf(ruleRow("r-blank", "   ", listOf(RecipientRuleDef.Initiator))),
                templates = listOf(templateRow("tpl-1", "标题 {{businessKey}}", "正文")),
                channels = listOf(channelRow("in-site", null)),
            )
        val outcome = m.route(event())
        assertEquals(listOf("r-blank:1"), outcome.notes, "空白脚本不进求值——直接参与匹配")
    }

    @Test
    fun `仅 CC 收件——TO 空集与 CC 非空组合产出独立抄送行`() {
        val m =
            matcher(
                rules =
                    listOf(
                        ruleRow(
                            "r-cc-only",
                            null,
                            listOf(RecipientRuleDef.TaskAssignee),
                            ccRules = listOf(RecipientRuleDef.FixedUsers(listOf("carol"))),
                        ),
                    ),
                templates = listOf(templateRow("tpl-1", "标题 {{businessKey}}", "正文")),
                channels = listOf(channelRow("in-site", null)),
            )
        val outcome = m.route(event(payload = buildJsonObject { }))
        assertEquals(1, outcome.messages.size)
        val cc = outcome.messages.single()
        assertEquals("carol", cc.recipientId)
        assertEquals("CC", cc.recipientType)
        assertEquals(listOf("r-cc-only:1"), outcome.notes)
    }

    @Test
    fun `locked 缺位——渠道默认模板回退与无 MeterRegistry 装配态静默`() {
        // registry 缺省装配（观测面 null 臂）+ locked=NULL 漂移 → primary 缺 → 渠道默认模板回退
        val m =
            matcher(
                rules =
                    listOf(
                        ruleRow("r-lock-null", null, listOf(RecipientRuleDef.Initiator), locked = null, templateKey = "tpl-missing"),
                    ),
                templates = listOf(templateRow("tpl-fallback", "兜底 {{businessKey}}", "兜底正文")),
                channels = listOf(channelRow("in-site", "tpl-fallback")),
                registry = null,
            )
        val outcome = m.route(event())
        assertEquals(1, outcome.messages.size)
        val draft = outcome.messages.single()
        assertEquals("tpl-fallback", draft.templateKey, "locked 缺位视同失败——回退渠道默认模板")
        assertEquals("兜底 BK-1", draft.title)
    }

    @Test
    fun `渲染失败计数——MeterRegistry 在场时 render failure 递增（观测面双臂）`() {
        val registry = SimpleMeterRegistry()
        val m =
            matcher(
                rules = listOf(ruleRow("r-rigid", null, listOf(RecipientRuleDef.Initiator), templateKey = "tpl-rigid")),
                templates = listOf(templateRow("tpl-rigid", "刚性 {{missingKey}}", "正文 {{missingKey}}")),
                channels = listOf(channelRow("in-site", null)),
                registry = registry,
            )
        val outcome = m.route(event())
        assertEquals(1, outcome.messages.size, "第三级原文宽松兜底——消息不丢")
        assertTrue(registry.counter(RuleMatcher.RENDER_FAILURE_METRIC).count() >= 1.0, "严格失败计数递增")
    }

    @Test
    fun `条件 ctx 与渲染上下文键值矩阵——四 scope 键与非空业务键`() {
        val full = event(businessKey = "BK-9", formKey = "form-a", taskId = "t-9")
        val ctx = RuleMatcher.conditionContextOf(full)
        assertEquals("it.event.pure", ctx["eventType"])
        assertEquals("BK-9", ctx["businessKey"])
        assertEquals("form-a", ctx["formKey"])
        assertEquals("t-9", ctx["taskId"])

        val bare = event(businessKey = null, formKey = null, taskId = null)
        val bareCtx = RuleMatcher.conditionContextOf(bare)
        assertTrue("businessKey" !in bareCtx && "formKey" !in bareCtx && "taskId" !in bareCtx, "null 键不注入 ctx")

        val render = RuleMatcher.renderContextOf(full)
        assertEquals("alice", render["initiator"], "payload initiator 优先")
        assertEquals("alice", render["initiatorName"], "initiatorName 兜底 actor 快照")

        val actorFallback = RuleMatcher.renderContextOf(event(actor = "root", payload = buildJsonObject { }))
        assertEquals("root", actorFallback["initiator"], "payload 缺键 → actor 快照兜底")
    }

    private companion object {
        private val NOW: OffsetDateTime = OffsetDateTime.parse("2026-11-17T00:00:00Z")
    }
}
