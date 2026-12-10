package dev.yidafu.kortex.message.rule

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.MessageEvents
import dev.yidafu.kortex.message.api.RecipientRuleDef
import dev.yidafu.kortex.message.channel.core.ChannelDirectory
import dev.yidafu.kortex.message.channel.domain.repository.MsgChannelRepository
import dev.yidafu.kortex.message.core.InSiteChannelAdapter
import dev.yidafu.kortex.message.delivery.core.MergeWindowService
import dev.yidafu.kortex.message.delivery.domain.repository.DeadLetterRepository
import dev.yidafu.kortex.message.delivery.domain.repository.OutboxMessageRepository
import dev.yidafu.kortex.message.delivery.domain.repository.SendLogRepository
import dev.yidafu.kortex.message.infra.MessageRegistrar
import dev.yidafu.kortex.message.infra.MessageTransactions
import dev.yidafu.kortex.message.infra.ScriptExpressionEvaluator
import dev.yidafu.kortex.message.notification.domain.repository.NotificationRepository
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.outbox.core.OutboxMatcher
import dev.yidafu.kortex.message.outbox.core.OutboxPublisherImpl
import dev.yidafu.kortex.message.outbox.domain.repository.OutboxEventRepository
import dev.yidafu.kortex.message.outbox.domain.table.EventMatchStatus
import dev.yidafu.kortex.message.rule.core.ActiveRuleCache
import dev.yidafu.kortex.message.rule.core.MessageRoutingEvent
import dev.yidafu.kortex.message.rule.core.MessageRoutingOutcome
import dev.yidafu.kortex.message.rule.core.RecipientResolver
import dev.yidafu.kortex.message.rule.core.RuleMatcher
import dev.yidafu.kortex.message.rule.core.RuleService
import dev.yidafu.kortex.message.rule.domain.repository.MsgRuleRepository
import dev.yidafu.kortex.message.rule.domain.repository.RuleCreateCommand
import dev.yidafu.kortex.message.rule.domain.table.RuleStatus
import dev.yidafu.kortex.message.rule.domain.table.SendMode
import dev.yidafu.kortex.message.template.core.TemplateService
import dev.yidafu.kortex.message.template.domain.repository.MsgTemplateRepository
import dev.yidafu.kortex.message.template.domain.table.TemplateStatus
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import dev.yidafu.kortex.workforce.api.OrgQueryApi
import dev.yidafu.kortex.workforce.api.OrgStatus
import dev.yidafu.kortex.workforce.api.OrgType
import dev.yidafu.kortex.workforce.api.OrgUnitView
import dev.yidafu.kortex.workforce.api.PersonProfileApi
import dev.yidafu.kortex.workforce.api.PersonProfileView
import dev.yidafu.kortex.workforce.api.PersonStatus
import dev.yidafu.kortex.workforce.api.PersonSummaryView
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.sql.Connection
import java.sql.Statement
import java.time.Clock
import java.time.OffsetDateTime
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.datetime.Instant as KxInstant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeEach
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/*
 * N2 规则/模板/匹配 IT（N2 七条逐项断言；行为基线 = 原仓
 * RuleMatcherConditionTest / RecipientPruneTest / TemplateRendererTest 对照 + 对账清偿）：
 * ① 匹配矩阵（作用域 form_key 相等/NULL=全部 / 事件类型过滤）；② fail-closed（求值异常 = 不匹配）；
 * ③ 六类接收人边界（DISPATCH_RESULT 取数三序 / ORG_ROLE 交集 / EXPRESSION / 空白剪枝）；④ 发布锁与
 * 状态机（publish 锁最高已发布版 / 锁定版缺位回退渠道默认 / enable 未发布 40972 / 编辑置回 DISABLED
 * locked 不清空 / CAS 40902）；⑤ 渲染兜底 C-36 三级逐段；⑥ 注册表 ↔ 种子规则对账断言（11-10 清偿）；
 * ⑦ 种子幂等重跑零副作用。
 *
 * 建表 + 种子 = V22 迁移真身（三表 + 17 规则 + 17 模板 + in-site 渠道）；决策段经 RouteKernel 真链
 * （RuleMatcher → RecipientResolver → TemplateService/TemplateRenderer → QuickJS），落库外壳经
 * OutboxMatcher（N2 边界：消息行不落库，事件置 MATCHED + note——kx_outbox_message 随 N3）。
 */
