package dev.yidafu.kortex.message.outbox

import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.MessageEvents
import dev.yidafu.kortex.message.channel.core.ChannelDirectory
import dev.yidafu.kortex.message.channel.domain.repository.MsgChannelRepository
import dev.yidafu.kortex.message.core.InSiteChannelAdapter
import dev.yidafu.kortex.message.delivery.core.DeliveryPipelineService
import dev.yidafu.kortex.message.delivery.core.MergeWindowService
import dev.yidafu.kortex.message.delivery.domain.repository.DeadLetterRepository
import dev.yidafu.kortex.message.delivery.domain.repository.OutboxMessageRepository
import dev.yidafu.kortex.message.delivery.domain.repository.SendLogRepository
import dev.yidafu.kortex.message.infra.MessageProperties
import dev.yidafu.kortex.message.infra.MessageRegistrar
import dev.yidafu.kortex.message.infra.MessageScanScheduler
import dev.yidafu.kortex.message.infra.MessageTransactions
import dev.yidafu.kortex.message.notification.domain.repository.NotificationRepository
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.outbox.core.OutboxMatcher
import dev.yidafu.kortex.message.outbox.core.OutboxModels
import dev.yidafu.kortex.message.outbox.core.OutboxPublisherImpl
import dev.yidafu.kortex.message.outbox.core.OutboxScanWaker
import dev.yidafu.kortex.message.outbox.domain.repository.OutboxEventRepository
import dev.yidafu.kortex.message.outbox.domain.table.EventMatchStatus
import dev.yidafu.kortex.message.outbox.domain.table.OutboxEventRow
import dev.yidafu.kortex.message.rule.core.MessageRoutingEvent
import dev.yidafu.kortex.message.rule.core.MessageRoutingOutcome
import dev.yidafu.kortex.message.rule.core.RouteKernel
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.sql.Connection
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import javax.sql.DataSource
import kotlinx.datetime.Instant as KxInstant
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.beans.factory.NoSuchBeanDefinitionException
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/*
 * N1 发件箱底座 IT（N1 六条逐条断言；行为基线 = 原仓验收 1 前半）：
 * ① 入箱同事务（MANDATORY——业务回滚零残留 / 无事务 error 不降级）
 * ② 入箱幂等（同 event_id 重发布 insertIgnore 忽略零副作用——含 afterCommit 唤醒不重复注册）
 * ③ 崩溃补扫（提交后停投递器 → 重启上下文 → 就绪门 + 启动补扫拾取 → MATCHED）
 * ④ FAILED 退避不丢（匹配异常 → FAILED + next_match_at 退避序列 60/120/240/480/960/封顶 1800 → 重扫恢复）
 * ⑤ 上限 8 保持 FAILED + failed Gauge 计数
 * ⑥ afterCommit wakeUp 信号丢失无损失（禁唤醒仅靠周期 tick 兜底）+ 唤醒即时生效臂。
 *
 * 建表 = V3（出箱最小面）+ V11（匹配状态机列）迁移真身；调度 @Scheduled 不启用（未导入
 * common SchedulingConfiguration）——tick 由直调 scan() 驱动，测试确定性优先。
 */
