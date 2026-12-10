package dev.yidafu.kortex.message.delivery

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.message.api.ChannelHealth
import dev.yidafu.kortex.message.api.MessageChannelAdapter
import dev.yidafu.kortex.message.api.OutboundMessage
import dev.yidafu.kortex.message.api.Recipient
import dev.yidafu.kortex.message.api.SendResult
import dev.yidafu.kortex.message.api.model.MessageChannel
import dev.yidafu.kortex.message.api.model.MessageChannelUpsert
import dev.yidafu.kortex.message.api.model.MessageTemplateUpsert
import dev.yidafu.kortex.message.api.model.TestSendRequest
import dev.yidafu.kortex.message.channel.core.ChannelAdminService
import dev.yidafu.kortex.message.channel.core.ChannelDirectory
import dev.yidafu.kortex.message.channel.domain.repository.MsgChannelRepository
import dev.yidafu.kortex.message.channel.domain.repository.MsgHealthLogRepository
import dev.yidafu.kortex.message.channel.web.MessageChannelController
import dev.yidafu.kortex.message.core.InSiteChannelAdapter
import dev.yidafu.kortex.message.delivery.core.DeadLetterService
import dev.yidafu.kortex.message.delivery.core.DeliveryModels
import dev.yidafu.kortex.message.delivery.core.DeliveryPipelineService
import dev.yidafu.kortex.message.delivery.core.MergeWindowService
import dev.yidafu.kortex.message.delivery.core.MessageAuditService
import dev.yidafu.kortex.message.delivery.core.MessageStatsService
import dev.yidafu.kortex.message.delivery.core.ParticipantScope
import dev.yidafu.kortex.message.delivery.domain.repository.AuditQuery
import dev.yidafu.kortex.message.delivery.domain.repository.DeadLetterRepository
import dev.yidafu.kortex.message.delivery.domain.repository.OutboxMessageRepository
import dev.yidafu.kortex.message.delivery.domain.repository.SendLogRepository
import dev.yidafu.kortex.message.delivery.domain.table.HandleStatus
import dev.yidafu.kortex.message.delivery.web.DeadLetterController
import dev.yidafu.kortex.message.delivery.web.MessageAuditController
import dev.yidafu.kortex.message.delivery.web.MessageStatsController
import dev.yidafu.kortex.message.delivery.web.mapper.messageStatusOrNull
import dev.yidafu.kortex.message.infra.MessageProperties
import dev.yidafu.kortex.message.infra.MessageRegistrar
import dev.yidafu.kortex.message.infra.MessageRetentionScheduler
import dev.yidafu.kortex.message.infra.MessageTransactions
import dev.yidafu.kortex.message.infra.ScriptExpressionEvaluator
import dev.yidafu.kortex.message.notification.domain.repository.NotificationRepository
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.outbox.core.OutboxMatcher
import dev.yidafu.kortex.message.outbox.core.OutboxPublisherImpl
import dev.yidafu.kortex.message.outbox.domain.repository.OutboxEventRepository
import dev.yidafu.kortex.message.rule.core.ActiveRuleCache
import dev.yidafu.kortex.message.rule.core.RecipientResolver
import dev.yidafu.kortex.message.rule.core.RuleMatcher
import dev.yidafu.kortex.message.rule.core.RuleService
import dev.yidafu.kortex.message.rule.domain.repository.MsgRuleRepository
import dev.yidafu.kortex.message.template.core.TemplateService
import dev.yidafu.kortex.message.template.domain.repository.MsgTemplateRepository
import dev.yidafu.kortex.message.template.web.MessageTemplateController
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.sql.Connection
import java.time.Clock
import java.time.OffsetDateTime
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
 * N4 管理端 + 留存 IT（N4 六条逐项断言）：
 * ① 审计三段串联四键检索 + 详情六步口径逐段数据正确（含站内信回执反查、事件行清理后归因 null）
 *   + participantScope 三态（DENIED 40302 守卫——归栏随 D24 占位面）；
 * ② 死信导出 CSV（UTF-8 BOM + 上限 10000 行如实截断 + CSV 转义）；
 * ③ 渠道配置字段级合并（null 保持既有 / CAS 409 / send_timeout_sec < 300s 硬约束 422）+ 健康检查
 *   留痕行 + health_status OK 迁移 + 健康记录分页 + usage 反查 + 40405 双缺；
 * ④ stats summary 11 字段口径（successRate24h null 态 / sentTodayByChannel / deadUnhandled / mergedLast24h）；
 * ⑤ 留存清理批次边界：窗内行保留 / 窗外行清除 / 审计三段同批（断链防护）+ 死信已处理行同批 +
 *   在途消息与 UNHANDLED 死信不清+ 分批循环；
 * ⑥ test-send 直投（渲染宽松 + 幂等锚旁路 + 渠道缺位 errorCode 诊断）。
 *
 * 建表 + 种子 = 迁移真身（V3 + V11 + V22 + V23）；管理面控制器直调（web 薄层映射 + CSV 渲染在测）。
 */
@SpringBootTest(classes = [N4AdminRetentionIT.Cfg::class])
class N4AdminRetentionIT {
    companion object {
        /** SENT wire 常量（断言面——域内值域权威 = MessageStatus enum，本常量仅断言用） */
        private const val SENT = "SENT"

        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        init {
            pg.start()
        }
    }

    /** 恒不健康适配器（health_status FAULT 迁移臂——探活失败留痕面） */
    class UnhealthyChannel : MessageChannelAdapter {
        override val channelKey: String = "unhealthy-ch"
        override val configSchema = null

        override fun send(
            message: OutboundMessage,
            recipient: Recipient,
        ): SendResult =
            SendResult
                .failure("UNHEALTHY", "注入")

        override fun healthCheck(): ChannelHealth = ChannelHealth(healthy = false, detail = "注入不健康")
    }

    /** 无配置行裸适配器（注册表投影缺省行臂——in-site 种子行外的注册资产形态） */
    class BareChannel : MessageChannelAdapter {
        override val channelKey: String = "bare-ch"
        override val configSchema = null

        override fun send(
            message: OutboundMessage,
            recipient: Recipient,
        ): SendResult =
            SendResult
                .success()

        override fun healthCheck(): ChannelHealth = ChannelHealth(healthy = true, detail = "bare")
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
        MsgHealthLogRepository::class,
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
        OutboxMessageRepository::class,
        DeadLetterRepository::class,
        SendLogRepository::class,
        NotificationRepository::class,
        MergeWindowService::class,
        DeliveryPipelineService::class,
        MessageRegistrar::class,
        InSiteChannelAdapter::class,
        BareChannel::class,
        UnhealthyChannel::class,
        DeadLetterService::class,
        MessageAuditService::class,
        MessageStatsService::class,
        ChannelAdminService::class,
        MessageRetentionScheduler::class,
        MessageAuditController::class,
        DeadLetterController::class,
        MessageStatsController::class,
        MessageChannelController::class,
        MessageTemplateController::class,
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
        fun messageProperties(): MessageProperties = MessageProperties(retentionOnlineMonths = 12, retentionBatchSize = 2)

        @Bean
        fun pluginStateSource(): PluginStateSource = PluginStateSource { true }

        @Bean
        fun auditRecorder(): AuditRecorder = NoOpAuditRecorder

        @Bean
        fun meterRegistry(): SimpleMeterRegistry = SimpleMeterRegistry()

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { applyAll() }
    }

