package dev.yidafu.kortex.message.delivery

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.message.api.ChannelHealth
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.MessageChannelAdapter
import dev.yidafu.kortex.message.api.OutboundMessage
import dev.yidafu.kortex.message.api.Recipient
import dev.yidafu.kortex.message.api.RecipientRuleDef
import dev.yidafu.kortex.message.api.SendResult
import dev.yidafu.kortex.message.api.model.BatchReadRequest
import dev.yidafu.kortex.message.api.model.JumpTarget
import dev.yidafu.kortex.message.api.model.Notification
import dev.yidafu.kortex.message.channel.core.ChannelDirectory
import dev.yidafu.kortex.message.channel.domain.repository.MsgChannelRepository
import dev.yidafu.kortex.message.core.InSiteChannelAdapter
import dev.yidafu.kortex.message.delivery.core.ChannelSendConfig
import dev.yidafu.kortex.message.delivery.core.DeadLetterService
import dev.yidafu.kortex.message.delivery.core.DeliveryPipelineService
import dev.yidafu.kortex.message.delivery.core.MergeWindowService
import dev.yidafu.kortex.message.delivery.core.SendLease
import dev.yidafu.kortex.message.delivery.domain.repository.DeadLetterRepository
import dev.yidafu.kortex.message.delivery.domain.repository.OutboxMessageRepository
import dev.yidafu.kortex.message.delivery.domain.repository.SendLogRepository
import dev.yidafu.kortex.message.delivery.domain.table.MessageStatus
import dev.yidafu.kortex.message.delivery.domain.table.OutboxMessageRow
import dev.yidafu.kortex.message.infra.MessageProperties
import dev.yidafu.kortex.message.infra.MessageRegistrar
import dev.yidafu.kortex.message.infra.MessageTransactions
import dev.yidafu.kortex.message.infra.ScriptExpressionEvaluator
import dev.yidafu.kortex.message.notification.core.NotificationService
import dev.yidafu.kortex.message.notification.domain.repository.NotificationRepository
import dev.yidafu.kortex.message.notification.web.NotificationController
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.outbox.core.OutboxMatcher
import dev.yidafu.kortex.message.outbox.core.OutboxPublisherImpl
import dev.yidafu.kortex.message.outbox.domain.repository.OutboxEventRepository
import dev.yidafu.kortex.message.outbox.domain.table.EventMatchStatus
import dev.yidafu.kortex.message.rule.core.ActiveRuleCache
import dev.yidafu.kortex.message.rule.core.RecipientResolver
import dev.yidafu.kortex.message.rule.core.RuleMatcher
import dev.yidafu.kortex.message.rule.core.RuleService
import dev.yidafu.kortex.message.rule.domain.repository.MsgRuleRepository
import dev.yidafu.kortex.message.rule.domain.repository.RuleCreateCommand
import dev.yidafu.kortex.message.rule.domain.table.SendMode
import dev.yidafu.kortex.message.template.core.TemplateService
import dev.yidafu.kortex.message.template.domain.repository.MsgTemplateRepository
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import dev.yidafu.kortex.workforce.api.OrgQueryApi
import dev.yidafu.kortex.workforce.api.OrgUnitView
import dev.yidafu.kortex.workforce.api.PersonProfileApi
import dev.yidafu.kortex.workforce.api.PersonProfileView
import dev.yidafu.kortex.workforce.api.PersonStatus
import dev.yidafu.kortex.workforce.api.PersonSummaryView
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.sql.Connection
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlinx.datetime.Instant as KxInstant
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.assertThrows
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/*
 * N3 投递管道 + 站内信 IT（N3 十条逐项断言；行为基线 = M10 验收
 * 2/4/5/6 + 通知中心 + 并发竞态）：
 * ① SKIP LOCKED 双投递器并发拾取不重复投递；② 认领租约心跳（发送存活期回收不触发 / 续期失败
 * 尝试作废不回写不落日志，U6 #8）；③ 结果回写前置（悬挂回收后旧结果 0 行拒绝，M3③）+ 悬挂回收；
 * ④ 限速让路（不烧预算零日志，U6 #7）；⑤ 退避与死信（退避序列 / DEAD + 死信行 / 人工重发
 * retry_count 清零 manual_resent / 再死亡 UPSERT 更新既有行不撞唯一键 U6 #1 / attempt_no 单调）；
 * ⑥ MERGE 合并窗口（3 事件 1 行 / 窗口结束前不投递 / 正文清单拼接 / 窗口关闭降级独立行，验收 6）；
 * ⑧ 幂等（同 unique_id 重投 → 站内信 UQ 幂等成功，验收 2）；⑨ 越权 40406 同码 / 已读回执幂等 /
 * batch-read / read-all / jump-target（通知中心验收）；⑩ 不阻塞流程（发布侧零渠道 IO，验收 5）；
 * 附：事件行缺位站内信降级 unknown 不阻断。
 *
 * 建表 + 种子 = 迁移真身（V3 + V11 + V22 + V23）；决策段经 RouteKernel 真链（N2 同款），
 * 投递段经 DeliveryPipelineService 真链（认领 SKIP LOCKED → 渠道扇出 VT → 回写 CAS → 死信）。
 * 心跳切片钉 1s（MessageProperties.heartbeatSliceSeconds——测试注入缝，生产恒缺省 10）。
 * 夹具时刻纪律：凡与 JVM 判定谓词（认领到期 / 悬挂回收截止）交互的 raw SQL 推进时刻一律
 * jvmTimestamp() JVM 时钟锚定——PG now() 与 JVM clock 存在 VM↔主机相位差（实测可秒级领先），
 * 秒级回拨在相位翻转时静默变「未到期」（N3 ⑤⑥⑦ 墙钟相位 flake 根因，2026-11-21 修复）。
 */