@SpringBootTest(classes = [OutboxN1IT.Cfg::class])
class OutboxN1IT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        init {
            pg.start()
        }
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        OutboxPublisherImpl::class,
        OutboxMatcher::class,
        OutboxEventRepository::class,
        MessageTransactions::class,
        MessageScanScheduler::class,
        NoRuleRouter::class,
        // N3 投递管线接线（OutboxMatcher 落库外壳依赖：消息仓 + 合并窗口 + 渠道目录 + 注册表 + 站内信）
        OutboxMessageRepository::class,
        DeadLetterRepository::class,
        SendLogRepository::class,
        MergeWindowService::class,
        MsgChannelRepository::class,
        ChannelDirectory::class,
        MessageRegistrar::class,
        InSiteChannelAdapter::class,
        NotificationRepository::class,
        DeliveryPipelineService::class,
    )
    class Cfg {
        @Bean
        fun dataSource(): DataSource =
            PGSimpleDataSource().apply {
                setURL(pg.jdbcUrl)
                user = pg.username
                password = pg.password
            }

        /** 测试钉固定钟（退避序列断言单源——MessageClock 端口口径）：可变底钟 + 域时钟包装双 bean */
        @Bean
        fun mutableClock(): MutableClock = MutableClock(Instant.parse("2026-11-13T00:00:00Z"))

        @Bean
        fun messageClock(mutable: MutableClock): MessageClock = MessageClock(mutable)

        @Bean
        fun messageProperties(): MessageProperties = MessageProperties()

        @Bean
        fun meterRegistry(): MeterRegistry = SimpleMeterRegistry()

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = V3 + V11 + V22（渠道目录数据面）+ V23（投递五表）迁移真身（序即文件序——ALTER 依赖前置） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val migrations =
                listOf(
                    "V3__platform_core.sql",
                    "V11__message_outbox_match.sql",
                    "V22__message_rule_template.sql",
                    "V23__message_delivery_notification.sql",
                ).joinToString("\n") {
                    SchemaBoot::class.java.classLoader
                        .getResource(it)!!
                        .readText()
                }
            ds.connection.use { conn: Connection ->
                conn.createStatement().use { stmt -> stmt.execute(migrations) }
            }
        }
    }

    /** 可变固定钟（测试推进退避窗口） */
    class MutableClock(
        start: Instant,
    ) : Clock() {
        private var current = start

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = current

        fun advance(delta: Duration) {
            current = current.plus(delta)
        }
    }

    /** 固定值 ObjectProvider（缺席 = null——信号丢失模拟 / 无注册表臂） */
    class FixedProvider<T : Any>(
        private val value: T?,
    ) : ObjectProvider<T> {
        /** 构造期注册表探测次数——「注册表缺席臂」的可观测证据 */
        var lookups = 0
            private set

        override fun getObject(): T = value ?: throw NoSuchBeanDefinitionException(OutboxScanWaker::class.java)

        override fun getIfAvailable(): T? {
            lookups++
            return value
        }
    }

    class RecordingWaker : OutboxScanWaker {
        var count = 0

        override fun wakeUp() {
            count++
        }
    }

    /** 唤醒面故障注入（afterCommit 钩子全程不抛——唤醒故障不得拖垮已提交业务，原仓同语义） */
    class ThrowingWaker : OutboxScanWaker {
        override fun wakeUp() = error("唤醒面故障注入")
    }

    /** 恒失败事务管理器（调度段 runCatching 容错臂与 markFailed 落痕容错臂驱动——单段异常不塌 tick） */
    class ExplodingTxManager : PlatformTransactionManager {
        /** 进入事务面的次数——证明容错臂的每一段故障路径都真的被走到，而非「什么都没发生」 */
        var attempts = 0
            private set

        override fun getTransaction(definition: TransactionDefinition?): TransactionStatus {
            attempts++
            error("事务面故障注入")
        }

        override fun commit(status: TransactionStatus) = Unit

        override fun rollback(status: TransactionStatus) = Unit
    }

    /** 空规则集决策缝 stub（N1 骨架语义——RouteKernel N2 真实现替换；空规则集 = MATCHED + NO_RULE） */
    class NoRuleRouter : RouteKernel {
        override fun route(event: MessageRoutingEvent): MessageRoutingOutcome = MessageRoutingOutcome(emptyList(), emptyList())
    }

    /** 非空 note 路由（match_result 词表 `;` 连接口径——ruleKey:N / EMPTY_RECIPIENTS 诊断值） */
    class NotesRouter : RouteKernel {
        override fun route(event: MessageRoutingEvent): MessageRoutingOutcome =
            MessageRoutingOutcome(messages = emptyList(), notes = listOf("rule-a:1", "rule-b:EMPTY_RECIPIENTS"))
    }

    @Autowired
    private lateinit var repository: OutboxEventRepository

    @Autowired
    private lateinit var messageRepository: OutboxMessageRepository

    @Autowired
    private lateinit var sendLogRepository: SendLogRepository

    @Autowired
    private lateinit var deadLetterRepository: DeadLetterRepository

    @Autowired
    private lateinit var registrar: MessageRegistrar

    @Autowired
    private lateinit var mergeWindowService: MergeWindowService

    @Autowired
    private lateinit var channelDirectory: ChannelDirectory

    @Autowired
    private lateinit var pipeline: DeliveryPipelineService

    @Autowired
    private lateinit var transactions: MessageTransactions

    @Autowired
    private lateinit var txManager: PlatformTransactionManager

    @Autowired
    private lateinit var scheduler: MessageScanScheduler

    @Autowired
    private lateinit var contextPublisher: OutboxPublisherImpl

    @Autowired
    private lateinit var contextMatcher: OutboxMatcher

    @Autowired
    private lateinit var clock: MutableClock

    @Autowired
    private lateinit var meterRegistry: MeterRegistry

    private val txTemplate: TransactionTemplate by lazy { TransactionTemplate(txManager) }

    /** 域时钟视图（断言取 now() 单源——与被测组件同一 mutable 委托） */
    private val domainClock: MessageClock by lazy { MessageClock(clock) }

    private val noWakePublisher: OutboxPublisherImpl by lazy {
        OutboxPublisherImpl(repository, FixedProvider<OutboxScanWaker>(null), MessageClock(clock))
    }

    // ------------------------------------------------------------------ ① 入箱同事务

    @Test
    fun `① 无事务调用 error 不降级（MANDATORY）`() {
        val event = eventOf("n1-mandatory")
        assertThrows<IllegalStateException> { contextPublisher.publish(event) }
        assertNull(transactions.readOnly { repository.findByEventId(event.eventId) })
    }

    @Test
    fun `① 业务事务回滚事件行零残留`() {
        val event = eventOf("n1-rollback")
        runCatching {
            txTemplate.execute {
                contextPublisher.publish(event)
                error("业务面失败——事件随事务回滚")
            }
        }
        assertNull(transactions.readOnly { repository.findByEventId(event.eventId) })
    }

    // ------------------------------------------------------------------ ② 入箱幂等

    @Test
    fun `② 同 event_id 重发布 insertIgnore 忽略零副作用`() {
        val waker = RecordingWaker()
        val publisher = OutboxPublisherImpl(repository, FixedProvider<OutboxScanWaker>(waker), MessageClock(clock))
        val event = eventOf("n1-idempotent", payload = true)
        txTemplate.execute { publisher.publish(event) }
        val afterFirst = transactions.readOnly { repository.findByEventId(event.eventId) }
        assertNotNull(afterFirst)
        val backlogBefore = transactions.readOnly { repository.countBacklog() }

        // 同 event_id 重发布（载荷不同亦然——event_id 为唯一幂等锚）：忽略零副作用
        txTemplate.execute { publisher.publish(event.copy(payload = null)) }
        val afterSecond = transactions.readOnly { repository.findByEventId(event.eventId) }
        assertEquals(backlogBefore, transactions.readOnly { repository.countBacklog() }, "重发布零新增行")
        assertEquals(afterFirst?.id, afterSecond?.id)
        assertEquals(afterFirst?.status, afterSecond?.status)
        assertEquals(1, waker.count, "重发布不重复注册 afterCommit 唤醒（首发次已完成）")

        // 收口至 MATCHED 终态——本行不滞留待匹配集（④/⑤ 的批次精确计数与用例顺序解耦）
        contextMatcher.matchDueBatch()
        assertEquals(EventMatchStatus.MATCHED.wire, rowOf(event.eventId).status)
    }

    // ------------------------------------------------------------------ ③ 崩溃补扫

    @Test
    fun `③ 提交后停投递器重启上下文补扫拾取至 MATCHED`() {
        val event = eventOf("n1-crash-recovery")
        txTemplate.execute { noWakePublisher.publish(event) }
        assertEquals(EventMatchStatus.PENDING_MATCH.wire, rowOf(event.eventId).status)

        // 重启上下文（独立调度器实例——就绪门进程态不受先行用例污染）：就绪门前置——
        // ApplicationReadyEvent 前不开扫（@Scheduled 先于迁移 runner 防护）
        val restarted =
            MessageScanScheduler(
                contextMatcher,
                pipeline,
                repository,
                messageRepository,
                transactions,
                MessageProperties(),
                FixedProvider<MeterRegistry>(null),
            )
        restarted.scan()
        assertEquals(EventMatchStatus.PENDING_MATCH.wire, rowOf(event.eventId).status, "未就绪期 tick no-op")

        restarted.markReady()
        restarted.scan()
        val matched = rowOf(event.eventId)
        assertEquals(EventMatchStatus.MATCHED.wire, matched.status)
        assertEquals(OutboxModels.NOTE_NO_RULE, matched.matchResult, "空规则集 → NO_RULE")
        restarted.shutdown()

        // 认领空手臂：已 MATCHED 终态行再认领 → 到期谓词空手返回 false（并发匹配器跳过语义）
        assertEquals(false, contextMatcher.matchOne(event.eventId))
    }

    @Test
    fun `③ note 串分号连接落 match_result（非空诊断词表臂）`() {
        val notesMatcher =
            OutboxMatcher(
                repository,
                NotesRouter(),
                messageRepository,
                mergeWindowService,
                channelDirectory,
                transactions,
                MessageClock(clock),
            )
        val event = eventOf("n1-notes")
        txTemplate.execute { noWakePublisher.publish(event) }
        assertEquals(1, notesMatcher.matchDueBatch())
        assertEquals("rule-a:1;rule-b:EMPTY_RECIPIENTS", rowOf(event.eventId).matchResult)
    }

    // ------------------------------------------------------------------ ④ FAILED 退避不丢

    @Test
    fun `④ 匹配异常 FAILED 退避序列与重扫恢复`() {
        val throwingMatcher = throwingMatcherOf()
        val event = eventOf("n1-backoff")
        txTemplate.execute { noWakePublisher.publish(event) }

        val expectedBackoff = longArrayOf(60, 120, 240, 480, 960, 1800, 1800, 1800)
        for (cycle in expectedBackoff.indices) {
            if (cycle == 0) {
                // 首轮：事件尚 PENDING_MATCH（非 FAILED）——补偿置回零命中，直接拾取
                assertEquals(0, throwingMatcher.rematchFailedBatch(), "首轮无 FAILED 行")
            } else {
                // 后续轮：先推进时钟越过退避窗口 → 置回 1 行；窗口内未到期重扫零命中
                clock.advance(Duration.ofSeconds(expectedBackoff[cycle - 1]))
                assertEquals(1, throwingMatcher.rematchFailedBatch(), "第 ${cycle + 1} 轮补偿置回应命中 1 行")
                assertEquals(0, throwingMatcher.rematchFailedBatch())
            }
            // 匹配 → 注入异常 → FAILED
            assertEquals(0, throwingMatcher.matchDueBatch())
            val row = rowOf(event.eventId)
            assertEquals(EventMatchStatus.FAILED.wire, row.status)
            assertEquals(cycle + 1, row.matchRetryCount)
            assertEquals(
                domainClock.now().plusSeconds(expectedBackoff[cycle]),
                row.nextMatchAt,
                "第 ${cycle + 1} 次失败退避 = ${expectedBackoff[cycle]}s",
            )
            assertTrue(row.matchError!!.contains("匹配注入异常"))
        }
    }

    // ------------------------------------------------------------------ ⑤ 上限 8 + failed Gauge

    @Test
    fun `⑤ 上限 8 保持 FAILED 终态且 failed Gauge 计数`() {
        val terminalEvent = eventOf("n1-terminal")
        val throwingMatcher = throwingMatcherOf()
        txTemplate.execute { noWakePublisher.publish(terminalEvent) }
        repeat(OutboxModels.MATCH_RETRY_MAX) { nth ->
            if (nth > 0) clock.advance(Duration.ofSeconds(1800))
            throwingMatcher.rematchFailedBatch()
            throwingMatcher.matchDueBatch()
        }
        val exhausted = rowOf(terminalEvent.eventId)
        assertEquals(OutboxModels.MATCH_RETRY_MAX, exhausted.matchRetryCount)

        // 上限耗尽：退避到期亦不置回（match_retry_count < 8 守卫）——保持 FAILED 终态不丢
        clock.advance(Duration.ofSeconds(3600))
        assertEquals(0, throwingMatcher.rematchFailedBatch())
        assertEquals(EventMatchStatus.FAILED.wire, rowOf(terminalEvent.eventId).status)

        // failed Gauge 首采样（≥1 容 ④ 用例终态行共存）。
        // 「TTL 复用臂」二次同值读已删（原 `assertEquals(firstRead, failedGauge.value())`）：
        // MessageScanScheduler.registerGauges 用 TtlSampler(SAMPLE_TTL_MS = 30_000) 缓存上次采样值，
        // 而两读之间零写入 → 缓存臂与直采臂必然同值，该断言怎么写都不红（伪断言）。
        // 证伪缓存臂需 seed 非零 backlog 并在两读之间改动行数（种库 + 期望值随动），本批未做。
        val failedGauge = meterRegistry.get("kortex.message.outbox.event.failed").gauge()
        val firstRead = failedGauge.value()
        assertTrue(firstRead >= 1.0, "FAILED 滞留量进 Gauge：$firstRead")

        // backlog Gauge：旧断言 `value() >= 0.0` 恒真（计数型 Gauge 不可能为负）→ 换与发件箱真值
        // 对齐的首采样断言（期望值取 repository.countBacklog()）；同上的 TTL 复用二次同值读已删。
        val backlogGauge = meterRegistry.get("kortex.message.outbox.event.backlog").gauge()
        val expectedBacklog = transactions.readOnly { repository.countBacklog() }.toDouble()
        assertEquals(expectedBacklog, backlogGauge.value(), "backlog Gauge 必须等于待匹配行数")
    }

    // ------------------------------------------------------------------ ⑥ afterCommit wakeUp

    @Test
    fun `⑥ 信号丢失无损失禁唤醒仅靠周期 tick 兜底`() {
        val event = eventOf("n1-signal-lost")
        txTemplate.execute { noWakePublisher.publish(event) }
        // 唤醒缺席：事件滞留 PENDING_MATCH——周期 tick（scan 直调模拟）独自兜底
        scheduler.markReady()
        scheduler.scan()
        assertEquals(EventMatchStatus.MATCHED.wire, rowOf(event.eventId).status)
    }

    @Test
    fun `⑥ afterCommit 唤醒即时驱动匹配（无 scan 调用）`() {
        scheduler.markReady()
        val event = eventOf("n1-wake-immediate")
        txTemplate.execute { contextPublisher.publish(event) }

        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && rowOf(event.eventId).status != EventMatchStatus.MATCHED.wire) {
            Thread.sleep(50)
        }
        assertEquals(EventMatchStatus.MATCHED.wire, rowOf(event.eventId).status, "入箱即唤醒——不等周期 tick")
    }

    @Test
    fun `⑥ 裸 Exposed 事务入箱提交生效且不唤醒（Spring 同步缺席臂）`() {
        val event = eventOf("n1-raw-exposed-tx")
        transaction { contextPublisher.publish(event) }
        // 裸 Exposed 事务无 Spring 同步：行已提交在库，唤醒静默跳过——周期 tick 兜底
        assertEquals(EventMatchStatus.PENDING_MATCH.wire, rowOf(event.eventId).status)
        scheduler.scan()
        assertEquals(EventMatchStatus.MATCHED.wire, rowOf(event.eventId).status)
    }

    @Test
    fun `⑥ 唤醒面故障不拖垮已提交业务（afterCommit 钩子全程不抛）`() {
        val event = eventOf("n1-wake-throws")
        val publisher = OutboxPublisherImpl(repository, FixedProvider<OutboxScanWaker>(ThrowingWaker()), MessageClock(clock))
        // 提交方无感知：唤醒异常被 runCatching 吞掉（周期 tick 兜底）
        txTemplate.execute { publisher.publish(event) }
        assertEquals(EventMatchStatus.PENDING_MATCH.wire, rowOf(event.eventId).status, "唤醒故障下事件行已提交在库")
        scheduler.markReady()
        scheduler.scan()
        assertEquals(EventMatchStatus.MATCHED.wire, rowOf(event.eventId).status)
    }

    @Test
    fun `⑥ 扫描总开关关停与就绪门双臂 no-op（kortex_message scan-enabled）`() {
        val event = eventOf("n1-gate-arms")
        txTemplate.execute { noWakePublisher.publish(event) }

        val disabled =
            MessageScanScheduler(
                contextMatcher,
                pipeline,
                repository,
                messageRepository,
                transactions,
                MessageProperties(scanEnabled = false),
                FixedProvider<MeterRegistry>(null),
            )
        disabled.markReady()
        disabled.scan()
        disabled.wakeUp()
        assertEquals(EventMatchStatus.PENDING_MATCH.wire, rowOf(event.eventId).status, "关停期 scan/wakeUp 双臂 no-op")
        disabled.shutdown()

        val notReady =
            MessageScanScheduler(
                contextMatcher,
                pipeline,
                repository,
                messageRepository,
                transactions,
                MessageProperties(),
                FixedProvider<MeterRegistry>(null),
            )
        notReady.wakeUp()
        assertEquals(EventMatchStatus.PENDING_MATCH.wire, rowOf(event.eventId).status, "未就绪期 wakeUp no-op")
        notReady.shutdown()

        // 收口至 MATCHED 终态（同 ②——批次精确计数与用例顺序解耦）
        contextMatcher.matchDueBatch()
        assertEquals(EventMatchStatus.MATCHED.wire, rowOf(event.eventId).status)
    }

    // ------------------------------------------------------------------ 容错防御臂

    @Test
    fun `单 tick 段异常不塌（两段 runCatching 容错）与补偿落痕失败只告警`() {
        val explodingTx = ExplodingTxManager()
        val explodingMatcher =
            OutboxMatcher(
                repository,
                NoRuleRouter(),
                messageRepository,
                mergeWindowService,
                channelDirectory,
                MessageTransactions(explodingTx),
                MessageClock(clock),
            )
        // 投递段故障注入管道（同故障事务面——悬挂回收/投递两段同样恒抛）
        val explodingPipeline =
            DeliveryPipelineService(
                messageRepository,
                sendLogRepository,
                deadLetterRepository,
                channelDirectory,
                registrar,
                MessageTransactions(explodingTx),
                MessageClock(clock),
                MessageProperties(),
            )
        val tolerant =
            MessageScanScheduler(
                explodingMatcher,
                explodingPipeline,
                repository,
                messageRepository,
                transactions,
                MessageProperties(),
                FixedProvider<MeterRegistry>(null),
            )
        tolerant.markReady()
        // 四段（补偿重扫/匹配/悬挂回收/投递）均恒抛——runCatching 逐段吞掉，scan 不向调度线程外传
        assertNull(runCatching { tolerant.scan() }.exceptionOrNull(), "四段恒抛仍不得向调度线程外传")
        assertEquals(4, explodingTx.attempts, "四段都进入了故障事务面（段间隔离不塌 tick）")
        tolerant.shutdown()
        explodingPipeline.shutdown()

        // markFailed 落痕写入失败（事务面故障）：只告警不抛——补偿链不因落痕失败而中断
        assertNull(
            runCatching {
                explodingMatcher.markFailed("n1-any", RuntimeException("补偿落痕失败注入"))
            }.exceptionOrNull(),
            "落痕写入失败只告警不抛",
        )
        assertEquals(5, explodingTx.attempts, "markFailed 落痕同样走到了故障事务面")
    }

    @Test
    fun `补偿标记防御臂——行缺失静默跳过与 null message 留痕降级`() {
        val event = eventOf("n1-null-message")
        txTemplate.execute { noWakePublisher.publish(event) }
        // 异常 message 为 null → 类名 simpleName 留痕口径（take(500) 截断前置）
        contextMatcher.markFailed(event.eventId, RuntimeException())
        assertEquals("RuntimeException", rowOf(event.eventId).matchError)
        assertEquals(1, rowOf(event.eventId).matchRetryCount)

        // 推至上限终态（count=8 永久豁置回）——本行不干扰 ④/⑤ 的重扫精确计数
        repeat(OutboxModels.MATCH_RETRY_MAX - 1) { contextMatcher.markFailed(event.eventId, RuntimeException()) }
        assertEquals(OutboxModels.MATCH_RETRY_MAX, rowOf(event.eventId).matchRetryCount)

        // 行已清理（findRetryCount null）：静默跳过不抛
        contextMatcher.markFailed("n1-gone", IllegalStateException("x"))
        assertNull(transactions.readOnly { repository.findByEventId("n1-gone") })
    }

    @Test
    fun `调度器无 MeterRegistry 注册表缺席臂不装配 Gauge`() {
        val absent = FixedProvider<MeterRegistry>(null)
        val bare =
            MessageScanScheduler(
                contextMatcher,
                pipeline,
                repository,
                messageRepository,
                transactions,
                MessageProperties(),
                absent,
            )
        assertEquals(1, absent.lookups, "构造期只探测一次注册表，缺席即短路 registerGauges")
        assertNull(
            runCatching {
                bare.wakeUp() // 未就绪期 no-op
                bare.markReady()
                bare.shutdown()
            }.exceptionOrNull(),
            "注册表缺席时调度器启停仍可用",
        )

        // 阳性对照：同一构造路径挂上真注册表会装配两条 Gauge——证明缺席臂确实没有走装配
        val registry = SimpleMeterRegistry()
        val wired =
            MessageScanScheduler(
                contextMatcher,
                pipeline,
                repository,
                messageRepository,
                transactions,
                MessageProperties(),
                FixedProvider<MeterRegistry>(registry),
            )
        assertEquals(
            setOf(
                "kortex.message.outbox.event.backlog",
                "kortex.message.outbox.event.failed",
                "kortex.message.outbox.message.backlog",
                "kortex.message.dead.letter.count",
            ),
            registry.meters.map { it.id.name }.toSet(),
        )
        // N3 扩域双 Gauge 首采样（lambda 采样面直证——堆积/死信真值对齐）。
        // 原「TTL 窗口内二次读取复用」同值读已删：本处 registry/调度器均为新建实例，
        // TtlSampler(30_000ms) 首次采样即填缓存，两读之间零写入 → 二次读恒等值，零信息。
        // 证伪缓存臂需 seed 非零 backlog 并在两读之间改动行数（种库 + 期望值随动），本批未做。
        val messageBacklogGauge = registry.get("kortex.message.outbox.message.backlog").gauge()
        val expectedMessageBacklog = transactions.readOnly { messageRepository.countBacklog() }.toDouble()
        assertEquals(expectedMessageBacklog, messageBacklogGauge.value(), "消息堆积 Gauge = 待投递行数")
        val deadGauge = registry.get("kortex.message.dead.letter.count").gauge()
        assertEquals(transactions.readOnly { messageRepository.countDead() }.toDouble(), deadGauge.value(), "死信 Gauge = DEAD 行数")
        wired.shutdown()
    }

    // ------------------------------------------------------------------ fixtures

    private fun throwingMatcherOf(): OutboxMatcher =
        OutboxMatcher(
            repository,
            object : RouteKernel {
                override fun route(event: MessageRoutingEvent): MessageRoutingOutcome = error("匹配注入异常")
            },
            messageRepository,
            mergeWindowService,
            channelDirectory,
            transactions,
            MessageClock(clock),
        )

    private fun rowOf(eventId: String): OutboxEventRow =
        transactions.readOnly { repository.findByEventId(eventId) }
            ?: error("事件行应存在：$eventId")

    private fun eventOf(
        id: String,
        payload: Boolean = false,
    ): KEvent =
        KEvent(
            eventId = id,
            eventType = MessageEvents.WO_DEADLINE_URGE,
            occurredAt = KxInstant.fromEpochMilliseconds(clock.instant().toEpochMilli()),
            actor = null,
            traceId = "trace-$id",
            scope = KEventScope(businessKey = "BK-$id", formKey = "wo_alarm"),
            payload = if (payload) JsonObject(emptyMap()) else null,
        )
}