    /** 建表 + 种子 = 迁移真身（V3/V11 单次 + V22/V23 幂等——N3 同款序） */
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
                val sql =
                    SchemaBoot::class.java.classLoader
                        .getResource(file)!!
                        .readText()
                ds.connection.use { conn: Connection -> conn.createStatement().use { stmt -> stmt.execute(sql) } }
            }
        }
    }

    @Autowired
    private lateinit var dataSource: DataSource

    @Autowired
    private lateinit var transactions: MessageTransactions

    @Autowired
    private lateinit var deadLetterService: DeadLetterService

    @Autowired
    private lateinit var deadLetterRepository: DeadLetterRepository

    @Autowired
    private lateinit var auditService: MessageAuditService

    @Autowired
    private lateinit var auditController: MessageAuditController

    @Autowired
    private lateinit var deadLetterController: DeadLetterController

    @Autowired
    private lateinit var statsController: MessageStatsController

    @Autowired
    private lateinit var channelController: MessageChannelController

    @Autowired
    private lateinit var channelAdminService: ChannelAdminService

    @Autowired
    private lateinit var registrar: MessageRegistrar

    @Autowired
    private lateinit var templateController: MessageTemplateController

    @Autowired
    private lateinit var retentionScheduler: MessageRetentionScheduler

    @Autowired
    private lateinit var messageRepository: OutboxMessageRepository

    @Autowired
    private lateinit var sendLogRepository: SendLogRepository

    @Autowired
    private lateinit var notificationRepository: NotificationRepository

    @Autowired
    private lateinit var outboxEventRepository: OutboxEventRepository

    // ------------------------------------------------------------------ ① 审计三段 + participantScope

    @Test
    fun `① 审计三段串联——四键检索 详情事件段+尝试链升序+回执反查 事件行清理归因 null`() {
        // 端到端 seed：事件 → 消息（SENT）→ 尝试链两条（FAIL+SUCCESS）→ 站内信回执（READ）
        executeSql(
            """
            INSERT INTO kx_outbox_event (tenant_id, event_id, event_type, occurred_at, actor_snapshot, payload,
                trace_id, business_key, form_key, status, match_result, match_retry_count, create_time)
            VALUES ('DEFAULT', 'e4-audit-evt', 'workorder.overdue', now(), 'alice', '{}'::jsonb,
                'trace-4a', 'BK-AUDIT', 'wo_alarm', 'MATCHED', 'it4-audit:1', 0, now())
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_outbox_message (tenant_id, unique_id, event_id, business_key, trace_id, rule_key, rule_version,
                template_key, template_version, channel_key, recipient_id, recipient_name, recipient_type, title, body,
                status, retry_count, max_retry, manual_resent, sent_at, create_time, update_time)
            VALUES ('DEFAULT', 'e4-audit-uid', 'e4-audit-evt', 'BK-AUDIT', 'trace-4a', 'it4-audit', 1,
                'tpl-wo-overdue', 1, 'in-site', 'alice', '名-alice', 'TO', '超期标题', '超期正文',
                'SENT', 1, 5, FALSE, now(), now(), now())
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_msg_send_log (tenant_id, unique_id, message_id, event_id, business_key, trace_id, rule_key,
                template_key, channel_key, recipient_id, attempt_no, result, error_code, error_message, sent_at, create_time)
            SELECT 'DEFAULT', 'e4-audit-uid', m.id, 'e4-audit-evt', 'BK-AUDIT', 'trace-4a', 'it4-audit',
                'tpl-wo-overdue', 'in-site', 'alice', 1, 'FAIL', 'FAKE_DOWN', '第一败', now(), now()
            FROM kx_outbox_message m WHERE m.unique_id = 'e4-audit-uid'
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_msg_send_log (tenant_id, unique_id, message_id, event_id, business_key, trace_id, rule_key,
                template_key, channel_key, recipient_id, attempt_no, result, sent_at, create_time)
            SELECT 'DEFAULT', 'e4-audit-uid', m.id, 'e4-audit-evt', 'BK-AUDIT', 'trace-4a', 'it4-audit',
                'tpl-wo-overdue', 'in-site', 'alice', 2, 'SUCCESS', now(), now()
            FROM kx_outbox_message m WHERE m.unique_id = 'e4-audit-uid'
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_notification (tenant_id, recipient_id, title, content, event_type, business_key, target_type,
                idempotent_id, read_status, read_at, create_time)
            VALUES ('DEFAULT', 'alice', '超期标题', '超期正文', 'workorder.overdue', 'BK-AUDIT', 'DETAIL',
                'e4-audit-uid', 'READ', now(), now())
            """.trimIndent(),
        )
        // 第二行：SENDING 在途形态（sending_since/next_attempt_at/last_error 非空 + 无回执——wire 可空臂补齐）
        executeSql(
            """
            INSERT INTO kx_outbox_message (tenant_id, unique_id, event_id, business_key, trace_id, rule_key, rule_version,
                template_key, template_version, channel_key, recipient_id, recipient_name, recipient_type, title, body,
                status, retry_count, max_retry, manual_resent, sending_since, next_attempt_at, last_error, create_time, update_time)
            VALUES ('DEFAULT', 'e4-audit-uid-2', 'e4-audit-evt', 'BK-AUDIT', NULL, 'it4-audit', 1,
                'tpl-wo-overdue', 1, 'in-site', 'bob', NULL, 'TO', '在途标题', '在途正文',
                'SENDING', 1, 5, FALSE, now(), now(), 'FAKE_DOWN: 注入', now(), now())
            """.trimIndent(),
        )

        // 参与关系自证：alice 收件 → RECEIVED_ONLY 可见；carol 无关系 → DENIED 40302（归栏随 D24 占位守卫）

        ActorContext.set(ActorSnapshot(username = "alice"))

        try {
            val (rows, total) = auditService.page(AuditQuery(businessKey = "BK-AUDIT", page = 1, size = 20))
            assertEquals(2L, total, "BK-AUDIT 域两行（SENT + SENDING）")
            val view = rows.single { it.message.uniqueId == "e4-audit-uid" }
            assertEquals("workorder.overdue", view.eventType, "冗余事件维度")
            assertEquals("alice", view.actorUsername)
            assertEquals(SENT, view.message.status)
        } finally {
            ActorContext.clear()
        }
        ActorContext.set(ActorSnapshot(username = "carol"))
        try {
            assertErrorCode(40302) { auditService.page(AuditQuery(businessKey = "BK-AUDIT", page = 1, size = 20)) }
        } finally {
            ActorContext.clear()
        }

        // 无身份 DENIED（actor() SYSTEM 回落臂——参与反查落空即拒）
        assertErrorCode(40302) { auditService.page(AuditQuery(businessKey = "BK-AUDIT", page = 1, size = 20)) }

        // participantScope 三态（纯函数面——发起臂随 D24 接线，一期恒 false 占位）
        assertEquals(ParticipantScope.FULL, auditService.participantScope(businessKey = null, initiator = false, received = false))
        assertEquals(ParticipantScope.FULL, auditService.participantScope("BK", initiator = true, received = false))
        assertEquals(ParticipantScope.RECEIVED_ONLY, auditService.participantScope("BK", initiator = false, received = true))
        assertEquals(ParticipantScope.DENIED, auditService.participantScope("BK", initiator = false, received = false))

        // 详情六步口径：消息段 + 事件段 + 尝试链升序 + 站内信回执反查（web 薄层映射在测）
        val messageId = queryLong("SELECT id FROM kx_outbox_message WHERE unique_id = 'e4-audit-uid'")
        ActorContext.set(ActorSnapshot(username = "alice"))
        val detail = auditController.getMessageAuditDetail(messageId).body!!
        ActorContext.clear()
        assertEquals("超期正文", detail.message.body, "内容快照（详情面携带 body）")
        assertEquals("workorder.overdue", detail.event!!.eventType, "事件段")
        assertEquals(listOf(1, 2), detail.attempts.map { it.attemptNo }, "尝试链升序")
        assertEquals("FAIL", detail.attempts[0].result.value)
        assertEquals("SUCCESS", detail.attempts[1].result.value)
        assertEquals("READ", detail.readStatus, "站内信回执反查（idempotent_id = unique_id）")
        assertTrue(detail.readAt != null)

        // web 薄层：四键检索 status 筛选 + ruleKey 维度（wire 投影面；businessKey 限定查询需操作人身份）
        ActorContext.set(ActorSnapshot(username = "alice"))
        try {
            val pageWire =
                auditController.listMessageAudit(
                    1,
                    20,
                    businessKey = "BK-AUDIT",
                    recipientId = null,
                    ruleKey = "it4-audit",
                    channelKey = "in-site",
                    status = null,
                    createdFrom = null,
                    createdTo = null,
                )
            assertEquals(2L, pageWire.body!!.total, "BK-AUDIT 两行（SENT + SENDING）")
            assertEquals(
                0L,
                auditController
                    .listMessageAudit(
                        1,
                        20,
                        businessKey = "BK-AUDIT",
                        recipientId = null,
                        ruleKey = null,
                        channelKey = null,
                        status = "DEAD",
                        createdFrom = null,
                        createdTo = null,
                    ).body!!
                    .total,
                "status 筛选互斥（SENT/SENDING 行域）",
            )
        } finally {
            ActorContext.clear()
        }
        // 聚合视角（businessKey 缺省——一期恒全量占位，无身份亦可达）
        val sentOnlyWire =
            auditController.listMessageAudit(
                1,
                20,
                businessKey = null,
                recipientId = "alice",
                ruleKey = null,
                channelKey = null,
                status = "SENT",
                createdFrom = null,
                createdTo = null,
            )
        assertTrue(sentOnlyWire.body!!.items.any { it.uniqueId == "e4-audit-uid" }, "聚合视角含目标行（seed 泄漏容忍——status/recipientId 筛选面）")
        assertEquals(
            0L,
            auditController
                .listMessageAudit(
                    1,
                    20,
                    businessKey = null,
                    recipientId = "ghost",
                    ruleKey = null,
                    channelKey = null,
                    status = "DEAD",
                    createdFrom = null,
                    createdTo = null,
                ).body!!
                .total,
        )
        assertEquals(null, messageStatusOrNull("BOGUS"), "非法 status 宽容不过滤")

        // createdFrom/createdTo 窗口筛选（wire Instant 换轨面）+ 40408 详情缺位 + SYSTEM actor 聚合臂
        val nowKx = Instant.fromEpochMilliseconds(System.currentTimeMillis())
        val windowed =
            auditController.listMessageAudit(
                1,
                20,
                businessKey = null,
                recipientId = "alice",
                ruleKey = null,
                channelKey = null,
                status = "SENT",
                createdFrom = nowKx.minus(Duration.parse("PT1H")),
                createdTo = nowKx.plus(Duration.parse("PT1H")),
            )
        assertTrue(
            windowed.body!!.total >= 1 && windowed.body!!.items.any { it.uniqueId == "e4-audit-uid" },
            "窗内命中（seed 泄漏容忍——同窗内含目标行）",
        )
        assertEquals(
            0L,
            auditController
                .listMessageAudit(
                    1,
                    20,
                    businessKey = null,
                    recipientId = "alice",
                    ruleKey = null,
                    channelKey = null,
                    status = "SENT",
                    createdFrom = nowKx.minus(Duration.parse("PT2H")),
                    createdTo = nowKx.minus(Duration.parse("PT1H")),
                ).body!!
                .total,
            "窗外零命中",
        )
        assertErrorCode(40408) { auditService.detail(999_999_999L) }
        val aggregate = auditService.page(AuditQuery(recipientId = "alice", status = messageStatusOrNull("SENT"), page = 1, size = 20))
        assertTrue(
            aggregate.second >= 1 && aggregate.first.any { it.message.uniqueId == "e4-audit-uid" },
            "聚合视角无身份（SYSTEM actor 臂——businessKey 缺省不涉参与自证；seed 泄漏容忍）",
        )

        // 事件行清理后归因 null（留存先行 / 漂移——审计链不断）
        executeSql("DELETE FROM kx_outbox_event WHERE event_id = 'e4-audit-evt'")
        val afterPurge = auditService.detail(messageId)
        assertNull(afterPurge.event, "事件段 null")
        ActorContext.set(ActorSnapshot(username = "alice"))
        val purgedView =
            try {
                auditService
                    .page(AuditQuery(businessKey = "BK-AUDIT", page = 1, size = 20))
                    .first
                    .single { it.message.uniqueId == "e4-audit-uid" }
            } finally {
                ActorContext.clear()
            }
        assertNull(purgedView.eventType, "事件行清理后归因 null")
        assertNull(purgedView.eventOccurredAt)

        // 在途行详情（receipt null 臂 + sending_since/next_attempt_at/last_error 非空 wire 臂 + controller 薄层）
        val sendingId = queryLong("SELECT id FROM kx_outbox_message WHERE unique_id = 'e4-audit-uid-2'")
        val sendingDetail = auditController.getMessageAuditDetail(sendingId).body!!
        assertNull(sendingDetail.readStatus, "无回执臂（唯一键无对应通知行——readStatus 反查 null）")
        assertTrue(sendingDetail.message.sendingSince != null, "租约时刻投影")
        assertTrue(sendingDetail.message.nextAttemptAt != null, "调度时刻投影")
        assertEquals("FAKE_DOWN: 注入", sendingDetail.message.lastError)
        assertEquals(0, sendingDetail.attempts.size, "在途行零尝试链")
        executeSql("DELETE FROM kx_outbox_message WHERE unique_id = 'e4-audit-uid-2'")
    }

    // ------------------------------------------------------------------ ② 死信导出 CSV

    @Test
    fun `② 死信导出 CSV——UTF-8 BOM 表头 10000 行如实截断 CSV 转义`() {
        // 批量 seed 10005 行 UNHANDLED（generate_series——含逗号/引号字段验证转义）
        executeSql(
            """
            INSERT INTO kx_outbox_message (tenant_id, unique_id, event_id, business_key, trace_id, rule_key, rule_version,
                template_key, template_version, channel_key, recipient_id, recipient_name, recipient_type, title, body,
                status, retry_count, max_retry, manual_resent, create_time, update_time)
            SELECT 'DEFAULT', 'e4-csv-uid-' || g, 'e4-csv-evt-' || g, NULL, NULL, 'it4-csv', 1,
                'tpl', 1, 'in-site', 'dave', NULL, 'TO', '死信标题', '死信正文',
                'DEAD', 5, 5, FALSE, now(), now()
            FROM generate_series(1, 10005) g
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_msg_dead_letter (tenant_id, message_id, unique_id, event_id, business_key, rule_key,
                channel_key, recipient_id, title, fail_reason, retry_count, dead_at, handle_status, create_time)
            SELECT 'DEFAULT', m.id, m.unique_id, m.event_id, NULL, m.rule_key, m.channel_key, m.recipient_id,
                '含,逗号,"引号" 标题', 'FAKE_DOWN: 注入', 5, now(), 'UNHANDLED', now()
            FROM kx_outbox_message m WHERE m.unique_id LIKE 'e4-csv-uid-%'
            """.trimIndent(),
        )

        val csv = deadLetterController.exportDeadLetters(null).body!!
        assertTrue(csv.startsWith("\uFEFF"), "UTF-8 BOM Excel 兼容")
        val lines = csv.removePrefix("\uFEFF").trim().split("\n")
        assertEquals(1 + DeliveryModels.EXPORT_LIMIT, lines.size, "行上限 10000 如实截断（10005 行 seed）")
        assertTrue(lines.first().startsWith("id,messageId,uniqueId"), "CSV 表头")
        val escapedRow = lines.first { it.contains("含") }
        assertTrue(escapedRow.contains("\"含,逗号,\"\"引号\"\" 标题\""), "逗号/引号字段双引号转义")
        // 常量自身对照恒真（原写法 EXPORT_LIMIT == EXPORT_LIMIT 永不失败）——改钉字面量：
        // 常量漂移（例如误改 5000/100000）即红；上方 1 + EXPORT_LIMIT == 行数 的截断断言独立成立。
        assertEquals(10_000, DeliveryModels.EXPORT_LIMIT, "导出上限 = 契约既定口径")
        // handleStatus 筛选面：CSV seed 域（UNHANDLED）内 RESENT 零命中
        assertTrue(
            deadLetterService
                .exportRows(HandleStatus.RESENT)
                .none { it.uniqueId.startsWith("e4-csv") },
            "RESENT 筛选零命中 CSV seed 域",
        )
        assertFalse(
            deadLetterController.exportDeadLetters("RESENT").body!!.contains("e4-csv"),
            "controller RESENT 筛选零命中",
        )
        assertTrue(deadLetterController.exportDeadLetters("BOGUS").body!!.startsWith("\uFEFF"), "非法值宽容不过滤（全量导出）")
        // 无特殊字符行（csvEscape 直通臂——转义触发集外的字段原样输出）
        executeSql(
            """
            INSERT INTO kx_outbox_message (tenant_id, unique_id, event_id, business_key, trace_id, rule_key, rule_version,
                template_key, template_version, channel_key, recipient_id, recipient_name, recipient_type, title, body,
                status, retry_count, max_retry, manual_resent, create_time, update_time)
            VALUES ('DEFAULT', 'e4-csv-plain-uid', 'e4-csv-plain-evt', NULL, NULL, 'it4-csv', 1,
                'tpl', 1, 'in-site', 'dave', NULL, 'TO', '普通标题', '普通正文',
                'DEAD', 5, 5, FALSE, now(), now())
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_msg_dead_letter (tenant_id, message_id, unique_id, event_id, business_key, rule_key,
                channel_key, recipient_id, title, fail_reason, retry_count, dead_at, handle_status, create_time)
            SELECT 'DEFAULT', m.id, m.unique_id, m.event_id, NULL, m.rule_key, m.channel_key, m.recipient_id,
                m.title, 'PLAIN', 5, now(), 'UNHANDLED', now()
            FROM kx_outbox_message m WHERE m.unique_id = 'e4-csv-plain-uid'
            """.trimIndent(),
        )
        val plainLine =
            deadLetterController
                .exportDeadLetters("UNHANDLED")
                .body!!
                .lines()
                .first { it.contains("普通标题") }
        assertTrue(plainLine.contains("普通标题,PLAIN"), "无特殊字符字段直通（未包裹引号——title 后随 fail_reason 原样逗号分隔）")
        assertFalse(plainLine.contains("\"普通标题\""), "直通字段无双引号包裹")

        // RESENT 行（handledBy/handleTime 非空 + business 非空——wire 可空臂对侧补齐）
        executeSql(
            """
            INSERT INTO kx_outbox_message (tenant_id, unique_id, event_id, business_key, trace_id, rule_key, rule_version,
                template_key, template_version, channel_key, recipient_id, recipient_name, recipient_type, title, body,
                status, retry_count, max_retry, manual_resent, create_time, update_time)
            VALUES ('DEFAULT', 'e4-csv-resent-uid', 'e4-csv-resent-evt', 'BK-CSV', NULL, 'it4-csv', 1,
                'tpl', 1, 'in-site', 'dave', NULL, 'TO', '重发标题', '正文',
                'PENDING', 0, 5, TRUE, now(), now())
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_msg_dead_letter (tenant_id, message_id, unique_id, event_id, business_key, rule_key,
                channel_key, recipient_id, title, fail_reason, retry_count, dead_at, handle_status, handled_by, handle_time, create_time)
            SELECT 'DEFAULT', m.id, m.unique_id, m.event_id, m.business_key, m.rule_key, m.channel_key, m.recipient_id,
                m.title, 'FAKE_DOWN: 注入', 5, now(), 'RESENT', 'admin-it', now(), now()
            FROM kx_outbox_message m WHERE m.unique_id = 'e4-csv-resent-uid'
            """.trimIndent(),
        )
        val resentWire =
            deadLetterController.listDeadLetters(1, 20, handleStatus = "RESENT").body!!.items.first {
                it.uniqueId ==
                    "e4-csv-resent-uid"
            }
        assertEquals("admin-it", resentWire.handledBy, "处理人投影（非空臂）")
        assertTrue(resentWire.handleTime != null, "处理时刻投影（非空臂）")
        // 导出非空臂（RESENT 行 business_key/handledBy/handleTime 全非空——orEmpty/链式可空臂对侧）
        assertTrue(deadLetterController.exportDeadLetters("RESENT").body!!.contains("admin-it"), "导出 RESENT 行（处理人非空直通）")
        executeSql("DELETE FROM kx_msg_dead_letter WHERE unique_id LIKE 'e4-csv-plain%' OR unique_id LIKE 'e4-csv-resent%'")
        executeSql("DELETE FROM kx_outbox_message WHERE unique_id LIKE 'e4-csv-plain%' OR unique_id LIKE 'e4-csv-resent%'")
        // 清理 CSV seed（留存用例边界隔离）
        executeSql("DELETE FROM kx_msg_dead_letter WHERE unique_id LIKE 'e4-csv-uid-%'")
        executeSql("DELETE FROM kx_outbox_message WHERE unique_id LIKE 'e4-csv-uid-%'")
    }

    @Test
    fun `② 死信管理面——分页 wire 投影 丢弃 重复操作 40973 漂移 40407 缺行 40407 无身份 SYSTEM 臂`() {
        // seed：两行死信（引用真实消息行——UNHANDLED）
        executeSql(
            """
            INSERT INTO kx_outbox_message (tenant_id, unique_id, event_id, business_key, trace_id, rule_key, rule_version,
                template_key, template_version, channel_key, recipient_id, recipient_name, recipient_type, title, body,
                status, retry_count, max_retry, manual_resent, create_time, update_time)
            VALUES
              ('DEFAULT', 'e4-mgmt-uid-0', 'e4-mgmt-evt-0', 'BK-MGMT', NULL, 'it4-mgmt', 1, 'tpl', 1, 'in-site', 'alice', NULL, 'TO', '死信甲', '正文', 'DEAD', 5, 5, FALSE, now(), now()),
              ('DEFAULT', 'e4-mgmt-uid-1', 'e4-mgmt-evt-1', 'BK-MGMT', NULL, 'it4-mgmt', 1, 'tpl', 1, 'in-site', 'alice', NULL, 'TO', '死信乙', '正文', 'DEAD', 5, 5, FALSE, now(), now())
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_msg_dead_letter (tenant_id, message_id, unique_id, event_id, business_key, rule_key,
                channel_key, recipient_id, title, fail_reason, retry_count, dead_at, handle_status, create_time)
            SELECT 'DEFAULT', m.id, m.unique_id, m.event_id, m.business_key, m.rule_key, m.channel_key, m.recipient_id,
                m.title, 'FAKE_DOWN: 注入', 5, now(), 'UNHANDLED', now()
            FROM kx_outbox_message m WHERE m.unique_id LIKE 'e4-mgmt-uid-%'
            """.trimIndent(),
        )

        // 第三行：business_key NULL（wire 可空臂）+ 消息 SENT（resend 40973 非 DEAD 前置臂）
        executeSql(
            """
            INSERT INTO kx_outbox_message (tenant_id, unique_id, event_id, business_key, trace_id, rule_key, rule_version,
                template_key, template_version, channel_key, recipient_id, recipient_name, recipient_type, title, body,
                status, retry_count, max_retry, manual_resent, sent_at, create_time, update_time)
            VALUES ('DEFAULT', 'e4-mgmt-uid-2', 'e4-mgmt-evt-2', NULL, NULL, 'it4-mgmt', 1, 'tpl', 1, 'in-site', 'alice', NULL, 'TO', '活体标题', '正文', 'SENT', 0, 5, FALSE, now(), now(), now())
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_msg_dead_letter (tenant_id, message_id, unique_id, event_id, business_key, rule_key,
                channel_key, recipient_id, title, fail_reason, retry_count, dead_at, handle_status, create_time)
            SELECT 'DEFAULT', m.id, m.unique_id, m.event_id, m.business_key, m.rule_key, m.channel_key, m.recipient_id,
                m.title, 'FAKE_DOWN: 注入', 5, now(), 'UNHANDLED', now()
            FROM kx_outbox_message m WHERE m.unique_id = 'e4-mgmt-uid-2'
            """.trimIndent(),
        )

        // 分页 wire 投影（DeadLetterRow.toWire + DeadLetterPage + handleStatus 筛选）
        val page = deadLetterController.listDeadLetters(1, 20, handleStatus = "UNHANDLED").body!!
        val mgmtRows = page.items.filter { it.uniqueId.startsWith("e4-mgmt") }
        assertEquals(3, mgmtRows.size, "UNHANDLED 筛选命中 seed（三行——含活体信）")
        assertTrue(mgmtRows.all { it.failReason.startsWith("FAKE_DOWN") }, "冗余快照投影")
        assertEquals(
            0,
            deadLetterController
                .listDeadLetters(1, 20, handleStatus = "RESENT")
                .body!!
                .items
                .count { it.uniqueId.startsWith("e4-mgmt") },
            "RESENT 值域零命中",
        )
        assertEquals(
            3,
            deadLetterController
                .listDeadLetters(1, 20, handleStatus = null)
                .body!!
                .items
                .count { it.uniqueId.startsWith("e4-mgmt") },
            "无筛选全量",
        )

        // 丢弃（UNHANDLED → DISCARDED；消息行不动）+ 重复操作 40973（scope = uid-0 死信——消息行 DEAD）
        val firstLetter = mgmtRows.first { it.uniqueId == "e4-mgmt-uid-0" }.id
        assertTrue(deadLetterController.discardDeadLetter(firstLetter, null).body!!, "丢弃受理")
        assertErrorCode(40973) { deadLetterService.discard(firstLetter) }
        assertErrorCode(40973) { deadLetterService.resend(firstLetter) }
        val discarded = transactions.readOnly { deadLetterRepository.findById(firstLetter) }!!.handleStatus
        assertEquals("DISCARDED", discarded)
        // 消息行不动（终态 DEAD 保留审计链）
        assertEquals("DEAD", messageStatusRow(queryLong("SELECT id FROM kx_outbox_message WHERE unique_id = 'e4-mgmt-uid-0'")))

        // 漂移守卫：死信引用消息行缺失 → resend 40407（无身份 = SYSTEM actor 臂同测）
        // 人工重发端点面（controller 薄层 wire——resend 返回复位消息行 id）
        val resendLetterId = mgmtRows[1].id
        ActorContext.set(ActorSnapshot(username = "admin-it"))
        val resentMessageId =
            try {
                deadLetterController.resendDeadLetter(resendLetterId, null).body!!
            } finally {
                ActorContext.clear()
            }
        assertTrue(resentMessageId > 0, "重发受理返回消息行 id")

        // 非 DEAD 前置臂（信 UNHANDLED ∧ 消息 SENT → 40973）+ business_key NULL wire 投影
        val sentMessageId = queryLong("SELECT id FROM kx_outbox_message WHERE unique_id = 'e4-mgmt-uid-2'")
        val liveLetter = transactions.readOnly { deadLetterRepository.findByMessageId(sentMessageId) } ?: error("活体信缺失")
        assertNull(transactions.readOnly { deadLetterRepository.findByMessageId(sentMessageId) }!!.businessKey, "business_key NULL 投影")
        assertErrorCode(40973) { deadLetterService.resend(liveLetter.id) }

        // CAS 兜底臂（fake 仓 markResent/markDiscarded 0 行——服务层收口 40973；事务包裹整段回滚复位）
        // resend-CAS 用全新 DEAD 消息 + UNHANDLED 信（liveLetter 信是活体信——前置臂先拦，CAS 臂须过前置）
        executeSql(
            """
            INSERT INTO kx_outbox_message (tenant_id, unique_id, event_id, business_key, trace_id, rule_key, rule_version,
                template_key, template_version, channel_key, recipient_id, recipient_name, recipient_type, title, body,
                status, retry_count, max_retry, manual_resent, create_time, update_time)
            VALUES ('DEFAULT', 'e4-mgmt-uid-3', 'e4-mgmt-evt-3', 'BK-MGMT', NULL, 'it4-mgmt', 1, 'tpl', 1, 'in-site', 'alice', NULL, 'TO', '死信丙', '正文', 'DEAD', 5, 5, FALSE, now(), now())
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_msg_dead_letter (tenant_id, message_id, unique_id, event_id, business_key, rule_key,
                channel_key, recipient_id, title, fail_reason, retry_count, dead_at, handle_status, create_time)
            SELECT 'DEFAULT', m.id, m.unique_id, m.event_id, m.business_key, m.rule_key, m.channel_key, m.recipient_id,
                m.title, 'FAKE_DOWN: 注入', 5, now(), 'UNHANDLED', now()
            FROM kx_outbox_message m WHERE m.unique_id = 'e4-mgmt-uid-3'
            """.trimIndent(),
        )
        val casLetter =
            transactions.readOnly {
                deadLetterRepository.findByMessageId(queryLong("SELECT id FROM kx_outbox_message WHERE unique_id = 'e4-mgmt-uid-3'"))
            } ?: error("CAS 信缺失")
        val fakeRepo =
            object : DeadLetterRepository() {
                override fun markResent(
                    id: Long,
                    handledBy: String,
                    handleTime: OffsetDateTime,
                ): Int = 0

                override fun markDiscarded(
                    id: Long,
                    handledBy: String,
                    handleTime: OffsetDateTime,
                ): Int = 0
            }
        assertErrorCode(40973) {
            transactions.newTx {
                DeadLetterService(
                    fakeRepo,
                    messageRepository,
                    NoOpAuditRecorder,
                    MessageClock(Clock.systemUTC()),
                ).resend(casLetter.id)
            }
        }
        assertErrorCode(40973) {
            transactions.newTx {
                DeadLetterService(
                    fakeRepo,
                    messageRepository,
                    NoOpAuditRecorder,
                    MessageClock(Clock.systemUTC()),
                ).discard(casLetter.id)
            }
        }

        val driftedId = queryLong("SELECT id FROM kx_msg_dead_letter WHERE unique_id = 'e4-mgmt-uid-1'")
        executeSql("DELETE FROM kx_outbox_message WHERE unique_id = 'e4-mgmt-uid-1'")
        assertErrorCode(40407) { deadLetterService.resend(driftedId) }
        assertErrorCode(40407) { deadLetterService.resend(999_999_999L) }
        assertErrorCode(40407) { deadLetterService.discard(999_999_999L) }

        // 清理（留存用例边界隔离）
        executeSql("DELETE FROM kx_msg_dead_letter WHERE unique_id LIKE 'e4-mgmt-uid-%'")
        executeSql("DELETE FROM kx_outbox_message WHERE unique_id LIKE 'e4-mgmt-uid-%'")
    }

    // ------------------------------------------------------------------ ③ 渠道管理面

    @Test
    fun `③ 渠道管理——字段级合并 CAS 409 超时硬约束 422 健康检查留痕 health_status 迁移 usage 反查 40405`() {
        // 字段级合并：name 缺省保持既有，rateLimitPerMin 变更；versionNo CAS 推进
        val before = channelController.getMessageChannel("in-site").body!!
        val updated =
            channelController
                .updateMessageChannel(
                    "in-site",
                    MessageChannelUpsert(
                        versionNo = before.versionNo,
                        name = null,
                        defaultTemplateKey = null,
                        rateLimitPerMin = 30,
                        retryMax = null,
                        sendTimeoutSec = null,
                        status = null,
                    ),
                    null,
                ).body!!
        assertEquals("站内信", updated.name, "null 字段保持既有（字段级合并）")
        assertEquals(30, updated.rateLimitPerMin)
        assertEquals(before.versionNo + 1, updated.versionNo)

        // CAS 冲突（陈旧 versionNo）→ 409
        assertErrorCode(40902) {
            channelController.updateMessageChannel(
                "in-site",
                MessageChannelUpsert(
                    versionNo = before.versionNo,
                    name = "x",
                    defaultTemplateKey = null,
                    rateLimitPerMin = null,
                    retryMax = null,
                    sendTimeoutSec = null,
                    status = null,
                ),
                null,
            )
        }
        // send_timeout_sec ≥ 悬挂回收窗 300s → 422（M-7 硬约束）
        assertErrorCode(42201) {
            channelController.updateMessageChannel(
                "in-site",
                MessageChannelUpsert(
                    versionNo = updated.versionNo,
                    name = null,
                    defaultTemplateKey = null,
                    rateLimitPerMin = null,
                    retryMax = null,
                    sendTimeoutSec = 300,
                    status = null,
                ),
                null,
            )
        }
        // status 值域非法 → 422；versionNo 缺失 → 422
        assertErrorCode(42201) {
            channelAdminService.update("in-site", null, null, null, null, null, "WEIRD", updated.versionNo)
        }
        assertErrorCode(42201) {
            channelAdminService.update("in-site", null, null, null, null, null, null, null)
        }
        // 全字段合并臂（name/defaultTemplateKey/retryMax/sendTimeoutSec/status 非空直传）
        val full =
            channelAdminService.update(
                "in-site",
                "站内信二",
                "tpl-fallback",
                60,
                6,
                120,
                "ENABLED",
                updated.versionNo,
            )
        assertEquals("站内信二", full.name)
        assertEquals(6, full.retryMax)
        assertEquals(120, full.sendTimeoutSec)
        // 恢复缺省（限速/名称/超时——后继用例面隔离）+ status 非空 wire 臂（controller 停用→启用往返）
        val disabled =
            channelController
                .updateMessageChannel(
                    "in-site",
                    MessageChannelUpsert(
                        versionNo = full.versionNo,
                        status = MessageChannelUpsert.Status.DISABLED,
                    ),
                    null,
                ).body!!
        assertEquals(MessageChannel.Status.DISABLED, disabled.status)
        channelController.updateMessageChannel(
            "in-site",
            MessageChannelUpsert(
                versionNo = disabled.versionNo,
                status = MessageChannelUpsert.Status.ENABLED,
            ),
            null,
        )
        channelAdminService.update("in-site", "站内信", "tpl-fallback", 0, 5, 60, "ENABLED", full.versionNo + 2)

        // 健康检查：探活经适配器（in-site 恒 OK）→ 留痕行 + health_status 迁移 OK + last_health_at
        ActorContext.set(ActorSnapshot(username = "admin-it"))
        val health =
            try {
                channelController.checkMessageChannelHealth("in-site", null).body!!
            } finally {
                ActorContext.clear()
            }
        assertTrue(health.healthy)
        assertEquals(
            "OK",
            channelController
                .getMessageChannel("in-site")
                .body!!
                .healthStatus.value,
        )
        val (records, recordTotal) = channelAdminService.healthRecords("in-site", 1, 20)
        assertTrue(recordTotal >= 1)
        assertEquals("admin-it", records.first().checkedBy, "留痕 checked_by = 操作人")
        // 健康记录 wire 分页（ChannelHealthRecordPage 投影面）
        val recordWire = channelController.listChannelHealthRecords("in-site", 1, 20).body!!
        assertTrue(recordWire.total >= 1)
        assertTrue(recordWire.items.first().healthy)

        // 注册表投影缺省行臂（bare-ch 无配置行）——defaultAdapterRow + get 适配器臂 + 健康检查无行臂
        val bare = channelController.getMessageChannel("bare-ch").body!!
        assertEquals(5, bare.retryMax, "缺省行 retry 5")
        assertEquals(MessageChannel.Status.ENABLED, bare.status)
        assertEquals("bare-ch", bare.name, "缺省行 name = channelKey")
        val bareHealth = channelController.checkMessageChannelHealth("bare-ch", null).body!!
        assertTrue(bareHealth.healthy, "裸适配器探活恒真")
        assertEquals(1L, channelAdminService.healthRecords("bare-ch", 1, 20).second, "无配置行健康位更新跳过——留痕行照写")
        // FAULT 迁移臂（不健康适配器探活 → health_status FAULT + 留痕 detail）+ SPI 声明面直证（configSchema 读取面）
        executeSql(
            """
            INSERT INTO kx_msg_channel (tenant_id, channel_key, source, name, rate_limit_per_min, retry_max,
                send_timeout_sec, status, health_status, version_no, create_by, create_time, update_by, update_time)
            VALUES ('DEFAULT', 'unhealthy-ch', 'CORE', '不健康渠道', 0, 5, 60, 'ENABLED', 'UNKNOWN', 1, 'it4', now(), 'it4', now())
            ON CONFLICT (channel_key) DO NOTHING
            """.trimIndent(),
        )
        val unhealthy = channelController.checkMessageChannelHealth("unhealthy-ch", null).body!!
        assertFalse(unhealthy.healthy, "注入不健康探活")
        assertEquals(
            MessageChannel.HealthStatus.FAULT,
            channelController.getMessageChannel("unhealthy-ch").body!!.healthStatus,
            "健康位 FAULT 迁移",
        )
        assertTrue(registrar.adapterFor("in-site")!!.configSchema != null, "站内信空字段集声明在册（能力自动发现数据源）")

        // 渠道列表（注册表 ∪ 配置行投影）+ usage 反查 + 40405 双缺
        val listed = channelController.listMessageChannels().body!!
        assertTrue(listed.any { it.channelKey == "in-site" })
        assertTrue(listed.any { it.channelKey == "bare-ch" }, "注册表投影 ∪ 配置行")
        val usage = channelController.getChannelUsage("in-site").body!!
        assertTrue(usage.ruleCount >= 17, "种子规则引用反查（in-site 渠道）")
        assertTrue(usage.templateCount >= 17, "种子模板归属反查")
        assertErrorCode(40405) { channelController.getChannelUsage("ghost-ch") }
        assertErrorCode(40405) { channelAdminService.get("ghost-ch") }
        assertErrorCode(40405) { channelAdminService.healthCheck("ghost-ch") }
        assertErrorCode(40405) {
            channelController.updateMessageChannel(
                "ghost-ch",
                MessageChannelUpsert(versionNo = 0),
                null,
            )
        }
    }

    // ------------------------------------------------------------------ ④ stats 11 字段

    @Test
    fun `④ stats 摘要——11 字段口径 successRate24h null 态 sentTodayByChannel deadUnhandled mergedLast24h`() {
        // 无尝试期：successRate24h null（如实承载）
        val beforeLogs = queryLong("SELECT count(*) FROM kx_msg_send_log")
        val stats0 = statsController.getMessageStatsSummary().body!!
        if (beforeLogs == 0L) {
            assertNull(stats0.successRate24h, "无尝试 = null")
        } else {
            assertTrue(stats0.successRate24h != null, "既有尝试期非 null（本 IT 真链投递共存）")
        }

        // 定值 seed：3 次尝试（2 SUCCESS / 1 FAIL，今日）+ 1 UNHANDLED 死信 + 1 合并行
        executeSql(
            """
            INSERT INTO kx_outbox_message (tenant_id, unique_id, event_id, business_key, trace_id, rule_key, rule_version,
                template_key, template_version, channel_key, recipient_id, recipient_name, recipient_type, title, body,
                status, retry_count, max_retry, manual_resent, sent_at, create_time, update_time)
            VALUES ('DEFAULT', 'e4-stat-merge', 'e4-stat-evt', 'BK-STAT', NULL, 'it4-stat', 1,
                'tpl', 1, 'in-site', 'alice', NULL, 'TO', '合并标题', '正文',
                'SENT', 0, 5, FALSE, now(), now(), now())
            """.trimIndent(),
        )
        executeSql(
            "UPDATE kx_outbox_message SET merge_group_key = 'e4-stat-merge-key', merged_events = '[{\"eventId\":\"e1\",\"occurredAt\":\"2026-11-18T08:00:00Z\",\"summary\":\"主\"}]'::jsonb WHERE unique_id = 'e4-stat-merge'",
        )
        executeSql(
            """
            INSERT INTO kx_msg_send_log (tenant_id, unique_id, message_id, event_id, business_key, trace_id, rule_key,
                template_key, channel_key, recipient_id, attempt_no, result, sent_at, create_time)
            SELECT 'DEFAULT', 'e4-stat-uid-' || g, m.id, 'e4-stat-evt', 'BK-STAT', NULL, 'it4-stat',
                'tpl', 'in-site', 'alice', g, CASE WHEN g <= 2 THEN 'SUCCESS' ELSE 'FAIL' END, now(), now()
            FROM kx_outbox_message m CROSS JOIN generate_series(1, 3) g WHERE m.unique_id = 'e4-stat-merge'
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_msg_dead_letter (tenant_id, message_id, unique_id, event_id, business_key, rule_key,
                channel_key, recipient_id, title, fail_reason, retry_count, dead_at, handle_status, create_time)
            SELECT 'DEFAULT', m.id, m.unique_id, m.event_id, NULL, m.rule_key, m.channel_key, m.recipient_id,
                '统计死信', 'FAKE_DOWN: 注入', 5, now(), 'UNHANDLED', now()
            FROM kx_outbox_message m WHERE m.unique_id = 'e4-stat-merge'
            """.trimIndent(),
        )

        val stats = statsController.getMessageStatsSummary().body!!
        val totalAfter = queryLong("SELECT count(*) FROM kx_outbox_message")
        assertEquals(totalAfter, stats.total, "total = 全部消息行")
        assertTrue(stats.sentToday >= 1, "今日 SENT 含 seed")
        assertEquals(2.0 / 3.0, stats.successRate24h!!, "24h 成功率 = 2/3（尝试链口径）")
        assertTrue(stats.deadUnhandled >= 1, "死信 UNHANDLED 计数（含 seed + 残留）")
        assertTrue(stats.mergedLast24h >= 1, "合并行计数")
        assertTrue(stats.sentTodayByChannel.getOrDefault("in-site", 0) >= 2, "按渠道分布（in-site SUCCESS×2）")
        // 状态分布三面（原「retrying >= 0 && pending >= 0 && sending >= 0」恒真——计数不可能为负）。
        // 本用例不种这三态，绝对期望值随他用例残留漂移，故期望值取独立 SQL 直数（与本用例
        // total 断言同口径，谓词按 MessageStatsService 三面口径手工复写）：字段互换、retrying
        // 漏 retry_count>0 谓词、状态映射写错均即红。
        assertEquals(
            queryLong("SELECT count(*) FROM kx_outbox_message WHERE status = 'PENDING'"),
            stats.pending,
            "pending = PENDING 全量行数（含退避重试行）",
        )
        assertEquals(
            queryLong("SELECT count(*) FROM kx_outbox_message WHERE status = 'PENDING' AND retry_count > 0"),
            stats.retrying,
            "retrying = PENDING ∧ retry_count>0（退避重试中，非 PENDING 全量）",
        )
        assertEquals(
            queryLong("SELECT count(*) FROM kx_outbox_message WHERE status = 'SENDING'"),
            stats.sending,
            "sending = SENDING 行数",
        )
        executeSql("DELETE FROM kx_msg_dead_letter WHERE unique_id = 'e4-stat-merge'")
        executeSql("DELETE FROM kx_msg_send_log WHERE unique_id LIKE 'e4-stat-uid-%'")
        executeSql("DELETE FROM kx_outbox_message WHERE unique_id = 'e4-stat-merge'")
    }

    // ------------------------------------------------------------------ ⑤ 留存清理批次边界

    @Test
    fun `⑤ 留存清理——窗内保留 窗外清除 审计三段同批 死信已处理同批 在途与 UNHANDLED 不清 分批循环`() {
        val outside = "now() - interval '13 months'"
        val inside = "now() - interval '1 month'"

        // 五段 seed（窗外 + 窗内成对）：
        // - 事件 e4-ret-evt-{out,in}
        // - 终态消息（SENT）+ 在途消息（PENDING 窗外——保留）
        // - send_log 窗外/窗内
        // - 死信：窗外已处理（RESENT——清除）+ 窗外 UNHANDLED（保留）+ 窗内 UNHANDLED（保留）
        // - 通知：窗外/窗内
        executeSql(
            """
            INSERT INTO kx_outbox_event (tenant_id, event_id, event_type, occurred_at, payload, status, match_retry_count, create_time)
            VALUES
              ('DEFAULT', 'e4-ret-evt-out', 'it4.event.ret', $outside - interval '1 day', '{}'::jsonb, 'MATCHED', 0, $outside),
              ('DEFAULT', 'e4-ret-evt-in', 'it4.event.ret', $inside, '{}'::jsonb, 'MATCHED', 0, $inside)
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_outbox_message (tenant_id, unique_id, event_id, business_key, trace_id, rule_key, rule_version,
                template_key, template_version, channel_key, recipient_id, recipient_name, recipient_type, title, body,
                status, retry_count, max_retry, manual_resent, sent_at, create_time, update_time)
            VALUES
              ('DEFAULT', 'e4-ret-uid-out', 'e4-ret-evt-out', NULL, NULL, 'it4-ret', 1, 'tpl', 1, 'in-site', 'alice', NULL, 'TO', '窗外', '正文', 'SENT', 0, 5, FALSE, $outside, $outside, $outside),
              ('DEFAULT', 'e4-ret-uid-in', 'e4-ret-evt-in', NULL, NULL, 'it4-ret', 1, 'tpl', 1, 'in-site', 'alice', NULL, 'TO', '窗内', '正文', 'SENT', 0, 5, FALSE, $inside, $inside, $inside),
              ('DEFAULT', 'e4-ret-uid-pend', 'e4-ret-evt-out', NULL, NULL, 'it4-ret', 1, 'tpl', 1, 'in-site', 'bob', NULL, 'TO', '窗外在途', '正文', 'PENDING', 0, 5, FALSE, NULL, $outside, $outside)
            """.trimIndent(),
        )
        val outMsgId = queryLong("SELECT id FROM kx_outbox_message WHERE unique_id = 'e4-ret-uid-out'")
        val inMsgId = queryLong("SELECT id FROM kx_outbox_message WHERE unique_id = 'e4-ret-uid-in'")
        executeSql(
            """
            INSERT INTO kx_msg_send_log (tenant_id, unique_id, message_id, event_id, business_key, trace_id, rule_key,
                template_key, channel_key, recipient_id, attempt_no, result, sent_at, create_time)
            VALUES
              ('DEFAULT', 'e4-ret-uid-out', $outMsgId, 'e4-ret-evt-out', NULL, NULL, 'it4-ret', 'tpl', 'in-site', 'alice', 1, 'SUCCESS', $outside, $outside),
              ('DEFAULT', 'e4-ret-uid-in', $inMsgId, 'e4-ret-evt-in', NULL, NULL, 'it4-ret', 'tpl', 'in-site', 'alice', 1, 'SUCCESS', $inside, $inside)
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_msg_dead_letter (tenant_id, message_id, unique_id, event_id, business_key, rule_key,
                channel_key, recipient_id, title, fail_reason, retry_count, dead_at, handle_status, handled_by, handle_time, create_time)
            VALUES
              ('DEFAULT', $outMsgId, 'e4-ret-uid-out', 'e4-ret-evt-out', NULL, 'it4-ret', 'in-site', 'alice', '窗外已处理', 'X: y', 5, $outside, 'RESENT', 'op', $outside, $outside),
              ('DEFAULT', $outMsgId + 100000000, 'e4-ret-uid-ghost-unhandled', 'e4-ret-evt-out', NULL, 'it4-ret', 'in-site', 'carol', '窗外未处理', 'X: y', 5, $outside, 'UNHANDLED', NULL, NULL, $outside),
              ('DEFAULT', $inMsgId, 'e4-ret-uid-in', 'e4-ret-evt-in', NULL, 'it4-ret', 'in-site', 'alice', '窗内未处理', 'X: y', 5, now(), 'UNHANDLED', NULL, NULL, $inside)
            """.trimIndent(),
        )
        executeSql(
            """
            INSERT INTO kx_notification (tenant_id, recipient_id, title, content, event_type, business_key, target_type,
                idempotent_id, read_status, create_time)
            VALUES
              ('DEFAULT', 'alice', '窗外通知', 'c', 'it4.event.ret', NULL, 'DETAIL', 'e4-ret-ntf-out', 'READ', $outside),
              ('DEFAULT', 'alice', '窗内通知', 'c', 'it4.event.ret', NULL, 'DETAIL', 'e4-ret-ntf-in', 'READ', $inside)
            """.trimIndent(),
        )

        // 单轮清理（IT 直调 purgeOnce 防调度竞态——batch-size=2 分批循环覆盖批次边界）
        val summary = retentionScheduler.purgeOnce()
        assertTrue(summary.total > 0, "窗外行清除：$summary")
        // 断链防护五段同轮（字段面读齐——getter 消费 = 批次审计面）
        assertTrue(summary.sendLog >= 1 && summary.event >= 1 && summary.notification >= 1, "审计三段 + 通知同批：$summary")
        assertTrue(summary.deadLetter >= 1 && summary.message >= 1, "死信已处理 + 终态消息同批：$summary")
        assertTrue(summary.cut.toInstant().toEpochMilli() < System.currentTimeMillis(), "cut = now − online-months（留存窗起点）")

        // 窗外清除 / 窗内保留（审计三段同批同窗——断链防护）
        assertEquals(0L, queryLong("SELECT count(*) FROM kx_outbox_event WHERE event_id = 'e4-ret-evt-out'"))
        assertEquals(1L, queryLong("SELECT count(*) FROM kx_outbox_event WHERE event_id = 'e4-ret-evt-in'"))
        assertEquals(0L, queryLong("SELECT count(*) FROM kx_outbox_message WHERE unique_id = 'e4-ret-uid-out'"))
        assertEquals(1L, queryLong("SELECT count(*) FROM kx_outbox_message WHERE unique_id = 'e4-ret-uid-in'"))
        assertEquals(0L, queryLong("SELECT count(*) FROM kx_msg_send_log WHERE unique_id = 'e4-ret-uid-out'"))
        assertEquals(1L, queryLong("SELECT count(*) FROM kx_msg_send_log WHERE unique_id = 'e4-ret-uid-in'"))
        assertEquals(0L, queryLong("SELECT count(*) FROM kx_notification WHERE idempotent_id = 'e4-ret-ntf-out'"))
        assertEquals(1L, queryLong("SELECT count(*) FROM kx_notification WHERE idempotent_id = 'e4-ret-ntf-in'"))
        // 在途 PENDING 窗外不清（在制工作不因时间窗丢失）
        assertEquals(1L, queryLong("SELECT count(*) FROM kx_outbox_message WHERE unique_id = 'e4-ret-uid-pend'"))
        // 死信：窗外已处理（RESENT）清除 / 窗外 UNHANDLED 保留（处置责任不因时间窗消失）/ 窗内 UNHANDLED 保留
        assertEquals(0L, queryLong("SELECT count(*) FROM kx_msg_dead_letter WHERE title = '窗外已处理'"))
        assertEquals(1L, queryLong("SELECT count(*) FROM kx_msg_dead_letter WHERE title = '窗外未处理'"))
        assertEquals(1L, queryLong("SELECT count(*) FROM kx_msg_dead_letter WHERE title = '窗内未处理'"))

        // 二轮清理空转（幂等——零新增删除）
        val second = retentionScheduler.purgeOnce()
        assertEquals(0L, second.total, "二轮空转")

        // 清理残留（他用例边界隔离）
        executeSql("DELETE FROM kx_msg_dead_letter WHERE title IN ('窗外未处理', '窗内未处理')")
        executeSql("DELETE FROM kx_outbox_message WHERE unique_id IN ('e4-ret-uid-in', 'e4-ret-uid-pend')")
        executeSql("DELETE FROM kx_outbox_event WHERE event_id = 'e4-ret-evt-in'")
        executeSql("DELETE FROM kx_msg_send_log WHERE unique_id = 'e4-ret-uid-in'")
        executeSql("DELETE FROM kx_notification WHERE idempotent_id = 'e4-ret-ntf-in'")
    }

    @Test
    fun `⑤ 留存调度器——purge 直调双臂不抛 120 月窗零删除（就绪门不由删除计数区分）`() {
        // 手工实例（非 Spring 就绪态——ready=false 臂）：purge 直调照常（purgeOnce 不受门控），
        // @Scheduled purge() 受就绪门（ready=false 直接 return）。
        // 如实登记：本用例的 120 个月窗使「门开」那一臂同样零删除，故前后行数比较对门是否生效
        // 不可判别——门开/门关两臂在此只证「purge 不抛 + 行数不变」，不证 no-op 与放行之差。
        // 可判别需种超窗行（13 个月）再比 markReady 前后差异，属需跑 IT 的种库改动，本批不做。
        val manual =
            MessageRetentionScheduler(
                outboxEventRepository,
                messageRepository,
                sendLogRepository,
                deadLetterRepository,
                notificationRepository,
                transactions,
                MessageClock(Clock.systemUTC()),
                MessageProperties(retentionOnlineMonths = 120, retentionBatchSize = 1000),
            )
        val before = queryLong("SELECT count(*) FROM kx_outbox_event")
        manual.purge() // 门关臂（ready=false 直接 return——本用例不可由其副作用判别，见上注记）
        manual.markReady()
        manual.purge()
        assertEquals(
            before,
            queryLong("SELECT count(*) FROM kx_outbox_event"),
            "120 个月窗内零删除（fresh 库全在窗内——门关/门开两臂同值，门生效性不在此断言面）",
        )
        val summary = manual.purgeOnce()
        assertEquals(0L, summary.total, "120 个月窗内 purgeOnce 零删除")
        // 单段异常不塌臂（exploding send_log 仓——runCatching onFailure 吞掉，月批下轮重试）
        val explodingSendLog =
            object : SendLogRepository() {
                override fun purgeCreatedBefore(
                    cut: OffsetDateTime,
                    batch: Int,
                ): Int = error("清理异常注入")
            }
        val exploding =
            MessageRetentionScheduler(
                outboxEventRepository,
                messageRepository,
                explodingSendLog,
                deadLetterRepository,
                notificationRepository,
                transactions,
                MessageClock(Clock.systemUTC()),
                MessageProperties(retentionOnlineMonths = 1, retentionBatchSize = 1000),
            )
        exploding.markReady()
        assertNull(runCatching { exploding.purge() }.exceptionOrNull(), "段内异常只告警不外传（月批重试语义）")
    }

    // ------------------------------------------------------------------ ⑥ test-send 直投

    @Test
    fun `⑥ test-send——宽松渲染直投幂等锚旁路 渠道缺位 errorCode 诊断`() {
        // 直投 in-site（样例上下文宽松渲染）
        ActorContext.set(ActorSnapshot(username = "admin-it"))
        try {
            val outcome =
                templateController
                    .testSendMessage(
                        "tpl-fallback",
                        TestSendRequest(
                            recipientId = "dave",
                            sampleContext = buildJsonObject { put("businessKey", "BK-TEST-SEND") },
                        ),
                        null,
                    ).body!!
            // （旁路 businessKey 经样例上下文透传——OutboundMessage.businessKey = 样例 businessKey 键）
            assertTrue(outcome.success, "直投成功：errorCode=${outcome.errorCode}")
            assertEquals("in-site", outcome.channelKey)
            assertTrue(outcome.body.contains("BK-TEST-SEND"), "样例上下文宽松渲染回显：${outcome.body}")
            assertTrue(outcome.title.contains("流程通知"), "标题渲染产物回显")
            // 旁路语义：通知在库（dave 可见），idempotent_id = test-send 前缀（不发件箱）
            assertTrue(
                transactions.readOnly {
                    notificationRepository.existsByRecipientAndBusinessKey("dave", "BK-TEST-SEND")
                },
                "直投通知在库（零状态机写入零统计——无消息行）",
            )
            assertEquals(0L, queryLong("SELECT count(*) FROM kx_outbox_message WHERE unique_id LIKE 'test-send-%'"), "不发件箱")

            // 渠道缺位 → 结果 errorCode 诊断（不抛）
            templateController.createMessageTemplate(
                MessageTemplateUpsert(
                    templateKey = "it4-tpl-ghost",
                    channelKey = "ghost-ch",
                    title = "幽灵 {{businessKey}}",
                    body = "幽灵正文 {{businessKey}}",
                ),
                null,
            )
            val ghost =
                templateController
                    .testSendMessage(
                        "it4-tpl-ghost",
                        TestSendRequest(
                            recipientId = "dave",
                            sampleContext = buildJsonObject { put("businessKey", "BK-GHOST") },
                        ),
                        null,
                    ).body!!
            assertFalse(ghost.success, "渠道适配器缺位 = 失败结果")
            assertEquals("CHANNEL_NOT_REGISTERED", ghost.errorCode)
            assertEquals("幽灵 BK-GHOST", ghost.title, "渲染产物先于渠道解析回显")

            // sampleContext 缺省臂（null → 空上下文——未知键宽松保留原样）
            val bare =
                templateController
                    .testSendMessage(
                        "it4-tpl-ghost",
                        TestSendRequest(recipientId = "dave", sampleContext = null),
                        null,
                    ).body!!
            assertTrue(bare.title.contains("{{businessKey}}"), "宽松渲染未知键保留原样")
            assertTrue(!bare.success, "ghost 渠道缺位仍失败")

            // 40404：模板不存在
            assertErrorCode(40404) {
                templateController.testSendMessage(
                    "tpl-ghost-none",
                    TestSendRequest(recipientId = "dave", sampleContext = JsonObject(emptyMap())),
                    null,
                )
            }
            // 清理幽灵模板 + 直投通知（他用例边界隔离）
            executeSql("DELETE FROM kx_msg_template WHERE template_key = 'it4-tpl-ghost'")
            executeSql("DELETE FROM kx_notification WHERE business_key = 'BK-TEST-SEND'")
        } finally {
            ActorContext.clear()
        }
    }

    // ------------------------------------------------------------------ fixtures

    private fun messageStatusRow(messageId: Long): String =
        queryLong("SELECT 0").let { _ ->
            dataSource.connection.use { conn ->
                conn.createStatement().use { st ->
                    st.executeQuery("SELECT status FROM kx_outbox_message WHERE id = $messageId").use { rs ->
                        rs.next()
                        rs.getString(1)
                    }
                }
            }
        }

    private fun queryLong(sql: String): Long =
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery(sql).use { rs ->
                    rs.next()
                    rs.getLong(1)
                }
            }
        }

    private fun executeSql(sql: String) {
        dataSource.connection.use { conn -> conn.createStatement().use { st -> st.execute(sql) } }
    }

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