@SpringBootTest(classes = [N2RuleMatchingIT.Cfg::class])
class N2RuleMatchingIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        init {
            pg.start()
        }

        const val SEED_RULE_COUNT = 17
        const val SEED_TEMPLATE_COUNT = 17
        const val MERGE_WINDOW_SEED_KEYS =
            "default-wo-deadline-urge,default-wo-overdue,default-tto-breach,default-ttr-breach," +
                "default-escalation-fired,default-node-task-urged"
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        OutboxPublisherImpl::class,
        OutboxMatcher::class,
        OutboxEventRepository::class,
        MessageTransactions::class,
        MsgRuleRepository::class,
        MsgTemplateRepository::class,
        MsgChannelRepository::class,
        // N3 接线（matchOne 落库外壳依赖：消息仓 + 合并窗口 + 注册表 + 站内信 + 通知仓）
        OutboxMessageRepository::class,
        DeadLetterRepository::class,
        SendLogRepository::class,
        MergeWindowService::class,
        MessageRegistrar::class,
        InSiteChannelAdapter::class,
        NotificationRepository::class,
        TemplateService::class,
        RuleService::class,
        ActiveRuleCache::class,
        RecipientResolver::class,
        ChannelDirectory::class,
        RuleMatcher::class,
        ScriptExpressionEvaluator::class,
        ScriptFunctionRegistry::class,
        BoundScriptEvaluator::class,
        SpiRegistry::class,
        FakeOrgQuery::class,
        FakePersonProfile::class,
    )
    class Cfg {
        @Bean
        fun dataSource(): DataSource =
            PGSimpleDataSource().apply {
                setURL(pg.jdbcUrl)
                user = pg.username
                password = pg.password
            }

        @Bean
        fun messageClock(): MessageClock = MessageClock(Clock.systemUTC())

        @Bean
        fun pluginStateSource(): PluginStateSource = PluginStateSource { true }

        @Bean
        fun auditRecorder(): AuditRecorder = NoOpAuditRecorder

        /** 渲染失败计数观测面（C-36 回退链 render.failure——kortex.message.render.failure 指标键） */
        @Bean
        fun meterRegistry(): SimpleMeterRegistry = SimpleMeterRegistry()

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { applyAll() }
    }

    /**
     * 建表 + 种子 = 迁移真身（V3 出箱 + V11 匹配列 + V22 规则/模板/渠道——序即文件序；⑦ 重跑幂等断言
     * 同源——零双源）。V3/V11 无 IF NOT EXISTS 非幂等，每 JVM 只应用一次（伴生集合守卫）；V22 全量
     * 幂等（CREATE IF NOT EXISTS + ON CONFLICT DO NOTHING）重放即 ⑦ 断言本体。
     */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun applyAll() {
            listOf(
                "V3__platform_core.sql",
                "V11__message_outbox_match.sql",
                "V22__message_rule_template.sql",
                // N3 接线：matchOne 落库外壳（kx_outbox_message）随 V23 在链——N2 建表面同步扩域
                "V23__message_delivery_notification.sql",
            ).forEach { file ->
                if (file != SEED_FILE && !appliedOnce.add(file)) return@forEach
                val sql =
                    SchemaBoot::class.java.classLoader
                        .getResource(file)!!
                        .readText()
                ds.connection.use { conn: Connection -> conn.createStatement().use { stmt -> stmt.execute(sql) } }
            }
        }

        companion object {
            private const val SEED_FILE = "V22__message_rule_template.sql"
            private val appliedOnce = mutableSetOf<String>()
        }
    }

    /** ORG_ROLE 圈人 fake（org-a 子树 [1,2] 成员 alice/carol/dave） */
    class FakeOrgQuery : OrgQueryApi {
        override fun getOrg(orgId: Long) = null

        override fun getOrgByKey(orgKey: String) = null

        override fun listChildren(
            parentId: Long?,
            includeDisabled: Boolean,
        ) = emptyList<OrgUnitView>()

        override fun listSubtree(
            orgKey: String,
            includeDisabled: Boolean,
        ): List<OrgUnitView> =
            if (orgKey == "org-a") {
                listOf(
                    OrgUnitView(1L, "org-a", "A", OrgType.DEPT, null, "/1", OrgStatus.ENABLED),
                    OrgUnitView(2L, "org-b", "B", OrgType.DEPT, 1L, "/1/2", OrgStatus.ENABLED),
                )
            } else {
                emptyList()
            }

        override fun resolveCompany(orgId: Long) = null

        override fun listCrewMembers(crewOrgId: Long) = emptyList<PersonSummaryView>()

        override fun listOrgMembers(orgId: Long) = emptyList<PersonSummaryView>()

        override fun listOrgMembersByOrgIds(orgIds: Collection<Long>) =
            listOf(
                PersonSummaryView(1L, "alice", "甲", PersonStatus.ACTIVE),
                PersonSummaryView(2L, "carol", "丙", PersonStatus.ACTIVE),
                PersonSummaryView(3L, "dave", "丁", PersonStatus.ACTIVE),
            )

        override fun listByCrewTree(
            treeKey: String,
            includeDisabled: Boolean,
        ) = emptyList<OrgUnitView>()
    }

    /** 角色成员 fake（keeper = alice/dave） */
    class FakePersonProfile : PersonProfileApi {
        override fun byUsername(username: String) = null

        override fun batchProfile(
            personIds: List<Long>,
            moment: KxInstant?,
        ) = emptyList<PersonProfileView>()

        override fun listByRoleKey(roleKey: String): List<PersonSummaryView> =
            listOf(
                PersonSummaryView(1L, "alice", "甲", PersonStatus.ACTIVE),
                PersonSummaryView(3L, "dave", "丁", PersonStatus.ACTIVE),
            )

        override fun batchByUsername(usernames: Collection<String>): List<PersonSummaryView> =
            usernames.map { PersonSummaryView(0L, it, "名-$it", PersonStatus.ACTIVE) }
    }

    @Autowired
    private lateinit var dataSource: DataSource

    @Autowired
    private lateinit var transactions: MessageTransactions

    @Autowired
    private lateinit var ruleService: RuleService

    @Autowired
    private lateinit var templateService: TemplateService

    @Autowired
    private lateinit var ruleRepository: MsgRuleRepository

    @Autowired
    private lateinit var matcher: OutboxMatcher

    @Autowired
    private lateinit var publisher: OutboxPublisherImpl

    @Autowired
    private lateinit var ruleMatcher: RuleMatcher

    @Autowired
    private lateinit var activeRuleCache: ActiveRuleCache

    @Autowired
    private lateinit var channelDirectory: ChannelDirectory

    @Autowired
    private lateinit var meterRegistry: MeterRegistry

    @Autowired
    private lateinit var outboxEventRepository: OutboxEventRepository

    @BeforeEach
    fun resetCaches() {
        // 上下文级缓存（活跃规则/渠道目录）跨用例失效——raw SQL 注入与用例序解耦
        activeRuleCache.evict()
        channelDirectory.evict()
    }

    // ------------------------------------------------------------------ ⑥ 对账 + ⑦ 种子幂等

    @Test
    fun `⑦ 种子 17+17+渠道全量落库且重跑幂等`() {
        val counts = assetCounts()
        assertEquals(SEED_RULE_COUNT to SEED_TEMPLATE_COUNT, counts.first, "17 规则 + 17 模板")
        assertEquals(1, counts.second, "in-site 渠道单行（C-36 默认模板接线）")

        // ⑦ 种子幂等：V22 真身重跑（CREATE IF NOT EXISTS + ON CONFLICT DO NOTHING）零副作用
        SchemaBoot(dataSource).applyAll()
        assertEquals(assetCounts(), counts, "重跑零重复")
    }

    @Test
    fun `⑥ 注册表 ↔ 种子规则对账断言（11-10 清偿——种子事件锚全量登记于 MessageEvents）`() {
        // 断言面按种子键前缀收窄（用例自建规则 it-* 隔离——用例间无顺序依赖）
        val seedRows =
            transactions
                .readOnly { ruleRepository.listAll() }
                .filter { it.ruleKey.startsWith("default-") || it.ruleKey.startsWith("demo-") }
        assertEquals(SEED_RULE_COUNT, seedRows.size)
        val unregistered = seedRows.filter { it.eventType !in MessageEvents.ALL }.map { "${it.ruleKey}:${it.eventType}" }
        assertTrue(unregistered.isEmpty(), "种子规则事件锚必须全量登记于注册表（原仓 11-10 缺口绿地清偿）：$unregistered")
        // 11-10 缺口专项：dispatch.completed / dispatch.cc 起步即在注册表且同源引用防漂移
        assertTrue(MessageEvents.DISPATCH_COMPLETED in MessageEvents.ALL)
        assertTrue(MessageEvents.DISPATCH_CC in MessageEvents.ALL)
        // 种子覆盖面抽样：SLA 族 / 转派 / 抄送 / 单据生命周期事件锚均在库
        val seededEvents = seedRows.map { it.eventType }.toSet()
        listOf(
            MessageEvents.WO_DEADLINE_URGE,
            MessageEvents.WO_OVERDUE,
            MessageEvents.DISPATCH_REASSIGNED,
            MessageEvents.DISPATCH_CC,
            MessageEvents.DOCUMENT_CREATED,
            MessageEvents.DOCUMENT_CONCLUDED,
        ).forEach { assertTrue(it in seededEvents, "种子覆盖面缺事件锚：$it") }
    }

    @Test
    fun `种子 MERGE 风暴抑制族——催办超时族六条缺省 MERGE 300（6-11 用户裁定）`() {
        // 断言面按种子键前缀收窄（it-* 自建规则不混入——用例间无顺序依赖）
        val seedRows =
            transactions
                .readOnly { ruleRepository.listAll() }
                .filter { it.ruleKey.startsWith("default-") || it.ruleKey.startsWith("demo-") }
        val mergeKeys = seedRows.filter { it.sendMode == SendMode.MERGE }.map { it.ruleKey }.toSet()
        assertEquals(
            MERGE_WINDOW_SEED_KEYS.split(',').toSet(),
            mergeKeys,
            "催办/超时族六条缺省 MERGE",
        )
        assertTrue(seedRows.filter { it.sendMode == SendMode.MERGE }.all { it.mergeWindowSec == 300 }, "合并窗口 = 5min")
        assertTrue(seedRows.all { it.status == RuleStatus.ENABLED && it.lockedTemplateVersion == 1 }, "种子 = 已发布启用态休眠")
    }

    // ------------------------------------------------------------------ ① 匹配矩阵 + ④ 发布锁

    @Test
    fun `① 匹配矩阵——事件类型过滤与 scope formKey 轴`() {
        // 事件锚用合成值（it.event.*）——与 17 条种子规则（真实事件锚）隔离，断言面零串扰
        templateService.create("it-tpl-matrix", "in-site", "矩阵 {{businessKey}}", "正文 {{businessKey}}")
        templateService.publish("it-tpl-matrix")
        createAndEnable("it-matrix-scoped", "作用域规则", "it.event.matrix", "form-a", "it-tpl-matrix")
        createAndEnable("it-matrix-all", "全域规则", "it.event.matrix", null, "it-tpl-matrix")

        // 命中面：scoped（formKey 相等）+ all（NULL=全部）双双产出
        val hit = routeOf("it.event.matrix", "form-a", "alice")
        assertEquals(2, hit.messages.size, "scoped + all 双规则命中")
        assertTrue(hit.notes.containsAll(listOf("it-matrix-scoped:1", "it-matrix-all:1")))

        // scope 轴失配：仅 all 命中
        val miss = routeOf("it.event.matrix", "form-b", "alice")
        assertEquals(listOf("it-matrix-all:1"), miss.notes)

        // 事件类型过滤：无规则命中 → 决策段零产出（壳层补 NO_RULE）
        val unmatched = routeOf("it.event.none", null, "alice")
        assertTrue(unmatched.messages.isEmpty() && unmatched.notes.isEmpty())
    }

    @Test
    fun `④ 发布锁——锁定最高已发布版 锁定版缺位回退渠道默认模板`() {
        templateService.create("it-tpl-lock", "in-site", "v1 {{businessKey}}", "正文 v1 {{businessKey}}")
        templateService.publish("it-tpl-lock")
        ruleService.create(
            createCommand("it-lock", "锁版规则", "it.event.lock", templateKey = "it-tpl-lock"),
        )
        ruleService.publish("it-lock")
        ruleService.enable("it-lock")
        // 同键新草稿版本 v2 发布后重发布规则 → 锁定版跟随最高已发布版（F-M10-03）
        templateService.create("it-tpl-lock", "in-site", "v2 {{businessKey}}", "正文 v2 {{businessKey}}")
        templateService.publish("it-tpl-lock")
        val republished = ruleService.publish("it-lock")
        assertEquals(2, republished.lockedTemplateVersion)
        assertEquals(2, republished.version, "发布递增")
        assertEquals(3, ruleService.publish("it-lock").version, "重发布再递增")

        val draft = routeOf("it.event.lock", null, "alice").messages.single()
        assertEquals("it-tpl-lock", draft.templateKey)
        assertEquals(2, draft.templateVersion, "锁定版 = 模板最高已发布版（v2）——与规则发布版本轴正交")
        assertTrue(draft.title.contains("v2"))

        // 锁定版缺位（SQL 漂移注入 locked=99）→ C-36 第二级：渠道默认模板 tpl-fallback 回退
        executeSql("UPDATE kx_msg_rule SET locked_template_version = 99 WHERE rule_key = 'it-lock'")
        activeRuleCache.evict()
        val fallback = routeOf("it.event.lock", null, "alice").messages.single()
        assertEquals("tpl-fallback", fallback.templateKey)
        assertEquals(1, fallback.templateVersion)
    }

    // ------------------------------------------------------------------ ② fail-closed + ③ 接收人

    @Test
    fun `② fail-closed——条件脚本异常不匹配 求值命中才参与`() {
        templateService.create("it-tpl-cond", "in-site", "条件 {{businessKey}}", "正文 {{businessKey}}")
        templateService.publish("it-tpl-cond")
        createAndEnable(
            "it-cond-throw",
            "异常条件",
            "it.event.cond",
            null,
            "it-tpl-cond",
            conditionScript = "function evaluate(ctx){ throw new Error('boom') }",
        )
        createAndEnable(
            "it-cond-ok",
            "命中条件",
            "it.event.cond",
            null,
            "it-tpl-cond",
            conditionScript = "function evaluate(ctx){ return ctx.severity === 'P1' }",
        )

        // 异常规则 fail-closed 跳过；命中规则按 ctx 判别
        val p1 = routeOf("it.event.cond", null, "alice", buildJsonObject { put("severity", JsonPrimitive("P1")) })
        assertEquals(listOf("it-cond-ok:1"), p1.notes, "异常规则 fail-closed 不匹配 + 命中规则产出")
        val p2 = routeOf("it.event.cond", null, "alice", buildJsonObject { put("severity", JsonPrimitive("P2")) })
        assertTrue(p2.messages.isEmpty() && p2.notes.isEmpty(), "ctx 判别不匹配 → 双规则均静默")
    }

    @Test
    fun `③ 接收人——DISPATCH_RESULT 三序 ORG_ROLE 交集 EXPRESSION 命中 EMPTY_RECIPIENTS 标记`() {
        templateService.create("it-tpl-rcpt", "in-site", "抄送 {{businessKey}}", "正文 {{businessKey}}")
        templateService.publish("it-tpl-rcpt")

        // DISPATCH_RESULT ①序 + CSV 空白剪枝 + 姓名快照批反查
        createAndEnable(
            "it-rcpt-dispatch",
            "分派结果",
            "it.event.rcpt.dispatch",
            null,
            "it-tpl-rcpt",
            recipient = RecipientRuleDef.DispatchResult("handler"),
        )
        val dispatch =
            routeOf(
                "it.event.rcpt.dispatch",
                null,
                null,
                buildJsonObject { put("dispatch.handler", JsonPrimitive(" alice , , bob ,")) },
            )
        assertEquals(listOf("it-rcpt-dispatch:2"), dispatch.notes, "CSV 展开 + 空白剪枝")
        assertEquals(setOf("alice", "bob"), dispatch.messages.map { it.recipientId }.toSet())
        assertEquals(
            setOf("名-alice", "名-bob"),
            dispatch.messages.map { it.recipientName.orEmpty() }.toSet(),
            "姓名快照批反查落草稿",
        )

        // ORG_ROLE 交集（org-a 子树成员 ∩ keeper 角色 = alice/dave）
        createAndEnable(
            "it-rcpt-org",
            "组织角色",
            "it.event.rcpt.org",
            null,
            "it-tpl-rcpt",
            recipient = RecipientRuleDef.OrgRole("org-a", "keeper"),
        )
        val org = routeOf("it.event.rcpt.org", null, null)
        assertEquals(setOf("alice", "dave"), org.messages.map { it.recipientId }.toSet())

        // EXPRESSION 返回 CSV 归一（ctx.targets 扁平键）
        createAndEnable(
            "it-rcpt-expr",
            "表达式圈人",
            "it.event.rcpt.expr",
            null,
            "it-tpl-rcpt",
            recipient = RecipientRuleDef.Expression("function evaluate(ctx){ return ctx.targets }"),
        )
        val expr =
            routeOf(
                "it.event.rcpt.expr",
                null,
                null,
                buildJsonObject { put("targets", JsonPrimitive("carol,dave")) },
            )
        assertEquals(setOf("carol", "dave"), expr.messages.map { it.recipientId }.toSet())

        // INITIATOR 全缺 → EMPTY_RECIPIENTS 落 match_result（端到端壳层口径）
        createAndEnable("it-rcpt-empty", "空收件", "it.event.rcpt.empty", null, "it-tpl-rcpt")
        activeRuleCache.evict()
        val eventId = "e2-empty-rcpt"
        transaction {
            publisher.publish(
                KEvent(
                    eventId = eventId,
                    eventType = "it.event.rcpt.empty",
                    occurredAt = KxInstant.fromEpochMilliseconds(System.currentTimeMillis()),
                    scope = KEventScope(businessKey = "BK-EMPTY"),
                ),
            )
        }
        assertEquals(1, matcher.matchDueBatch())
        val row = eventRow(eventId) ?: fail("事件行缺失")
        assertEquals(EventMatchStatus.MATCHED.wire, row.status)
        assertEquals("it-rcpt-empty:EMPTY_RECIPIENTS", row.matchResult, "TO 与 CC 皆空 → note 跳过不落行")
    }

    // ------------------------------------------------------------------ ⑤ 渲染三级兜底 + MERGE 标记

    @Test
    fun `⑤ 渲染三级兜底——严格失败→渠道默认严格→原文宽松（消息不丢）`() {
        templateService.create("it-tpl-rigid", "channel-2", "刚性 {{missingKey}}", "正文 {{missingKey}}")
        templateService.publish("it-tpl-rigid")
        templateService.create("it-tpl-broken", "channel-2", "破 {{alsoMissing}}", "破正文 {{alsoMissing}}")
        templateService.publish("it-tpl-broken")
        executeSql(
            """
            INSERT INTO kx_msg_channel (tenant_id, channel_key, source, name, default_template_key, status, version_no, create_by, create_time, update_by, update_time)
            VALUES ('DEFAULT', 'channel-2', 'CORE', '二级渠道', 'it-tpl-broken', 'ENABLED', 1, 'it', now(), 'it', now())
            ON CONFLICT (channel_key) DO NOTHING
            """.trimIndent(),
        )
        createAndEnable("it-render-fallback", "渲染兜底", "it.event.render", null, "it-tpl-rigid", channelKey = "channel-2")
        channelDirectory.evict()

        // 计数改差值口径：原 `count() >= 1.0` 是 MeterRegistry 类级绝对值（同 JVM 内他用例
        // 任何一次渲染失败都能撑起），本用例自身的渲染失败臂是否计数不可见。
        // before 紧贴驱动调用取值，期望 = 本级刚性模板缺键必走严格失败（RuleMatcher 一级回退计数）。
        val counterBefore = meterRegistry.counter(RuleMatcher.RENDER_FAILURE_METRIC).count()
        val draft = routeOf("it.event.render", null, "alice").messages.single()
        // 第三级：原文宽松兜底（残留占位可排查）——模板键/版 = 原模板而非回退目标
        assertEquals("it-tpl-rigid", draft.templateKey)
        assertEquals(1, draft.templateVersion)
        assertEquals("刚性 {{missingKey}}", draft.title, "原文兜底保留占位可排查")
        assertTrue(
            meterRegistry.counter(RuleMatcher.RENDER_FAILURE_METRIC).count() - counterBefore >= 1.0,
            "渲染失败计数增量（render.failure 观测面）",
        )
    }

    @Test
    fun `⑤ MERGE 风暴抑制——种子规则命中落 note（超期事件端到端）`() {
        val eventId = "e2-merge-mark"
        transaction {
            publisher.publish(
                KEvent(
                    eventId = eventId,
                    eventType = MessageEvents.WO_OVERDUE,
                    occurredAt = KxInstant.fromEpochMilliseconds(System.currentTimeMillis()),
                    scope = KEventScope(businessKey = "BK-MERGE"),
                    payload =
                        buildJsonObject {
                            put("title", JsonPrimitive("超期单"))
                            put("initiator", JsonPrimitive("alice"))
                        },
                ),
            )
        }
        assertEquals(1, matcher.matchDueBatch())
        val row = eventRow(eventId) ?: fail("事件行缺失")
        assertEquals(EventMatchStatus.MATCHED.wire, row.status)
        assertTrue(row.matchResult.orEmpty().contains("default-wo-overdue:"), "种子超期规则命中落 note：${row.matchResult}")
    }

    // ------------------------------------------------------------------ ④ 管理面状态机 + CAS + 分页

    @Test
    fun `④ 状态机——create DISABLED 编辑置回待发布 enable 未发布 40972 CAS 40902 键冲突 40970`() {
        templateService.create("it-tpl-sm", "in-site", "状态机 {{businessKey}}", "正文 {{businessKey}}")
        ruleService.create(
            createCommand(
                "it-sm",
                "状态机规则",
                "it.event.sm",
                templateKey = "it-tpl-sm",
                recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
            ),
        )
        val created = ruleService.get("it-sm")
        assertEquals(RuleStatus.DISABLED, created.status, "新建初始 DISABLED")
        assertEquals(null, created.lockedTemplateVersion)
        assertEquals(0, created.version)

        // enable 未发布 → 40972
        assertErrorCode(40972) { ruleService.enable("it-sm") }

        // 键冲突预查 → 40970
        assertErrorCode(40970) {
            ruleService.create(createCommand("it-sm", "重复", "it.event.sm", templateKey = "it-tpl-sm"))
        }

        templateService.publish("it-tpl-sm")
        // 发布 → enable → ENABLED；重编辑置回 DISABLED 且 locked 不清空
        ruleService.publish("it-sm")
        val published = ruleService.enable("it-sm")
        assertEquals(RuleStatus.ENABLED, published.status)
        assertEquals(1, published.lockedTemplateVersion)
        val edited =
            ruleService.update(
                "it-sm",
                "状态机规则 v3",
                "it.event.sm",
                null,
                null,
                "in-site",
                "it-tpl-sm",
                listOf(RecipientRuleDef.FixedUsers(listOf("carol"))),
                null,
                SendMode.IMMEDIATE,
                null,
                published.versionNo,
            )
        assertEquals(RuleStatus.DISABLED, edited.status, "编辑置回 DISABLED 待发布")
        assertEquals(1, edited.lockedTemplateVersion, "locked 不清空（K2 实态口径）")

        // CAS：陈旧 versionNo → 40902
        assertErrorCode(40902) {
            ruleService.update(
                "it-sm",
                "状态机规则 v4",
                "it.event.sm",
                null,
                null,
                "in-site",
                "it-tpl-sm",
                listOf(RecipientRuleDef.Initiator),
                null,
                SendMode.IMMEDIATE,
                null,
                published.versionNo,
            )
        }

        // 停用幂等 + 分页筛选 + eventType 不可改 422
        assertEquals(RuleStatus.DISABLED, ruleService.disable("it-sm").status)
        val (enabledRows, _) = ruleService.page("it.event.sm", RuleStatus.ENABLED, 1, 50)
        assertTrue(enabledRows.none { it.ruleKey == "it-sm" }, "status 筛选不混入停用行")
        assertErrorCode(42201) {
            ruleService.update(
                "it-sm",
                "换事件",
                "task.created",
                null,
                null,
                "in-site",
                "it-tpl-sm",
                listOf(RecipientRuleDef.Initiator),
                null,
                SendMode.IMMEDIATE,
                null,
                edited.versionNo,
            )
        }
    }

    @Test
    fun `④ 模板状态机——DRAFT 发布冻结 重发布走同键新版本 调整已发布 40971`() {
        val v1 = templateService.create("it-tpl-lc", "in-site", "生命周期 v1 {{businessKey}}", "正文 {{businessKey}}")
        assertEquals(1, v1.version)
        templateService.publish("it-tpl-lc")
        assertErrorCode(40971) { templateService.update("it-tpl-lc", "in-site", "改", "改") }
        assertErrorCode(40971) { templateService.publish("it-tpl-lc") }
        val v2 = templateService.create("it-tpl-lc", "in-site", "生命周期 v2 {{businessKey}}", "正文 {{businessKey}}")
        assertEquals(2, v2.version, "同键新草稿版本自动递增")
        templateService.update("it-tpl-lc", "in-site", "生命周期 v2 改 {{businessKey}}", "正文 {{businessKey}}")
        templateService.publish("it-tpl-lc")
        val latest = templateService.get("it-tpl-lc")
        assertEquals(2, latest.version)
        assertEquals(TemplateStatus.PUBLISHED, latest.status)
        // 列表每键最新版投影
        assertEquals(listOf(2), templateService.listLatest().filter { it.templateKey == "it-tpl-lc" }.map { it.version })
    }

    // ------------------------------------------------------------------ 回退链细臂 + 抄送 + ctx 键

    @Test
    fun `⑤ 回退链细臂——渠道默认同键跳过 渠道默认破模板原文兜底 键版双缺 TEMPLATE_MISSING`() {
        // 臂 A：渠道默认模板 = 规则模板同键 → 第二级跳过（takeIf 同键去重）→ 第三级原文宽松（主模板）
        templateService.create("it-tpl-same", "same-channel", "同键 {{nope}}", "同键正文 {{nope}}")
        templateService.publish("it-tpl-same")
        executeSql(
            """
            INSERT INTO kx_msg_channel (tenant_id, channel_key, source, name, default_template_key, status, version_no, create_by, create_time, update_by, update_time)
            VALUES ('DEFAULT', 'same-channel', 'CORE', '同键渠道', 'it-tpl-same', 'ENABLED', 1, 'it', now(), 'it', now())
            ON CONFLICT (channel_key) DO NOTHING
            """.trimIndent(),
        )
        createAndEnable("it-same-skip", "同键回退", "it.event.same", null, "it-tpl-same", channelKey = "same-channel")
        channelDirectory.evict()
        val same = routeOf("it.event.same", null, "alice").messages.single()
        assertEquals("it-tpl-same", same.templateKey, "同键第二级跳过——回退目标键 = 主模板")
        assertEquals("同键 {{nope}}", same.title, "第三级原文宽松兜底")

        // 臂 B：锁定版缺位 + 渠道默认模板也缺键 → 严格双败 → 原文兜底落回退模板键（fallback-loose）
        templateService.create("it-tpl-drift", "in-site", "漂 {{missingKey}}", "漂正文 {{missingKey}}")
        templateService.publish("it-tpl-drift")
        templateService.create("it-tpl-broken2", "channel-2", "破二 {{alsoMissing}}", "破二正文 {{alsoMissing}}")
        templateService.publish("it-tpl-broken2")
        executeSql("UPDATE kx_msg_channel SET default_template_key = 'it-tpl-broken2' WHERE channel_key = 'channel-2'")
        executeSql("UPDATE kx_msg_channel SET default_template_key = NULL WHERE channel_key = 'same-channel'")
        channelDirectory.evict()
        createAndEnable("it-fallback-loose", "回退模板兜底", "it.event.loose", null, "it-tpl-drift", channelKey = "channel-2")
        executeSql("UPDATE kx_msg_rule SET locked_template_version = 99 WHERE rule_key = 'it-fallback-loose'")
        activeRuleCache.evict()
        val loose = routeOf("it.event.loose", null, "alice").messages.single()
        assertEquals("it-tpl-broken2", loose.templateKey, "主模板缺位 → 原文兜底落渠道默认模板键")
        assertEquals("破二 {{alsoMissing}}", loose.title, "宽松渲染残留占位可排查")

        // 臂 C：渠道缺位（无默认模板）+ 锁定版漂移缺位 → 键版双缺 → TEMPLATE_MISSING note 放弃
        createAndEnable("it-none-tpl", "双缺", "it.event.none-tpl", null, "it-tpl-drift", channelKey = "channel-ghost")
        executeSql("UPDATE kx_msg_rule SET locked_template_version = 99 WHERE rule_key = 'it-none-tpl'")
        activeRuleCache.evict()
        val missing = routeOf("it.event.none-tpl", null, "alice")
        assertTrue(missing.messages.isEmpty())
        assertEquals(listOf("it-none-tpl:TEMPLATE_MISSING"), missing.notes, "模板装载全链缺位 → TEMPLATE_MISSING")
    }

    @Test
    fun `③ 抄送 CC——独立配置块独立消息行 recipientType=CC MERGE 窗口随 sendMode 固化`() {
        templateService.create("it-tpl-cc", "in-site", "抄送 {{businessKey}}", "正文 {{businessKey}}")
        templateService.publish("it-tpl-cc")
        createAndEnable(
            "it-cc",
            "抄送规则",
            "it.event.cc",
            null,
            "it-tpl-cc",
            ccRules = listOf(RecipientRuleDef.FixedUsers(listOf("carol"))),
            sendMode = SendMode.MERGE,
            mergeWindowSec = 120,
        )
        // IMMEDIATE 规则携窗口值被忽略（mergeWindowSec takeIf sendMode==MERGE 收口）
        createAndEnable(
            "it-cc-imm",
            "立即规则携窗口",
            "it.event.cc",
            null,
            "it-tpl-cc",
            sendMode = SendMode.IMMEDIATE,
            mergeWindowSec = 300,
        )
        activeRuleCache.evict()
        val outcome = routeOf("it.event.cc", null, "alice")
        assertEquals(3, outcome.messages.size, "TO alice ×2 规则 + CC carol")
        val cc = outcome.messages.single { it.recipientType == "CC" }
        assertEquals("carol", cc.recipientId, "CC 独立收件行")
        assertEquals("it-cc", cc.ruleKey)
        assertEquals(120, cc.mergeWindowSec, "MERGE 窗口随草稿固化")
        assertEquals("MERGE", cc.sendMode)
        val immediate = outcome.messages.single { it.ruleKey == "it-cc-imm" }
        assertEquals(null, immediate.mergeWindowSec, "IMMEDIATE 规则窗口值忽略置空")
        assertEquals("IMMEDIATE", immediate.sendMode)
    }

    @Test
    fun `① 条件 ctx——taskId 键并入判别 payload initiatorName 覆盖快照兜底`() {
        templateService.create("it-tpl-task", "in-site", "任务 {{businessKey}}", "处理人 {{initiatorName}}")
        templateService.publish("it-tpl-task")
        createAndEnable(
            "it-task-id",
            "任务锚条件",
            "it.event.task",
            null,
            "it-tpl-task",
            conditionScript = "function evaluate(ctx){ return ctx.taskId === 't-9' }",
        )
        // taskId 键并入 ctx：命中 / 失配双臂
        assertEquals(listOf("it-task-id:1"), routeOf("it.event.task", null, "alice", taskId = "t-9").notes)
        assertTrue(routeOf("it.event.task", null, "alice", taskId = "t-0").messages.isEmpty(), "taskId 失配 fail-closed 静默")
        assertTrue(routeOf("it.event.task", null, "alice").messages.isEmpty(), "taskId 缺键 = null ≠ 't-9' 静默")

        // 模板渲染上下文：payload initiatorName 优先于 actor 快照兜底（无条件规则承载——条件规则被 taskId 失配静默）
        createAndEnable("it-task-name", "无条件规则", "it.event.task", null, "it-tpl-task")
        activeRuleCache.evict()
        val named =
            routeOf(
                "it.event.task",
                null,
                "actor-root",
                buildJsonObject { put("initiatorName", JsonPrimitive("乙")) },
            )
        assertEquals(listOf("it-task-name:1"), named.notes, "条件规则 taskId 失配静默——无条件规则产出")
        assertTrue(
            named.messages
                .single()
                .body
                .contains("乙"),
            "载荷 initiatorName 覆盖 actor 快照",
        )
    }

    @Test
    fun `缓存坏行容错——载体解码失败单行跳过余行照常装载（原仓 411 全 FAILED 加固回归）`() {
        templateService.create("it-tpl-good", "in-site", "好 {{businessKey}}", "好正文 {{businessKey}}")
        templateService.publish("it-tpl-good")
        createAndEnable("it-cache-good", "好规则", "it.event.cache", null, "it-tpl-good")
        // SQL 漂移注入坏行：recipient_rules 非数组形态 → 载体解码失败
        executeSql(
            """
            INSERT INTO kx_msg_rule (tenant_id, rule_key, name, status, event_type, channel_key, template_key,
                recipient_rules, send_mode, version, version_no, create_by, create_time, update_by, update_time)
            VALUES ('DEFAULT', 'it-cache-bad', '坏规则', 'ENABLED', 'it.event.cache', 'in-site', 'it-tpl-good',
                '{"bad":true}'::jsonb, 'IMMEDIATE', 1, 1, 'it', now(), 'it', now())
            """.trimIndent(),
        )
        activeRuleCache.evict()
        val outcome = routeOf("it.event.cache", null, "alice")
        assertEquals(listOf("it-cache-good:1"), outcome.notes, "坏行单行跳过——余行照常参与匹配")
        // 清理坏行——listAll 对账面（⑥/种子断言）无坏行容错，用例间零残留
        executeSql("DELETE FROM kx_msg_rule WHERE rule_key = 'it-cache-bad'")
        activeRuleCache.evict()
    }

    @Test
    fun `渠道目录臂——停用渠道不参与回退 键缺位 null 无默认模板 null`() {
        executeSql(
            """
            INSERT INTO kx_msg_channel (tenant_id, channel_key, source, name, default_template_key, status, version_no, create_by, create_time, update_by, update_time)
            VALUES ('DEFAULT', 'channel-off', 'CORE', '停用渠道', 'tpl-fallback', 'DISABLED', 1, 'it', now(), 'it', now()),
                   ('DEFAULT', 'channel-bare', 'CORE', '裸渠道', NULL, 'ENABLED', 1, 'it', now(), 'it', now())
            ON CONFLICT (channel_key) DO NOTHING
            """.trimIndent(),
        )
        channelDirectory.evict()
        transaction {
            assertEquals(null, channelDirectory.defaultTemplateKey("channel-off"), "停用渠道不参与回退")
            assertEquals(null, channelDirectory.defaultTemplateKey("channel-ghost"), "键缺位 = null")
            assertEquals(null, channelDirectory.defaultTemplateKey("channel-bare"), "启用渠道无默认模板 = null")
            assertEquals("tpl-fallback", channelDirectory.defaultTemplateKey("in-site"), "种子接线回退模板")
        }
    }

    // ------------------------------------------------------------------ fixtures

    private fun createAndEnable(
        ruleKey: String,
        name: String,
        eventType: String,
        scopeFormKey: String?,
        templateKey: String,
        channelKey: String = "in-site",
        conditionScript: String? = null,
        recipient: RecipientRuleDef = RecipientRuleDef.Initiator,
        ccRules: List<RecipientRuleDef>? = null,
        sendMode: SendMode = SendMode.IMMEDIATE,
        mergeWindowSec: Int? = null,
    ) {
        ruleService.create(
            RuleCreateCommand(
                ruleKey = ruleKey,
                name = name,
                eventType = eventType,
                scopeFormKey = scopeFormKey,
                conditionScript = conditionScript,
                channelKey = channelKey,
                templateKey = templateKey,
                recipientRules = listOf(recipient),
                ccRules = ccRules,
                sendMode = sendMode,
                mergeWindowSec = mergeWindowSec,
            ),
        )
        ruleService.publish(ruleKey)
        ruleService.enable(ruleKey)
    }

    private fun createCommand(
        ruleKey: String,
        name: String,
        eventType: String,
        templateKey: String,
        recipient: RecipientRuleDef = RecipientRuleDef.Initiator,
        channelKey: String = "in-site",
    ) = RuleCreateCommand(
        ruleKey = ruleKey,
        name = name,
        eventType = eventType,
        scopeFormKey = null,
        conditionScript = null,
        channelKey = channelKey,
        templateKey = templateKey,
        recipientRules = listOf(recipient),
        ccRules = null,
        sendMode = SendMode.IMMEDIATE,
        mergeWindowSec = null,
    )

    private fun routeOf(
        eventType: String,
        formKey: String?,
        initiator: String?,
        payload: JsonObject = buildJsonObject { initiator?.let { put("initiator", JsonPrimitive(it)) } },
        taskId: String? = null,
    ): MessageRoutingOutcome =
        transaction {
            ruleMatcher.route(
                MessageRoutingEvent(
                    eventId = "route-" + System.nanoTime(),
                    eventType = eventType,
                    occurredAt = OffsetDateTime.now(),
                    actorUsername = initiator,
                    traceId = null,
                    businessKey = "BK-ROUTE",
                    formKey = formKey,
                    taskId = taskId,
                    payload = payload,
                ),
            )
        }

    /**
     * 种子资产计数（断言面按种子键前缀收窄——规则 default 与 demo 前缀、模板 tpl 前缀、渠道 in-site；
     * it 前缀自建资产不混入，⑦ 幂等重放断言与用例执行序解耦）。
     */
    private fun assetCounts(): Pair<Pair<Int, Int>, Int> =
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                val rules =
                    countWhere(
                        st,
                        "kx_msg_rule",
                        "rule_key LIKE 'default-%' OR rule_key LIKE 'demo-%'",
                    )
                val templates = countWhere(st, "kx_msg_template", "template_key LIKE 'tpl-%'")
                val channels = countWhere(st, "kx_msg_channel", "channel_key = 'in-site'")
                (rules to templates) to channels
            }
        }

    private fun countWhere(
        st: Statement,
        table: String,
        where: String,
    ): Int =
        st.executeQuery("SELECT count(*) FROM $table WHERE $where").use { rs ->
            rs.next()
            rs.getInt(1)
        }

    private fun executeSql(sql: String) {
        dataSource.connection.use { conn -> conn.createStatement().use { st -> st.execute(sql) } }
    }

    private fun eventRow(eventId: String) = transactions.readOnly { outboxEventRepository.findByEventId(eventId) }

    private fun assertErrorCode(
        code: Int,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (ex: KortexException) {
            assertEquals(code, ex.errorCode.code, "错误码不符：${ex.message}")
            return
        }
        fail("未抛出 KortexException（期望 $code）")
    }
}