@SpringBootTest(classes = [N3DeliveryPipelineIT.Cfg::class])
class N3DeliveryPipelineIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        init {
            pg.start()
        }
    }

    /** 慢渠道（send 3s——租约心跳切片轮询/超时取消/不阻塞流程三臂的驱动面；无通知副作用） */
    class SlowChannel : MessageChannelAdapter {
        override val channelKey: String = "slow-ch"
        override val configSchema = null

        override fun send(
            message: OutboundMessage,
            recipient: Recipient,
        ): SendResult {
            Thread.sleep(3_000)
            return SendResult.success()
        }

        override fun healthCheck(): ChannelHealth = ChannelHealth(healthy = true, detail = "slow")
    }

    /** 无码失败渠道（error ?: "DEAD" 兜底臂——SPI 允许 failure 无 errorCode） */
    class NullErrChannel : MessageChannelAdapter {
        override val channelKey: String = "nullerr-ch"
        override val configSchema = null

        override fun send(
            message: OutboundMessage,
            recipient: Recipient,
        ): SendResult = SendResult(success = false, errorCode = null, detail = "无码失败注入")

        override fun healthCheck(): ChannelHealth = ChannelHealth(healthy = false, detail = "nullerr")
    }

    /** 恒抛渠道（适配器异常隔离臂——ADAPTER_ERROR 兜底面） */
    class ThrowingChannel : MessageChannelAdapter {
        override val channelKey: String = "throw-ch"
        override val configSchema = null

        override fun send(
            message: OutboundMessage,
            recipient: Recipient,
        ): SendResult = error("适配器异常注入")

        override fun healthCheck(): ChannelHealth = ChannelHealth(healthy = false, detail = "throw")
    }

    /** 恒失败渠道（退避/死信链驱动面——errorCode 注入可断言） */
    class FailingChannel : MessageChannelAdapter {
        override val channelKey: String = "fail-ch"
        override val configSchema = null

        override fun send(
            message: OutboundMessage,
            recipient: Recipient,
        ): SendResult = SendResult.failure("FAKE_DOWN", "注入恒失败")

        override fun healthCheck(): ChannelHealth = ChannelHealth(healthy = false, detail = "fail")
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
        // N3 投递 + 站内信 + 消费面
        OutboxMessageRepository::class,
        DeadLetterRepository::class,
        SendLogRepository::class,
        NotificationRepository::class,
        MergeWindowService::class,
        DeliveryPipelineService::class,
        MessageRegistrar::class,
        InSiteChannelAdapter::class,
        NotificationService::class,
        NotificationController::class,
        DeadLetterService::class,
        SlowChannel::class,
        FailingChannel::class,
        ThrowingChannel::class,
        NullErrChannel::class,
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
        fun messageProperties(): MessageProperties = MessageProperties(heartbeatSliceSeconds = 1)

        @Bean
        fun pluginStateSource(): PluginStateSource = PluginStateSource { true }

        @Bean
        fun auditRecorder(): AuditRecorder = NoOpAuditRecorder

        @Bean
        fun meterRegistry(): SimpleMeterRegistry = SimpleMeterRegistry()

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { applyAll() }
    }

    /**
     * 建表 + 种子 = 迁移真身（V3/V11 非幂等每 JVM 一次伴生守卫；V22 全量幂等 + V23 幂等——序即文件序）。
     * N2 边界解除：消息行随 matchOne 落库（V23 五表在链），消费面 NotificationService 真链在测。
     */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun applyAll() {
            listOf(
                "V3__platform_core.sql",
                "V11__message_outbox_match.sql",
                "V22__message_rule_template.sql",
                "V23__message_delivery_notification.sql",
            ).forEach { file ->
                if (file !in appliedOnce) appliedOnce.add(file)
                val sql =
                    SchemaBoot::class.java.classLoader
                        .getResource(file)!!
                        .readText()
                ds.connection.use { conn: Connection -> conn.createStatement().use { stmt -> stmt.execute(sql) } }
            }

            // 渠道配置行：slow-ch（send_timeout_sec=60——心跳臂）/ fail-ch（retry_max=2——死信臂）
            executeSql(
                """
                INSERT INTO kx_msg_channel (tenant_id, channel_key, source, name, rate_limit_per_min, retry_max,
                    send_timeout_sec, status, health_status, version_no, create_by, create_time, update_by, update_time)
                VALUES ('DEFAULT', 'slow-ch', 'CORE', '慢渠道', 0, 5, 60, 'ENABLED', 'UNKNOWN', 1, 'it3', now(), 'it3', now()),
                       ('DEFAULT', 'fail-ch', 'CORE', '恒败渠道', 0, 2, 60, 'ENABLED', 'UNKNOWN', 1, 'it3', now(), 'it3', now())
                ON CONFLICT (channel_key) DO NOTHING
                """.trimIndent(),
            )
        }

        private fun executeSql(sql: String) {
            ds.connection.use { conn -> conn.createStatement().use { st -> st.execute(sql) } }
        }

        companion object {
            private val appliedOnce = mutableSetOf<String>()
        }
    }

    /** ORG_ROLE 圈人 fake（N2 同款——匹配决策段消费） */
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
        ) = emptyList<OrgUnitView>()

        override fun resolveCompany(orgId: Long) = null

        override fun listCrewMembers(crewOrgId: Long) = emptyList<PersonSummaryView>()

        override fun listOrgMembers(orgId: Long) = emptyList<PersonSummaryView>()

        override fun listOrgMembersByOrgIds(orgIds: Collection<Long>) = emptyList<PersonSummaryView>()

        override fun listByCrewTree(
            treeKey: String,
            includeDisabled: Boolean,
        ) = emptyList<OrgUnitView>()
    }

    /** 姓名快照 fake（N2 同款） */
    class FakePersonProfile : PersonProfileApi {
        override fun byUsername(username: String) = null

        override fun batchProfile(
            personIds: List<Long>,
            moment: KxInstant?,
        ) = emptyList<PersonProfileView>()

        override fun listByRoleKey(roleKey: String) = emptyList<PersonSummaryView>()

        override fun batchByUsername(usernames: Collection<String>): List<PersonSummaryView> =
            usernames.map { PersonSummaryView(0L, it, "名-$it", PersonStatus.ACTIVE) }
    }

    @Autowired
    private lateinit var dataSource: DataSource

    @Autowired
    private lateinit var transactions: MessageTransactions

    @Autowired
    private lateinit var txManager: PlatformTransactionManager

    @Autowired
    private lateinit var publisher: OutboxPublisherImpl

    @Autowired
    private lateinit var matcher: OutboxMatcher

    @Autowired
    private lateinit var pipeline: DeliveryPipelineService

    @Autowired
    private lateinit var messageRepository: OutboxMessageRepository

    @Autowired
    private lateinit var sendLogRepository: SendLogRepository

    @Autowired
    private lateinit var deadLetterRepository: DeadLetterRepository

    @Autowired
    private lateinit var notificationRepository: NotificationRepository

    @Autowired
    private lateinit var channelDirectory: ChannelDirectory

    @Autowired
    private lateinit var ruleService: RuleService

    @Autowired
    private lateinit var templateService: TemplateService

    @Autowired
    private lateinit var notificationService: NotificationService

    @Autowired
    private lateinit var notificationController: NotificationController

    @Autowired
    private lateinit var deadLetterService: DeadLetterService

    @Autowired
    private lateinit var activeRuleCache: ActiveRuleCache

    @Autowired
    private lateinit var eventRepository: OutboxEventRepository

    @Autowired
    private lateinit var registrar: MessageRegistrar

    private val txTemplate: TransactionTemplate by lazy { TransactionTemplate(txManager) }

    @BeforeEach
    fun resetCaches() {
        // 上下文级 TTL 缓存跨用例失效（本用例新建规则/渠道配置即时可见——N2 IT 同款口径）
        activeRuleCache.evict()
        channelDirectory.evict()
        // 前序用例残留清场（断言面与认领面按用例隔离——失败级联不跨用例放大；e3-% 事件/消息域为本类独占）
        executeSql("DELETE FROM kx_notification WHERE event_type LIKE 'it3.event.%' OR event_type = 'unknown'")
        executeSql("DELETE FROM kx_msg_dead_letter WHERE event_id LIKE 'e3-%'")
        executeSql("DELETE FROM kx_msg_send_log WHERE event_id LIKE 'e3-%'")
        executeSql("DELETE FROM kx_outbox_message WHERE event_id LIKE 'e3-%'")
        executeSql("DELETE FROM kx_outbox_event WHERE event_id LIKE 'e3-%'")
    }

    // ------------------------------------------------------------------ ① 双投递器并发拾取不重复投递

    @Test
    fun `① SKIP LOCKED 双投递器并发拾取——五消息两管道分领恰一次投递`() {
        templateService.create("it3-tpl-conc", "in-site", "并发 {{businessKey}}", "正文 {{businessKey}}")
        templateService.publish("it3-tpl-conc")
        createAndEnable(
            "it3-conc",
            "并发规则",
            "it3.event.conc",
            null,
            "it3-tpl-conc",
            recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
        )

        repeat(5) { n -> publishEvent("e3-conc-$n", "it3.event.conc") }
        assertEquals(5, matcher.matchDueBatch(), "五事件全匹配")
        assertEquals(5, rowsLike("e3-conc-").size, "五消息行待投递（事件前缀域）")

        // 本地第二投递器（同仓同管道逻辑——独立令牌桶注册表与执行器，模拟同进程双实例语义）
        val second =
            DeliveryPipelineService(
                messageRepository,
                sendLogRepository,
                deadLetterRepository,
                channelDirectory,
                registrar,
                transactions,
                MessageClock(Clock.systemUTC()),
                MessageProperties(heartbeatSliceSeconds = 1),
            )
        val start = CountDownLatch(1)
        val claimedA = AtomicInteger(0)
        val claimedB = AtomicInteger(0)
        val first =
            thread(start = true) {
                start.await()
                claimedA.set(pipeline.deliverDueBatch(50))
            }
        val secondThread =
            thread(start = true) {
                start.await()
                claimedB.set(second.deliverDueBatch(50))
            }
        start.countDown()
        first.join()
        secondThread.join()
        assertEquals(5, claimedA.get() + claimedB.get(), "双投递器分领五行（无重复无遗漏）")

        assertEquals(0, transactions.readOnly { messageRepository.countBacklog() }, "全部 SENT")
        rowsLike("e3-conc-").forEach { assertEquals(MessageStatus.SENT.wire, it.status) }
        assertEquals(5, countNotifications("it3.event.conc"), "站内信五行——恰一次投递零重复")
        assertEquals(5, logCountLike("e3-conc-"), "生效尝试日志五行（事件前缀域）")
        second.shutdown()
    }

    // ------------------------------------------------------------------ ② 认领租约心跳

    @Test
    fun `② 租约心跳——发送存活期续期在途回收不触发 3s 慢渠道 SENT`() {
        templateService.create("it3-tpl-slow", "slow-ch", "慢 {{businessKey}}", "慢正文 {{businessKey}}")
        templateService.publish("it3-tpl-slow")
        createAndEnable(
            "it3-slow",
            "慢渠道规则",
            "it3.event.slow",
            null,
            "it3-tpl-slow",
            channelKey = "slow-ch",
            recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
        )
        publishEvent("e3-slow-heartbeat", "it3.event.slow")
        assertEquals(1, matcher.matchDueBatch())

        // send 3s > 心跳切片 1s：切片间隙 CAS 续期两轮（1s/2s），悬挂回收窗 5min 永不触发
        val began = System.nanoTime()
        assertEquals(1, pipeline.deliverDueBatch(50))
        val tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
        assertTrue(tookMs >= 2_900, "发送等待 3s 完整走完（切片轮询阻塞语义）：${tookMs}ms")
        val row = rowByEventId("e3-slow-heartbeat")
        assertEquals(MessageStatus.SENT.wire, row.status, "存活期续期在途——发送线程完成回写成功")
        assertEquals(1, successLogCount(), "生效尝试一条")
    }

    @Test
    fun `② 续期失败尝试作废——租约被改写零回写零日志（U6 #8）`() {
        templateService.create("it3-tpl-slow2", "slow-ch", "慢二 {{businessKey}}", "慢二正文 {{businessKey}}")
        templateService.publish("it3-tpl-slow2")
        createAndEnable(
            "it3-slow2",
            "慢渠道规则二",
            "it3.event.slow2",
            null,
            "it3-tpl-slow2",
            channelKey = "slow-ch",
            recipient = RecipientRuleDef.FixedUsers(listOf("bob")),
        )
        publishEvent("e3-slow-abandon", "it3.event.slow2")
        assertEquals(1, matcher.matchDueBatch())

        val delivery =
            thread(start = true) {
                pipeline.deliverDueBatch(50)
            }
        // 发送在途期租约被外部改写（模拟悬挂回收/并发认领语义）——续期 CAS 0 行
        Thread.sleep(500)
        executeSql(
            "UPDATE kx_outbox_message SET sending_since = sending_since + interval '999 milliseconds' WHERE event_id = 'e3-slow-abandon'",
        )
        delivery.join()

        val row = rowByEventId("e3-slow-abandon")
        assertEquals(MessageStatus.SENDING.wire, row.status, "续期失败整体作废——不回写不落日志不产死信")
        assertEquals(0, logCountByEventId("e3-slow-abandon"), "作废尝试零发送日志")
        // 收尾：改写租约推入悬挂窗并回收（JVM 时钟锚定——回收截止 JVM 侧判定，PG now() 相位差不进来）
        executeSql("UPDATE kx_outbox_message SET sending_since = '${jvmTimestamp(-360)}' WHERE event_id = 'e3-slow-abandon'")
        assertEquals(1, pipeline.recoverHanging(100), "悬挂回收置回 PENDING")
        assertEquals(MessageStatus.PENDING.wire, rowByEventId("e3-slow-abandon").status)
        executeSql("DELETE FROM kx_outbox_message WHERE event_id = 'e3-slow-abandon'")
    }

    // ------------------------------------------------------------------ ③ 结果回写前置 + 悬挂回收

    @Test
    fun `③ 回写前置 CAS——租约失配 0 行拒绝且零日志（M3③）`() {
        templateService.create("it3-tpl-cas", "in-site", "CAS {{businessKey}}", "CAS正文 {{businessKey}}")
        templateService.publish("it3-tpl-cas")
        createAndEnable(
            "it3-cas",
            "CAS规则",
            "it3.event.cas",
            null,
            "it3-tpl-cas",
            recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
        )
        publishEvent("e3-cas-stale", "it3.event.cas")
        assertEquals(1, matcher.matchDueBatch())

        // 手工认领（claimPending——SENDING sending_since=t0）→ 模拟并发改写租约 t1 → 旧租约结果拒绝
        val claimed = transactions.newTx { messageRepository.claimPending(10, OffsetDateTime.now()) }
        assertEquals(1, claimed.size)
        val stale = claimed.single()
        val staleLease = requireNotNull(stale.sendingSince) { "认领行租约缺失" }
        executeSql(
            "UPDATE kx_outbox_message SET sending_since = sending_since + interval '1 second' WHERE id = ${stale.id}",
        )

        // 成功结果按旧租约回写 → 0 行；退避结果同拒绝；DEAD 推进同拒绝（三分支 CAS 拒绝臂）
        assertEquals(0, pipeline.recordAttemptAndWriteBack(stale, SendLease(staleLease), SendResult.success()))
        assertEquals(0, pipeline.recordAttemptAndWriteBack(stale, SendLease(staleLease), SendResult.failure("FAKE_DOWN", "x")))
        assertEquals(MessageStatus.SENDING.wire, rowById(stale.id).status, "CAS 拒绝——状态机未被旧租约改写")
        assertEquals(0, logCountByEventId("e3-cas-stale"), "作废尝试零日志")
        assertEquals(0, deadLetterCountByEventId("e3-cas-stale"), "作废尝试零死信")

        // DEAD 分支 CAS 拒绝臂：retry_count 推至 max-1 + 旧租约失败结果 → DEAD 分支 markDead 0 行 → 死信跳过
        executeSql(
            "UPDATE kx_outbox_message SET sending_since = now() - interval '1 second', retry_count = ${stale.maxRetry - 1} WHERE id = ${stale.id}",
        )
        val deadRow = stale.copy(retryCount = stale.maxRetry - 1) // 分支条件读对象快照——推至超限走 DEAD 分支
        assertEquals(
            0,
            pipeline.recordAttemptAndWriteBack(deadRow, SendLease(staleLease), SendResult.failure("FAKE_DOWN", "x")),
            "DEAD 分支 CAS 拒绝 0 行",
        )
        assertEquals(0, deadLetterCountByEventId("e3-cas-stale"), "CAS 拒绝零死信")

        // 悬挂回收真臂：SENDING > 5min 置回 PENDING（回收后新认领可正常回写——同行全链复证；缺省批界 = 常量）
        executeSql("UPDATE kx_outbox_message SET sending_since = '${jvmTimestamp(-360)}' WHERE id = ${stale.id}")
        assertEquals(1, pipeline.recoverHanging())
        assertEquals(MessageStatus.PENDING.wire, rowById(stale.id).status)
        assertEquals(1, pipeline.deliverDueBatch(), "回收后重新认领投递成功（缺省批界）")
        assertEquals(MessageStatus.SENT.wire, rowById(stale.id).status)
        assertEquals(1, countNotifications("it3.event.cas"))
    }

    // ------------------------------------------------------------------ ④ 限速让路

    @Test
    fun `④ 限速让路——令牌耗尽 +15s 置回不烧预算零日志（U6 #7）`() {
        executeSql("UPDATE kx_msg_channel SET rate_limit_per_min = 1 WHERE channel_key = 'in-site'")
        channelDirectory.evict()
        try {
            templateService.create("it3-tpl-rate", "in-site", "限速 {{businessKey}}", "限速正文 {{businessKey}}")
            templateService.publish("it3-tpl-rate")
            createAndEnable(
                "it3-rate",
                "限速规则",
                "it3.event.rate",
                null,
                "it3-tpl-rate",
                recipient = RecipientRuleDef.FixedUsers(listOf("alice", "carol")),
            )
            publishEvent("e3-rate-pair", "it3.event.rate")
            assertEquals(1, matcher.matchDueBatch())
            assertEquals(2, rowsLike("e3-rate-").size, "同人双消息行")

            // 本地管道（全新令牌桶——测试与既有桶状态解耦）：首条消费 / 次条让路
            val local = localPipeline()
            assertEquals(2, local.deliverDueBatch(50))
            val rows = rowsLike("e3-rate-")
            val sentRow = rows.single { it.status == MessageStatus.SENT.wire }
            val deferredRow = rows.single { it.status == MessageStatus.PENDING.wire }
            assertEquals(0, deferredRow.retryCount, "限速让路不烧预算")
            // 双边钉：生产让路量恒 15s（DeliveryModels.RATE_LIMIT_DEFER_SECONDS = 15 →
            // DeliveryPipelineService 置回 PENDING 时 next_attempt_at = clock.now().plusSeconds(15)），
            // 写入时刻先于本读取时刻 ⇒ deferMs ≤ 15_000；下界 14_000 沿用原口径（写读间隔毫秒级余量）。
            // 原单边 `>= now + 14_000` 对「让路量被改大」（如误取 60s）不可判别。
            val deferMs = deferredRow.nextAttemptAt!!.toInstant().toEpochMilli() - System.currentTimeMillis()
            assertTrue(deferMs in 14_000L..16_000L, "让路 +15s（实测 defer=${deferMs}ms）")
            assertEquals(1, successLogCount(), "让路零发送日志")
            assertEquals(1, countNotifications("it3.event.rate"), "仅首条投递")
            executeSql("DELETE FROM kx_outbox_message WHERE id = ${deferredRow.id}")
            executeSql("DELETE FROM kx_notification WHERE idempotent_id = '${sentRow.uniqueId}'")
        } finally {
            executeSql("UPDATE kx_msg_channel SET rate_limit_per_min = 0 WHERE channel_key = 'in-site'")
            channelDirectory.evict()
        }
    }

    // ------------------------------------------------------------------ ⑤ 退避与死信 + 人工重发 + attempt_no 单调

    @Test
    fun `⑤ 恒败渠道退避序列 DEAD 死信 UPSERT 再死亡不撞唯一键 人工重发清零 attempt_no 单调`() {
        templateService.create("it3-tpl-fail", "fail-ch", "恒败 {{businessKey}}", "恒败正文 {{businessKey}}")
        templateService.publish("it3-tpl-fail")
        createAndEnable(
            "it3-fail",
            "恒败规则",
            "it3.event.fail",
            null,
            "it3-tpl-fail",
            channelKey = "fail-ch",
            recipient = RecipientRuleDef.FixedUsers(listOf("dave")),
        )
        publishEvent("e3-fail", "it3.event.fail")
        assertEquals(1, matcher.matchDueBatch())
        val local = localPipeline()

        // 第一败：retry 0+1=1 < 2 → PENDING + 退避 60s + send_log FAIL attempt 1
        assertEquals(1, local.deliverDueBatch(50))
        var row = rowByEventId("e3-fail")
        assertEquals(MessageStatus.PENDING.wire, row.status)
        assertEquals(1, row.retryCount)
        assertEquals(2, row.maxRetry, "max_retry 创建时取渠道 retry_max 固化")
        assertTrue(row.lastError.orEmpty().startsWith("FAKE_DOWN"))
        assertEquals(1, logCountByEventId("e3-fail"))

        // 第二败（推进到期）：retry 1+1=2 ≥ 2 → DEAD + 死信行 + send_log FAIL attempt 2
        executeSql("UPDATE kx_outbox_message SET next_attempt_at = '${jvmTimestamp(-1)}' WHERE event_id = 'e3-fail'")
        assertEquals(1, local.deliverDueBatch(50))
        row = rowByEventId("e3-fail")
        assertEquals(MessageStatus.DEAD.wire, row.status)
        val letter = transactions.readOnly { deadLetterRepository.findByMessageId(row.id) } ?: fail("死信行缺失")
        assertEquals("UNHANDLED", letter.handleStatus)
        val firstDeadCreateTime = letter.createTime
        assertEquals(2, logCountByEventId("e3-fail"))

        // 人工重发：DEAD→PENDING + manual_resent + retry_count 清零 + next_attempt_at=now；死信 → RESENT
        assertEquals(row.id, deadLetterService.resend(letter.id))
        row = rowByEventId("e3-fail")
        assertEquals(MessageStatus.PENDING.wire, row.status)
        assertEquals(0, row.retryCount, "人工重发清零")
        assertTrue(row.manualResent, "manual_resent 标记")
        assertEquals("RESENT", transactions.readOnly { deadLetterRepository.findById(letter.id) }!!.handleStatus)

        // 重发后第三败（retry 1 < 2 → PENDING）+ 第四败（DEAD）——再死亡 UPSERT 更新既有行
        executeSql("UPDATE kx_outbox_message SET next_attempt_at = '${jvmTimestamp(-1)}' WHERE event_id = 'e3-fail'")
        assertEquals(1, local.deliverDueBatch(50))
        assertEquals(MessageStatus.PENDING.wire, rowByEventId("e3-fail").status)
        executeSql("UPDATE kx_outbox_message SET next_attempt_at = '${jvmTimestamp(-1)}' WHERE event_id = 'e3-fail'")
        assertEquals(1, local.deliverDueBatch(50))
        assertEquals(MessageStatus.DEAD.wire, rowByEventId("e3-fail").status)
        val letterAgain = transactions.readOnly { deadLetterRepository.findByMessageId(row.id) } ?: fail("再死亡死信行缺失")
        assertEquals(letter.id, letterAgain.id, "一消息一行——UPSERT 更新既有行（U6 #1 防撞唯一键死循环）")
        assertEquals(firstDeadCreateTime, letterAgain.createTime, "create_time 保持首次死亡")
        assertEquals("UNHANDLED", letterAgain.handleStatus, "处理面复位 UNHANDLED")
        assertEquals(2, letterAgain.retryCount, "死亡时重试计数刷新")

        // attempt_no 对消息单调（重发清零 retry_count 不回退审计序号）
        val attempts =
            transactions.readOnly { sendLogRepository.listByMessageId(row.id) }.map { it.attemptNo }
        assertEquals(listOf(1, 2, 3, 4), attempts, "审计序号单调递增")
        assertTrue(
            transactions.readOnly { sendLogRepository.listByMessageId(row.id) }.all { it.result == "FAIL" },
            "恒败渠道零成功日志",
        )
    }

    // ------------------------------------------------------------------ ⑥/⑦ MERGE 合并窗口

    @Test
    fun `⑥ MERGE 窗口——三事件一清单行 窗口结束前不投递 正文清单拼接（验收 6）`() {
        templateService.create("it3-tpl-merge", "in-site", "超期主 {{businessKey}}", "超期正文 {{businessKey}}")
        templateService.publish("it3-tpl-merge")
        createAndEnable(
            "it3-merge",
            "合并规则",
            "it3.event.merge",
            null,
            "it3-tpl-merge",
            recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
            sendMode = SendMode.MERGE,
            mergeWindowSec = 300,
        )
        repeat(3) { n -> publishEvent("e3-merge-$n", "it3.event.merge") }
        assertEquals(3, matcher.matchDueBatch())

        // 三事件一合并行（unique_id = merge_group_key；merged_events[0..2]；next_attempt_at = 窗口结束）
        val merged = rowsLike("e3-merge-")
        assertEquals(1, merged.size, "同规则同人同窗三事件一消息行")
        val row = merged.single()
        assertEquals(row.mergeGroupKey, row.uniqueId, "合并行 unique_id = 窗口幂等锚")
        assertEquals(3, row.mergedEvents.orEmpty().size)
        assertEquals("e3-merge-0", row.mergedEvents.orEmpty()[0].eventId, "[0] = 主事件摘要")
        // next_attempt_at = 窗口结束（slot·w——相位随墙钟，槽位推算确定性断言）。期望值原样调
        // 被测纯函数 windowSlotOf 复算属循环断言（函数改错两值同向漂移）→ 改手工独立算式
        // ceil(sec/w)·w·1000（occurredSec = 正 epoch 秒，槽位下钳 1 的臂不参与本用例）。
        val occurredSec = row.mergedEvents!![0].occurredAt.toEpochMilliseconds() / 1000
        val expectedEndMs = ((occurredSec + 299) / 300) * 300_000L
        assertEquals(expectedEndMs, row.nextAttemptAt!!.toInstant().toEpochMilli(), "next_attempt_at = 窗口结束")
        // 窗口结束前投递批次零认领（到期谓词 next_attempt_at <= now——窗界近相位先推远再证零认领，JVM 时钟锚定）
        if (expectedEndMs - System.currentTimeMillis() < 2_000) {
            executeSql("UPDATE kx_outbox_message SET next_attempt_at = '${jvmTimestamp(10)}' WHERE id = ${row.id}")
        }
        assertEquals(0, pipeline.deliverDueBatch(50), "窗口结束前零认领")
        assertEquals(MessageStatus.PENDING.wire, rowByEventId("e3-merge-0").status)

        // 窗口结束（SQL 推进到期，JVM 时钟锚定）→ 投递 → 正文 = 主事件文 + 合并清单
        executeSql("UPDATE kx_outbox_message SET next_attempt_at = '${jvmTimestamp(-1)}' WHERE id = ${row.id}")
        assertEquals(1, pipeline.deliverDueBatch(50))
        assertEquals(MessageStatus.SENT.wire, rowByEventId("e3-merge-0").status)
        val notification =
            transactions.readOnly {
                transactions.readOnly { notificationRepository.findByIdempotentId(row.uniqueId) }
            } ?: fail("合并通知行缺失")
        assertTrue(notification.content.contains("超期正文"), "主事件落库文在前")
        assertTrue(notification.content.contains("—— 本次合并 3 条同规则事件 ——"), "合并计数分隔")
        // 清单行逐事件判别（原 `contains("e3-merge-2") || contains("超期主")` 的 || 恒真——主事件
        // 落库文一侧即可满足）。assembleMergedBody 清单行 = `· MM-dd HH:mm <该事件标题>`，
        // 标题渲染含各事件 businessKey（BK-<eventId>）；主事件正文段只含 e3-merge-0。
        assertTrue(notification.content.contains("超期主 BK-e3-merge-2"), "清单行承载末事件摘要：${notification.content}")
        assertTrue(notification.content.contains("超期主 BK-e3-merge-1"), "清单行承载次事件摘要：${notification.content}")
        assertEquals(
            2,
            notification.content.lines().count { it.startsWith("· ") },
            "清单行数 = merged_events.drop(1)（主事件不入清单）",
        )
    }

    @Test
    fun `⑦ 窗口关闭降级——SENT 后同窗事件降级独立消息按事件幂等键投递`() {
        templateService.create("it3-tpl-merge2", "in-site", "降级 {{businessKey}}", "降级正文 {{businessKey}}")
        templateService.publish("it3-tpl-merge2")
        createAndEnable(
            "it3-merge2",
            "降级规则",
            "it3.event.merge2",
            null,
            "it3-tpl-merge2",
            recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
            sendMode = SendMode.MERGE,
            mergeWindowSec = 300,
        )
        publishEvent("e3-mdg-0", "it3.event.merge2")
        assertEquals(1, matcher.matchDueBatch())
        val mergeRow = rowsLike("e3-mdg-").single()
        assertEquals("e3-mdg-0", mergeRow.mergedEvents!!.single().eventId)
        // 首事件行投递 → 窗口关闭（推进到期 JVM 时钟锚定——PG now() 与认领谓词 JVM now 双钟相位差即 flake 根因）
        executeSql("UPDATE kx_outbox_message SET next_attempt_at = '${jvmTimestamp(-1)}' WHERE id = ${mergeRow.id}")
        assertEquals(1, pipeline.deliverDueBatch(50))
        assertEquals(MessageStatus.SENT.wire, rowByEventId("e3-mdg-0").status)

        // 同窗后续事件 → 追加 0 行（非 PENDING）→ 降级独立行（事件幂等键）→ 立即投递
        publishEvent("e3-mdg-1", "it3.event.merge2")
        assertEquals(1, matcher.matchDueBatch())
        val rows = rowsLike("e3-mdg-")
        assertEquals(2, rows.size, "降级独立行")
        val independent = rows.single { it.id != mergeRow.id }
        assertEquals(null, independent.mergeGroupKey, "独立行无窗口锚")
        // unique_id 期望值原样调用写入侧同一纯函数 uniqueIdOf = 循环断言（函数改错两值同变）→
        // 钉独立算出的摘要：sha256Hex("e3-mdg-1␀it3-merge2␀alice␀TO")（NUL 分隔 UTF-8；
        // 外部 sha256 工具独立算得）——键序 / 分隔符 / 收件人类型位一改即红。
        assertEquals(
            "1254b9bd545eb3729a3cb5641d5242eb1f53a11a029c64ae2acc2a1a646e3236",
            independent.uniqueId,
            "独立行 unique_id = 事件幂等键",
        )
        assertTrue(
            independent.uniqueId != mergeRow.uniqueId,
            "独立行幂等键 ≠ 合并行窗口锚（事件幂等域与窗口幂等域分离）",
        )
        assertEquals(1, pipeline.deliverDueBatch(50), "独立行立即到期投递")
        assertEquals(MessageStatus.SENT.wire, rowByEventId("e3-mdg-1").status)
        assertEquals(2, countNotifications("it3.event.merge2"), "合并行 + 独立行双通知")
    }

    // ------------------------------------------------------------------ ⑧ 幂等 + 附：事件行缺位降级

    @Test
    fun `⑧ 站内信 UQ 幂等——同 unique_id 重投幂等成功零重复（验收 2）`() {
        templateService.create("it3-tpl-idem", "in-site", "幂等 {{businessKey}}", "幂等正文 {{businessKey}}")
        templateService.publish("it3-tpl-idem")
        createAndEnable(
            "it3-idem",
            "幂等规则",
            "it3.event.idem",
            null,
            "it3-tpl-idem",
            recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
        )
        publishEvent("e3-idem", "it3.event.idem")
        assertEquals(1, matcher.matchDueBatch())
        assertEquals(1, pipeline.deliverDueBatch(50))
        val row = rowByEventId("e3-idem")
        assertEquals(1, countNotifications("it3.event.idem"))

        // 同 unique_id 消息行重投（SENT 行复位 PENDING——unique_id 不变重放语义）：站内信 UQ 冲突按幂等成功
        executeSql(
            """
            UPDATE kx_outbox_message SET status = 'PENDING', sent_at = NULL, retry_count = 0, manual_resent = FALSE,
                next_attempt_at = NULL, last_error = NULL, update_time = now()
            WHERE id = ${row.id}
            """.trimIndent(),
        )
        assertEquals(1, pipeline.deliverDueBatch(50))
        assertEquals(MessageStatus.SENT.wire, rowByEventId("e3-idem").status)
        assertEquals(1, countNotifications("it3.event.idem"), "站内信 UQ 幂等——零重复通知")
    }

    @Test
    fun `附 事件行缺位——站内信 eventType 降级 unknown DETAIL 不阻断投递`() {
        executeSql(
            """
            INSERT INTO kx_outbox_message (tenant_id, unique_id, event_id, business_key, trace_id, rule_key, rule_version,
                template_key, template_version, channel_key, recipient_id, recipient_name, recipient_type, title, body,
                status, retry_count, max_retry, manual_resent, create_time, update_time)
            VALUES ('DEFAULT', 'e3-ghost-uid', 'e3-ghost-event', 'BK-GHOST', NULL, 'it3-ghost', 1,
                'tpl-fallback', 1, 'in-site', 'alice', NULL, 'TO', '幽灵标题', '幽灵正文',
                'PENDING', 0, 5, FALSE, now(), now())
            """.trimIndent(),
        )
        assertEquals(1, pipeline.deliverDueBatch(50))
        val notification = transactions.readOnly { notificationRepository.findByIdempotentId("e3-ghost-uid") } ?: fail("幽灵通知缺失")
        assertEquals("unknown", notification.eventType, "事件行缺位降级 unknown")
        assertEquals("DETAIL", notification.targetType, "task_id null → DETAIL")
    }

    // ------------------------------------------------------------------ ⑨ 通知中心消费面

    @Test
    fun `⑨ 消费面——越权 40406 同码 已读幂等 batch-read read-all summary jump-target`() {
        templateService.create("it3-tpl-ntf", "in-site", "通知 {{businessKey}}", "通知正文 {{businessKey}}")
        templateService.publish("it3-tpl-ntf")
        createAndEnable(
            "it3-ntf",
            "通知规则",
            "it3.event.ntf",
            null,
            "it3-tpl-ntf",
            recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
        )
        // 数据视角自清：先全部已读（前序用例 UNREAD 残留归零——断言面收窄到本用例三件）
        ActorContext.set(ActorSnapshot(username = "alice"))
        try {
            notificationService.readAll()
        } finally {
            ActorContext.clear()
        }
        repeat(3) { n -> publishEvent("e3-ntf-$n", "it3.event.ntf") }
        assertEquals(3, matcher.matchDueBatch())
        assertEquals(3, pipeline.deliverDueBatch(50))

        // 数据视角收口：recipient = 当前操作人（alice 三条）
        ActorContext.set(ActorSnapshot(username = "alice"))
        try {
            assertEquals(3L, notificationService.unreadCount())
            val page = notificationService.page(null, "UNREAD", null, null, 1, 20)
            assertEquals(3, page.rows.size)
            assertEquals(3L, page.total)
            val summary = notificationService.summary()
            assertEquals(3L, summary.total)
            assertEquals(3L, summary.unread)
            assertEquals(1, summary.groups.size, "单 event_type 分组")

            // 单条已读幂等（M3——重复已读返回 false）
            val first = page.rows.last() // createTime DESC——last = 最早事件（e3-ntf-0），断言锚稳定
            assertTrue(notificationService.markRead(first.id), "首读推进")
            assertEquals("READ", notificationService.get(first.id).readStatus)
            assertFalse(notificationService.markRead(first.id), "重复已读幂等")
            assertEquals(2L, notificationService.unreadCount())

            // 批量已读 + 全部已读
            val batchIds = notificationService.page(null, "UNREAD", null, null, 1, 20).rows.map { it.id }
            assertEquals(2, notificationService.batchRead(batchIds))
            assertEquals(0L, notificationService.unreadCount())
            publishEvent("e3-ntf-9", "it3.event.ntf")
            assertEquals(1, matcher.matchDueBatch())
            assertEquals(1, pipeline.deliverDueBatch(50))
            assertEquals(1, notificationService.readAll())
            assertEquals(0L, notificationService.unreadCount())
            assertEquals(0, notificationService.batchRead(emptyList()), "空集零推进")

            // 深链解析（DETAIL 单形态起步——最早事件行锚）
            val jump = notificationService.jumpTarget(first.id)
            assertEquals("DETAIL", jump.targetType)
            assertEquals("BK-e3-ntf-0", jump.businessKey)
            assertEquals(null, jump.taskId)
        } finally {
            ActorContext.clear()
        }

        // 越权/不存在同码 40406（防枚举——不暴露存在性）
        ActorContext.set(ActorSnapshot(username = "alice"))
        val aliceFirstId =
            notificationService
                .page(null, null, null, null, 1, 1)
                .rows
                .first()
                .id
        ActorContext.clear()
        ActorContext.set(ActorSnapshot(username = "carol"))
        try {
            assertErrorCode(40406) { notificationService.get(aliceFirstId) }
            assertErrorCode(40406) { notificationService.markRead(aliceFirstId) }
            assertErrorCode(40406) { notificationService.jumpTarget(aliceFirstId) }
            assertErrorCode(40406) { notificationService.get(999_999L) }
        } finally {
            ActorContext.clear()
        }

        // 消费面读锚前置：上方已把 alice 的未读**推满到 0**（开头 readAll 自清 + 单条 / 批量 / readAll 全量推进，
        // 且逐条断言过 unreadCount()==0），此处再投一条，让 wire 面读到的未读集合非空且条数确定 = 1。
        // 走同一条 matcher → pipeline 投递路径，不用裸 INSERT——裸插只测夹具，测不到消费面读的正是这条链写下的行。
        publishEvent("e3-ntf-w", "it3.event.ntf")
        assertEquals(1, matcher.matchDueBatch())
        assertEquals(1, pipeline.deliverDueBatch(50))

        // web 薄层：消费面端点族全量直调（wire 投影 + mapper 面——信封包装由平台 converter 承载不入本测）
        ActorContext.set(ActorSnapshot(username = "alice"))
        try {
            val firstWire =
                notificationController
                    .listNotifications(
                        1,
                        20,
                        eventType = null,
                        readStatus = null,
                        createdFrom = null,
                        createdTo = null,
                    ).body!!
                    .items
                    .last()
            val wirePage =
                notificationController.listNotifications(
                    1,
                    20,
                    eventType = null,
                    readStatus = null,
                    createdFrom = null,
                    createdTo = null,
                )
            assertTrue(wirePage.body!!.total >= 3, "wire 分页投影")
            val wireSummary = notificationController.getNotificationSummary().body!!
            assertTrue(wireSummary.groups.isNotEmpty(), "分类分组投影")
            val unreadWire = notificationController.getUnreadCount().body!!
            // 判别面（原 `assertTrue(count >= 0)` 恒真，计数不可能为负，已替换）：flat 计数与分组 unread
            // 求和是两条独立 SQL（NotificationRepository.kt:127-133 单表 count vs :106-123
            // groupBy(event_type) 的 unread 子查询），同谓词同收件人 ⇒ 必相等；
            // 任一处漏 recipient_id 或漏 read_status='UNREAD' 谓词，两路即分叉。
            assertEquals(
                wireSummary.groups.sumOf { it.unread },
                unreadWire.count,
                "flat 未读数必须等于分组未读求和（两条独立查询同谓词）",
            )
            // 阳性对照钉**恰为 1**，不写「> 0」：本用例已把 alice 的未读推到 0，之后只经 matcher → pipeline 补投 1 条，
            // 本段又只读不写 ⇒ 条数由夹具本身确定（前序用例的漂移已被开头 readAll 收口，故绝对值可钉）。
            // 「> 0」放不住两路同向偏差：分组少算一档、flat 多算已读行，等式照样成立而值已经错了。
            assertEquals(1L, unreadWire.count, "阳性对照：未读 = 全量置读后经投递链补投的那 1 条（防上方等式空转）")
            // 窗口筛选 wire 换轨面（createdFrom/createdTo Instant 非 null 臂）
            val nowKx = KxInstant.fromEpochMilliseconds(System.currentTimeMillis())
            val windowed =
                notificationController
                    .listNotifications(
                        1,
                        20,
                        eventType = null,
                        readStatus = "READ",
                        createdFrom = nowKx.minus(Duration.parse("PT1H")),
                        createdTo = nowKx.plus(Duration.parse("PT1H")),
                    ).body!!
            assertTrue(windowed.items.isNotEmpty(), "已读窗口筛选命中")
            // READ 态 wire 投影（readAt 非 null 臂）
            val readWire = windowed.items.first()
            assertTrue(readWire.readAt != null, "已读时刻投影")
            val wireNotification = notificationController.getNotification(firstWire.id).body!!
            assertEquals(Notification.ReadStatus.READ, wireNotification.readStatus, "单条 wire 投影")
            assertTrue(notificationController.markNotificationRead(firstWire.id, null).body!! == false, "重复已读幂等（wire 面）")
            val batchWire =
                notificationController
                    .batchMarkNotificationsRead(
                        BatchReadRequest(ids = emptyList()),
                        null,
                    ).body!!
            assertEquals(0L, batchWire.updated, "空 ids 批量已读推进条数 = 0")
            // 原 `assertTrue(updated >= 0)` 恒真，已替换为同刻前后对：调用前角标 = 本次推进条数，
            // 调用后角标归零（markAllRead 谓词 = recipient_id ∧ read_status='UNREAD'，
            // NotificationRepository.kt:181-191 返回受影响行数；漏任一谓词或误计已读行即红）。
            // 注：`updated`/`UnreadCount.count` 生成物均为 kotlin.Long（int64），钉值一律 Long 字面量。
            val unreadBeforeAll = notificationController.getUnreadCount().body!!.count
            val readAllWire = notificationController.markAllNotificationsRead(null).body!!
            assertEquals(unreadBeforeAll, readAllWire.updated, "全部已读推进条数 = 调用前未读角标（同谓词面）")
            val unreadAfterAll = notificationController.getUnreadCount().body!!.count
            assertEquals(0L, unreadAfterAll, "全量置读后未读角标必须归零")
            val jumpWire = notificationController.getNotificationJumpTarget(firstWire.id).body!!
            assertEquals(JumpTarget.TargetType.DETAIL, jumpWire.targetType)
            assertEquals("BK-e3-ntf-0", jumpWire.businessKey)
            // TODO 深链 wire 臂（task_id 非空通知——JumpTarget.TargetType.TODO + taskId 投影）
            transaction {
                publisher.publish(
                    KEvent(
                        eventId = "e3-ntf-todo",
                        eventType = "it3.event.ntf",
                        occurredAt = KxInstant.fromEpochMilliseconds(System.currentTimeMillis()),
                        scope = KEventScope(businessKey = "BK-e3-ntf-todo", taskId = "t-ntf"),
                    ),
                )
            }
            assertEquals(1, matcher.matchDueBatch())
            assertEquals(1, pipeline.deliverDueBatch(50))
            val todoJumpId =
                transactions.readOnly { notificationRepository.findByIdempotentId(rowByEventId("e3-ntf-todo").uniqueId) }!!.id
            val todoJumpWire = notificationController.getNotificationJumpTarget(todoJumpId).body!!
            assertEquals(JumpTarget.TargetType.TODO, todoJumpWire.targetType)
            assertEquals("t-ntf", todoJumpWire.taskId)
            // UNREAD wire 投影（readAt null 臂——TODO 事件在末次 readAll 之后送达，未读态）
            val unreadWireRow =
                notificationController
                    .listNotifications(
                        1,
                        20,
                        eventType = null,
                        readStatus = "UNREAD",
                        createdFrom = null,
                        createdTo = null,
                    ).body!!
                    .items
                    .first()
            assertTrue(unreadWireRow.readAt == null, "未读态 readAt null 投影")
        } finally {
            ActorContext.clear()
        }

        // 缺身份 40101（ActorContext.require 端点侧承载）
        assertErrorCode(40101) { notificationService.unreadCount() }
    }

    // ------------------------------------------------------------------ ⑩ 不阻塞流程

    @Test
    fun `⑩ 不阻塞流程——发布与匹配零渠道 IO 慢渠道在册业务面毫秒级提交（验收 5）`() {
        templateService.create("it3-tpl-nb", "slow-ch", "不阻塞 {{businessKey}}", "不阻塞正文 {{businessKey}}")
        templateService.publish("it3-tpl-nb")
        createAndEnable(
            "it3-nb",
            "不阻塞规则",
            "it3.event.nb",
            null,
            "it3-tpl-nb",
            channelKey = "slow-ch",
            recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
        )

        // 发布（业务事务内只写事件记录——慢渠道 3s 不进发布路径）
        val began = System.nanoTime()
        txTemplate.execute { publishEvent("e3-nb", "it3.event.nb") }
        val publishMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
        assertTrue(publishMs < 2_000, "发布零渠道 IO：${publishMs}ms << 慢渠道 3s")

        // 匹配同样零渠道 IO（决策段纯决策 + 落库）
        val matchBegan = System.nanoTime()
        assertEquals(1, matcher.matchDueBatch())
        val matchMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - matchBegan)
        assertTrue(matchMs < 2_000, "匹配零渠道 IO：${matchMs}ms")
        assertEquals(
            EventMatchStatus.MATCHED.wire,
            transactions.readOnly { eventRepository.findByEventId("e3-nb") }!!.status,
            "事件段 MATCHED",
        )
        assertEquals(MessageStatus.PENDING.wire, rowByEventId("e3-nb").status, "消息行在库待投递——投递面延迟与业务解耦")
        executeSql("DELETE FROM kx_outbox_message WHERE event_id = 'e3-nb'")
    }

    // ------------------------------------------------------------------ 守卫臂（渠道停用 / 适配器缺位 / 适配器异常 / 超时）

    @Test
    fun `附 守卫臂——停用渠道 CHANNEL_DISABLED 适配器缺位 CHANNEL_NOT_REGISTERED 适配器异常 ADAPTER_ERROR`() {
        templateService.create("it3-tpl-guard", "in-site", "守卫 {{businessKey}}", "守卫正文 {{businessKey}}")
        templateService.publish("it3-tpl-guard")
        createAndEnable(
            "it3-guard-disabled",
            "停用渠道规则",
            "it3.event.guard.off",
            null,
            "it3-tpl-guard",
            recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
        )
        // 停用渠道 → CHANNEL_DISABLED 按本次失败计进退避链 + 发送日志（生效尝试）
        executeSql("UPDATE kx_msg_channel SET status = 'DISABLED' WHERE channel_key = 'in-site'")
        channelDirectory.evict()
        publishEvent("e3-guard-off", "it3.event.guard.off")
        assertEquals(1, matcher.matchDueBatch())
        assertEquals(1, localPipeline().deliverDueBatch(50))
        val offRow = rowByEventId("e3-guard-off")
        assertEquals(MessageStatus.PENDING.wire, offRow.status, "停用渠道失败进退避")
        assertEquals(1, logCountByEventId("e3-guard-off"), "守卫失败落生效尝试日志")
        assertTrue(offRow.lastError.orEmpty().startsWith("CHANNEL_DISABLED"))

        // 适配器缺位（channel_key 无注册 bean 也无配置行 → 缺省配置 ENABLED）→ CHANNEL_NOT_REGISTERED
        executeSql("UPDATE kx_msg_channel SET status = 'ENABLED' WHERE channel_key = 'in-site'")
        channelDirectory.evict()
        executeSql(
            """
            INSERT INTO kx_outbox_message (tenant_id, unique_id, event_id, business_key, trace_id, rule_key, rule_version,
                template_key, template_version, channel_key, recipient_id, recipient_name, recipient_type, title, body,
                status, retry_count, max_retry, manual_resent, create_time, update_time)
            VALUES ('DEFAULT', 'e3-guard-ghost-uid', 'e3-guard-ghost', 'BK-GUARD', NULL, 'it3-guard', 1,
                'tpl-fallback', 1, 'ghost-ch', 'alice', NULL, 'TO', '幽灵渠道标题', '正文',
                'PENDING', 0, 5, FALSE, now(), now())
            """.trimIndent(),
        )
        assertEquals(1, localPipeline().deliverDueBatch(50))
        val ghostRow = rowByEventId("e3-guard-ghost")
        assertEquals(MessageStatus.PENDING.wire, ghostRow.status)
        assertTrue(ghostRow.lastError.orEmpty().startsWith("CHANNEL_NOT_REGISTERED"), "适配器缺位进重试链")
        assertEquals(1, logCountByEventId("e3-guard-ghost"))
        // 清理（后继用例认领面隔离）
        executeSql("DELETE FROM kx_outbox_message WHERE event_id = 'e3-guard-ghost'")
        executeSql("DELETE FROM kx_msg_send_log WHERE event_id = 'e3-guard-ghost'")
        executeSql("DELETE FROM kx_outbox_message WHERE event_id = 'e3-guard-off'")
        executeSql("DELETE FROM kx_msg_send_log WHERE event_id = 'e3-guard-off'")
    }

    @Test
    fun `附 认领行租约缺失防御臂——deliverOne 直驱 requireNotNull 抛出（组任务 onFailure 消费）`() {
        val handBuilt =
            OutboxMessageRow(
                id = -1L,
                tenantId = "DEFAULT",
                uniqueId = "e3-defensive-uid",
                eventId = "e3-defensive",
                businessKey = null,
                traceId = null,
                ruleKey = "it3-defensive",
                ruleVersion = 1,
                templateKey = "tpl",
                templateVersion = 1,
                channelKey = "in-site",
                recipientId = "alice",
                recipientName = null,
                recipientType = "TO",
                title = "防御",
                body = "正文",
                mergeGroupKey = null,
                mergedEvents = null,
                status = MessageStatus.SENDING.wire,
                sendingSince = null, // 防御面：认领行必带租约——null = 调用面配错
                retryCount = 0,
                maxRetry = 5,
                nextAttemptAt = null,
                lastError = null,
                sentAt = null,
                manualResent = false,
                createTime = OffsetDateTime.now(),
                updateTime = OffsetDateTime.now(),
            )
        assertThrows<IllegalArgumentException> { pipeline.deliverOne(handBuilt, ChannelSendConfig.DEFAULT) }
    }

    @Test
    fun `附 适配器异常隔离——恒抛渠道 ADAPTER_ERROR 兜底 单条作废不中断后继（U6 #1）`() {
        templateService.create("it3-tpl-throw", "throw-ch", "恒抛 {{businessKey}}", "恒抛正文 {{businessKey}}")
        templateService.publish("it3-tpl-throw")
        createAndEnable(
            "it3-throw",
            "恒抛规则",
            "it3.event.throw",
            null,
            "it3-tpl-throw",
            channelKey = "throw-ch",
            recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
        )
        publishEvent("e3-throw", "it3.event.throw")
        assertEquals(1, matcher.matchDueBatch())
        assertEquals(1, localPipeline().deliverDueBatch(50))
        val row = rowByEventId("e3-throw")
        assertEquals(MessageStatus.PENDING.wire, row.status, "适配器异常按本次失败计进退避")
        assertTrue(row.lastError.orEmpty().startsWith("ADAPTER_ERROR"))
        assertEquals(1, logCountByEventId("e3-throw"))
        executeSql("DELETE FROM kx_outbox_message WHERE event_id = 'e3-throw'")
        executeSql("DELETE FROM kx_msg_send_log WHERE event_id = 'e3-throw'")
    }

    @Test
    fun `附 发送超时——SEND_TIMEOUT 按本次失败计 迟到结果被状态前置拒绝`() {
        templateService.create("it3-tpl-slow3", "slow-ch", "慢三 {{businessKey}}", "慢三正文 {{businessKey}}")
        templateService.publish("it3-tpl-slow3")
        createAndEnable(
            "it3-slow3",
            "慢渠道规则三",
            "it3.event.slow3",
            null,
            "it3-tpl-slow3",
            channelKey = "slow-ch",
            recipient = RecipientRuleDef.FixedUsers(listOf("carol")),
        )
        // 渠道超时压至 1s（< 心跳切片）→ send 3s 超时取消 + SEND_TIMEOUT 退避
        executeSql("UPDATE kx_msg_channel SET send_timeout_sec = 1 WHERE channel_key = 'slow-ch'")
        channelDirectory.evict()
        publishEvent("e3-slow-timeout", "it3.event.slow3")
        assertEquals(1, matcher.matchDueBatch())
        assertEquals(1, localPipeline().deliverDueBatch(50))
        val row = rowByEventId("e3-slow-timeout")
        assertEquals(MessageStatus.PENDING.wire, row.status, "SEND_TIMEOUT 按本次失败计进退避")
        assertTrue(row.lastError.orEmpty().startsWith("SEND_TIMEOUT"))
        assertEquals(1, logCountByEventId("e3-slow-timeout"))
        executeSql("UPDATE kx_msg_channel SET send_timeout_sec = 60 WHERE channel_key = 'slow-ch'")
        channelDirectory.evict()
        executeSql("DELETE FROM kx_outbox_message WHERE event_id = 'e3-slow-timeout'")
        executeSql("DELETE FROM kx_msg_send_log WHERE event_id = 'e3-slow-timeout'")
    }

    @Test
    fun `附 站内信 TODO 深链与落库失败降级——task_id 推导 TODO 超长标题 IN_SITE_INSERT_FAILED 退避`() {
        // 事件 task_id 非空 → target_type TODO（推导逻辑随任务面批启用的现状预演臂）
        transaction {
            publisher.publish(
                KEvent(
                    eventId = "e3-todo",
                    eventType = "it3.event.todo",
                    occurredAt = KxInstant.fromEpochMilliseconds(System.currentTimeMillis()),
                    scope = KEventScope(businessKey = "BK-TODO", taskId = "t-9"),
                ),
            )
        }
        templateService.create("it3-tpl-todo", "in-site", "待办 {{businessKey}}", "待办正文 {{businessKey}}")
        templateService.publish("it3-tpl-todo")
        createAndEnable(
            "it3-todo",
            "待办规则",
            "it3.event.todo",
            null,
            "it3-tpl-todo",
            recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
        )
        assertEquals(1, matcher.matchDueBatch())
        assertEquals(1, pipeline.deliverDueBatch(50))
        val todoNotification =
            transactions.readOnly { notificationRepository.findByIdempotentId(rowByEventId("e3-todo").uniqueId) }
                ?: fail("TODO 通知缺失")
        assertEquals("TODO", todoNotification.targetType, "task_id 非空 → TODO")
        assertEquals("t-9", todoNotification.taskId)
        assertEquals("it3.event.todo", todoNotification.eventType)
        // 空白 task_id 臂（推导边界——空白视同 null → DETAIL）
        transaction {
            publisher.publish(
                KEvent(
                    eventId = "e3-todo-blank",
                    eventType = "it3.event.todo",
                    occurredAt = KxInstant.fromEpochMilliseconds(System.currentTimeMillis()),
                    scope = KEventScope(businessKey = "BK-TODO", taskId = "  "),
                ),
            )
        }
        assertEquals(1, matcher.matchDueBatch())
        assertEquals(1, pipeline.deliverDueBatch(50))
        val blankNotification =
            transactions.readOnly { notificationRepository.findByIdempotentId(rowByEventId("e3-todo-blank").uniqueId) }
                ?: fail("空白 task_id 通知缺失")
        assertEquals("DETAIL", blankNotification.targetType, "空白 task_id → DETAIL")
        assertEquals("  ", blankNotification.taskId)

        // 站内信落库失败降级：真 PG 触发器注入 INSERT 异常（RuntimeFormdataIT 同款口径）
        //   → IN_SITE_INSERT_FAILED → 按本次失败计进退避链不阻塞
        executeSql(
            """
            CREATE OR REPLACE FUNCTION kx_it3_block_notification_insert() RETURNS trigger AS ${'$'}func${'$'}
            BEGIN
              IF NEW.idempotent_id = 'e3-overflow-uid' THEN
                RAISE EXCEPTION 'IT 注入：站内信落库失败';
              END IF;
              RETURN NEW;
            END;
            ${'$'}func${'$'} LANGUAGE plpgsql
            """.trimIndent(),
        )
        executeSql(
            "CREATE TRIGGER trg_it3_block_notification BEFORE INSERT ON kx_notification " +
                "FOR EACH ROW EXECUTE FUNCTION kx_it3_block_notification_insert()",
        )
        executeSql(
            """
            INSERT INTO kx_outbox_message (tenant_id, unique_id, event_id, business_key, trace_id, rule_key, rule_version,
                template_key, template_version, channel_key, recipient_id, recipient_name, recipient_type, title, body,
                status, retry_count, max_retry, manual_resent, create_time, update_time)
            VALUES ('DEFAULT', 'e3-overflow-uid', 'e3-overflow', 'BK-OVERFLOW', NULL, 'it3-overflow', 1,
                'tpl-fallback', 1, 'in-site', 'bob', NULL, 'TO', '溢出标题', '正文',
                'PENDING', 0, 5, FALSE, now(), now())
            """.trimIndent(),
        )
        try {
            assertEquals(1, localPipeline().deliverDueBatch(50))
            val overflowRow = rowByEventId("e3-overflow")
            assertEquals(MessageStatus.PENDING.wire, overflowRow.status, "落库失败按本次失败计进退避链")
            assertTrue(overflowRow.lastError.orEmpty().startsWith("IN_SITE_INSERT_FAILED"))
            assertEquals(1, logCountByEventId("e3-overflow"))
        } finally {
            executeSql("DROP TRIGGER trg_it3_block_notification ON kx_notification")
            executeSql("DROP FUNCTION kx_it3_block_notification_insert()")
        }
        executeSql("DELETE FROM kx_outbox_message WHERE event_id = 'e3-overflow'")
        executeSql("DELETE FROM kx_msg_send_log WHERE event_id = 'e3-overflow'")
        executeSql("DELETE FROM kx_notification WHERE event_type = 'it3.event.todo'")
        executeSql("DELETE FROM kx_outbox_message WHERE event_id LIKE 'e3-todo%'")
    }

    @Test
    fun `附 单条投递作废臂——回写异常隔离不中断组内后继（U6 #1 lambda onFailure）`() {
        templateService.create("it3-tpl-expl", "in-site", "作废 {{businessKey}}", "作废正文 {{businessKey}}")
        templateService.publish("it3-tpl-expl")
        createAndEnable(
            "it3-expl",
            "作废规则",
            "it3.event.expl",
            null,
            "it3-tpl-expl",
            recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
        )
        publishEvent("e3-expl", "it3.event.expl")
        assertEquals(1, matcher.matchDueBatch())
        // 回写恒抛仓——deliverOne 于组任务内抛出 → runCatching onFailure 隔离（扫描线程不外传），
        // 行滞留 SENDING 待悬挂回收（U6 #1：后继不中断、无重复外发窗口凭空放大）
        val explodingRepo =
            object : OutboxMessageRepository() {
                override fun markSent(
                    id: Long,
                    leaseValue: OffsetDateTime,
                    sentAt: OffsetDateTime,
                ): Int = error("回写异常注入")
            }
        val explodingPipeline =
            DeliveryPipelineService(
                explodingRepo,
                sendLogRepository,
                deadLetterRepository,
                channelDirectory,
                registrar,
                transactions,
                MessageClock(Clock.systemUTC()),
                MessageProperties(heartbeatSliceSeconds = 1),
            )
        assertEquals(1, explodingPipeline.deliverDueBatch(50), "组任务吞单条异常——批次计数不塌")
        val row = rowByEventId("e3-expl")
        assertEquals(MessageStatus.SENDING.wire, row.status, "回写异常作废——行滞留 SENDING 待悬挂回收")
        assertEquals(0, logCountByEventId("e3-expl"), "作废尝试零日志")
        explodingPipeline.shutdown()
        // 收尾：悬挂回收置回 + 清场（后继用例认领面隔离；JVM 时钟锚定同②③）
        executeSql("UPDATE kx_outbox_message SET sending_since = '${jvmTimestamp(-360)}' WHERE id = ${row.id}")
        assertEquals(1, pipeline.recoverHanging(100))
        executeSql("DELETE FROM kx_outbox_message WHERE event_id = 'e3-expl'")
    }

    @Test
    fun `附 无码失败——error 兜底臂 DEAD 推进 failReason=DEAD 退避臂 lastError null`() {
        templateService.create("it3-tpl-nullerr", "nullerr-ch", "无码 {{businessKey}}", "无码正文 {{businessKey}}")
        templateService.publish("it3-tpl-nullerr")
        // max_retry=1（首败即 DEAD——elvis 两个消费点一次走全）
        executeSql(
            """
            INSERT INTO kx_msg_channel (tenant_id, channel_key, source, name, rate_limit_per_min, retry_max,
                send_timeout_sec, status, health_status, version_no, create_by, create_time, update_by, update_time)
            VALUES ('DEFAULT', 'nullerr-ch', 'CORE', '无码渠道', 0, 1, 60, 'ENABLED', 'UNKNOWN', 1, 'it3', now(), 'it3', now())
            ON CONFLICT (channel_key) DO NOTHING
            """.trimIndent(),
        )
        channelDirectory.evict()
        createAndEnable(
            "it3-nullerr",
            "无码规则",
            "it3.event.nullerr",
            null,
            "it3-tpl-nullerr",
            channelKey = "nullerr-ch",
            recipient = RecipientRuleDef.FixedUsers(listOf("alice")),
        )
        publishEvent("e3-nullerr", "it3.event.nullerr")
        assertEquals(1, matcher.matchDueBatch())
        assertEquals(1, localPipeline().deliverDueBatch(50))
        val row = rowByEventId("e3-nullerr")
        assertEquals(MessageStatus.DEAD.wire, row.status, "无码失败超限 DEAD")
        assertEquals(null, row.lastError, "error null → lastError null（retention 字段直传）")
        val letter = transactions.readOnly { deadLetterRepository.findByMessageId(row.id) } ?: fail("死信行缺失")
        assertEquals("DEAD", letter.failReason, "elvis 兜底臂：error null → 死信原因字面量 DEAD")
        executeSql("DELETE FROM kx_msg_dead_letter WHERE event_id = 'e3-nullerr'")
        executeSql("DELETE FROM kx_outbox_message WHERE event_id = 'e3-nullerr'")
        executeSql("DELETE FROM kx_msg_send_log WHERE event_id = 'e3-nullerr'")
        executeSql("UPDATE kx_msg_channel SET retry_max = 5 WHERE channel_key = 'nullerr-ch'")
    }

    // ------------------------------------------------------------------ fixtures

    /** 本地投递器（独立令牌桶/执行器——限速与死信用例与共享桶状态解耦；事务/仓面同源真库） */
    private fun localPipeline(): DeliveryPipelineService =
        DeliveryPipelineService(
            messageRepository,
            sendLogRepository,
            deadLetterRepository,
            channelDirectory,
            registrar,
            transactions,
            MessageClock(Clock.systemUTC()),
            MessageProperties(heartbeatSliceSeconds = 1),
        )

    private fun createAndEnable(
        ruleKey: String,
        name: String,
        eventType: String,
        scopeFormKey: String?,
        templateKey: String,
        channelKey: String = "in-site",
        recipient: RecipientRuleDef = RecipientRuleDef.Initiator,
        sendMode: SendMode = SendMode.IMMEDIATE,
        mergeWindowSec: Int? = null,
    ) {
        ruleService.create(
            RuleCreateCommand(
                ruleKey = ruleKey,
                name = name,
                eventType = eventType,
                scopeFormKey = scopeFormKey,
                conditionScript = null,
                channelKey = channelKey,
                templateKey = templateKey,
                recipientRules = listOf(recipient),
                ccRules = null,
                sendMode = sendMode,
                mergeWindowSec = mergeWindowSec,
            ),
        )
        ruleService.publish(ruleKey)
        ruleService.enable(ruleKey)
    }

    private fun publishEvent(
        eventId: String,
        eventType: String,
    ) {
        transaction {
            publisher.publish(
                KEvent(
                    eventId = eventId,
                    eventType = eventType,
                    occurredAt = KxInstant.fromEpochMilliseconds(System.currentTimeMillis()),
                    scope = KEventScope(businessKey = "BK-$eventId"),
                ),
            )
        }
    }

    private fun rowsLike(eventPrefix: String): List<OutboxMessageRow> =
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                st
                    .executeQuery(
                        "SELECT id FROM kx_outbox_message WHERE event_id LIKE '$eventPrefix%' ORDER BY id",
                    ).use { rs ->
                        val ids = mutableListOf<Long>()
                        while (rs.next()) ids.add(rs.getLong(1))
                        ids.mapNotNull { transactions.readOnly { messageRepository.findById(it) } }
                    }
            }
        }

    private fun rowByEventId(eventId: String): OutboxMessageRow = rowsLike(eventId).singleOrNull() ?: fail("消息行缺失：$eventId")

    private fun rowById(id: Long): OutboxMessageRow = transactions.readOnly { messageRepository.findById(id) } ?: fail("消息行缺失：$id")

    private fun countNotifications(eventType: String): Int =
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery("SELECT count(*) FROM kx_notification WHERE event_type = '$eventType'").use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    private fun successLogCount(): Int =
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery("SELECT count(*) FROM kx_msg_send_log WHERE result = 'SUCCESS'").use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    private fun logCountLike(eventPrefix: String): Int =
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery("SELECT count(*) FROM kx_msg_send_log WHERE event_id LIKE '$eventPrefix%'").use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    private fun logCountByEventId(eventId: String): Int =
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery("SELECT count(*) FROM kx_msg_send_log WHERE event_id = '$eventId'").use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    private fun deadLetterCountByEventId(eventId: String): Int =
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery("SELECT count(*) FROM kx_msg_dead_letter WHERE event_id = '$eventId'").use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    private fun executeSql(sql: String) {
        dataSource.connection.use { conn -> conn.createStatement().use { st -> st.execute(sql) } }
    }

    /**
     * 夹具 SQL 时刻字面量（JVM 时钟锚定 UTC，secondsFromNow 可负）。认领谓词（next_attempt_at <= now）
     * 与悬挂回收截止（sending_since < now-5min）均以 JVM MessageClock 判定——夹具 raw SQL 推进时刻若取
     * PG now() 即引入 PG（podman VM）↔ JVM（主机）双钟相位差〔实测 VM 可领先秒级〕，1s 级回拨在窗界附近
     * 翻转认领结果（N3 ⑤⑥⑦ 墙钟相位 flake 根因）；同源取值后行为与相位彻底解耦。
     */
    private fun jvmTimestamp(secondsFromNow: Long): String = Instant.now().plusSeconds(secondsFromNow).toString()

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
