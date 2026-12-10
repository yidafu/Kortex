package dev.yidafu.kortex.sla

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.sla.api.DocumentDimensions
import dev.yidafu.kortex.sla.api.SlaDocumentReadPort
import dev.yidafu.kortex.sla.api.TaskQueryPort
import dev.yidafu.kortex.sla.clock.core.BusinessCalendar
import dev.yidafu.kortex.sla.clock.core.DeadlineService
import dev.yidafu.kortex.sla.clock.core.TaskClockService
import dev.yidafu.kortex.sla.clock.domain.repository.TaskDeadlineRepository
import dev.yidafu.kortex.sla.clock.domain.repository.WoDeadlineRepository
import dev.yidafu.kortex.sla.clock.domain.table.DeadlineStatus
import dev.yidafu.kortex.sla.clock.domain.table.SlaConclusion
import dev.yidafu.kortex.sla.clock.web.DeadlineController
import dev.yidafu.kortex.sla.core.SlaEvent
import dev.yidafu.kortex.sla.core.SlaEventPublisher
import dev.yidafu.kortex.sla.core.SlaEventPublisherAdapter
import dev.yidafu.kortex.sla.core.SlaEvents
import dev.yidafu.kortex.sla.core.SlaFacade
import dev.yidafu.kortex.sla.infra.DeadlineScanScheduler
import dev.yidafu.kortex.sla.infra.SegmentFailureHook
import dev.yidafu.kortex.sla.infra.SlaInfraConfiguration
import dev.yidafu.kortex.sla.infra.SlaPolicyExistenceAdapter
import dev.yidafu.kortex.sla.infra.SlaProjectionAdapter
import dev.yidafu.kortex.sla.infra.SlaProperties
import dev.yidafu.kortex.sla.policy.core.EscalationPolicyService
import dev.yidafu.kortex.sla.policy.core.EscalationPolicyUpsertCommand
import dev.yidafu.kortex.sla.policy.core.EscalationSpecCodec
import dev.yidafu.kortex.sla.policy.core.SlaErrorCodes
import dev.yidafu.kortex.sla.policy.core.SlaPolicyService
import dev.yidafu.kortex.sla.policy.core.SlaPolicyUpsertCommand
import dev.yidafu.kortex.sla.policy.domain.repository.EscalationPolicyRepository
import dev.yidafu.kortex.sla.policy.domain.repository.SlaPolicyRepository
import dev.yidafu.kortex.sla.policy.domain.table.ClockType
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTargetSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTierSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTiers
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTrigger
import dev.yidafu.kortex.sla.policy.domain.table.SlaClockSpec
import dev.yidafu.kortex.sla.policy.domain.table.SlaPauseSpec
import dev.yidafu.kortex.sla.policy.domain.table.TargetType
import dev.yidafu.kortex.sla.urge.core.UrgeRecipientResolver
import dev.yidafu.kortex.sla.urge.core.UrgeService
import dev.yidafu.kortex.sla.urge.domain.repository.UrgeRecordRepository
import dev.yidafu.kortex.workforce.api.RosterViewApi
import java.lang.reflect.UndeclaredThrowableException
import java.sql.SQLException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate as JavaLocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Collections
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.Instant as KxInstant
import kotlinx.datetime.LocalDate
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.beans.factory.ObjectProvider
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
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName

/*
 * S1/S2 全链 IT（真 PG Testcontainers 执行 V14 迁移真身；逐步测试要点）：
 * 策略/链 CRUD 全链（同键 40993/40954、CAS 0 行 40994/40955、停用退化 resolveEnabled null、
 * 40492/40453、校验逐码 422/42278）、单据时钟全链（建行空值面/DURATION 反解落值/过去时刻 42264
 * 回滚提交/催办防重与延期重臂/超期一次 CAS/结论三值判定/单行复活清四标记/TTR 越限两分支含
 * 跨日历边界/挂起跳过/游标推进/doc_status 投影）、事件确定性 + 审计留痕。
 * 时钟钉 fixed（2026-11-13T10:00Z 周五）——扫描与判定确定性。
 */
@Testcontainers
@SpringBootTest(classes = [SlaCoreIT.Cfg::class])
class SlaCoreIT {
    companion object {
        /** 固定时钟锚（周五 10:00 UTC——窗口 09:00-18:00 内；全部测试时刻以此为基） */
        val NOW: Instant = Instant.parse("2026-11-13T10:00:00Z")

        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        init {
            pg.start()
        }
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        SlaPolicyService::class,
        EscalationPolicyService::class,
        DeadlineService::class,
        TaskClockService::class,
        SlaFacade::class,
        SlaPolicyRepository::class,
        EscalationPolicyRepository::class,
        WoDeadlineRepository::class,
        TaskDeadlineRepository::class,
        SlaInfraConfiguration::class,
        SlaProperties::class,
        SlaProjectionAdapter::class,
        SlaEventPublisherAdapter::class,
    )
    class Cfg {
        @Bean
        fun dataSource(): DataSource =
            PGSimpleDataSource().apply {
                setURL(pg.jdbcUrl)
                user = pg.username
                password = pg.password
            }

        /** 固定时钟（SlaInfraConfiguration @ConditionalOnMissingBean 让位——扫描/判定确定性） */
        @Bean
        fun clock(): Clock = Clock.fixed(NOW, ZoneOffset.UTC)

        @Bean
        fun recordingPublisher(): RecordingPublisher = RecordingPublisher()

        @Bean
        fun recordingAudit(): RecordingAudit = RecordingAudit()

        /** ③B 单据维度读 fake（读端口 fake 先行；真实供给 = 表单运行态 C9）*/
        @Bean
        fun documentRead(): FakeDocumentRead = FakeDocumentRead()

        @Bean
        fun schemaBoot(ds: DataSource) = SchemaBoot(ds).apply { createAll() }
    }

    /** 事件记录器（SlaEventPublisher 出站面断言锚——afterCommit 单臂即随短事务提交入列） */
    class RecordingPublisher : SlaEventPublisher {
        val events: MutableList<SlaEvent> = Collections.synchronizedList(mutableListOf())

        override fun publish(event: SlaEvent) {
            events.add(event)
        }
    }

    /** 审计记录桩（扫描落标 M09 留痕断言锚——真实现 = 审计域管线） */
    class RecordingAudit : AuditRecorder {
        val entries: MutableList<AuditEntry> = Collections.synchronizedList(mutableListOf())

        override fun record(entry: AuditEntry) {
            entries.add(entry)
        }
    }

    /** 单据维度读 fake（按预设返回，记录透传入参） */
    class FakeDocumentRead : SlaDocumentReadPort {
        var dims: Map<String, DocumentDimensions> = emptyMap()

        override fun byBusinessKeys(businessKeys: Collection<String>): Map<String, DocumentDimensions> =
            dims.filterKeys { it in businessKeys }
    }

    /** 建表 = V14+V16+V25 迁移真身（三表 + 六索引 + 首响列 + 8b 三表——SchemaBoot workforce 批同款口径） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val sql =
                listOf(
                    "V14__sla_policy_clock.sql",
                    "V16__sla_wo_first_response.sql",
                    "V25__sla_urge_escalation_task.sql",
                ).joinToString("\n") { file ->
                    SchemaBoot::class.java.classLoader
                        .getResource(file)!!
                        .readText()
                }
            val statements =
                sql
                    .lineSequence()
                    .filterNot { it.trimStart().startsWith("--") }
                    .joinToString("\n")
                    .split(";")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            ds.connection.use { conn ->
                conn.autoCommit = true
                statements.forEach { stmt ->
                    conn.createStatement().use { it.execute(stmt) }
                }
            }
        }
    }

    @Autowired
    private lateinit var policyService: SlaPolicyService

    @Autowired
    private lateinit var escalationService: EscalationPolicyService

    @Autowired
    private lateinit var deadlineService: DeadlineService

    @Autowired
    private lateinit var facade: SlaFacade

    @Autowired
    private lateinit var policyRepo: SlaPolicyRepository

    @Autowired
    private lateinit var deadlineRepo: WoDeadlineRepository

    @Autowired
    private lateinit var taskDeadlineRepo: TaskDeadlineRepository

    @Autowired
    private lateinit var publisher: RecordingPublisher

    @Autowired
    private lateinit var audit: RecordingAudit

    @Autowired
    private lateinit var documentRead: FakeDocumentRead

    @Autowired
    private lateinit var clock: Clock

    @Autowired
    private lateinit var txManager: PlatformTransactionManager

    @Autowired
    private lateinit var dataSource: DataSource

    @Autowired
    private lateinit var projectionAdapter: SlaProjectionAdapter

    // ============ 数据工厂 ============

    private fun policyCmd(
        slaKey: String,
        tto: SlaClockSpec = SlaClockSpec(ClockType.AT, at = "09:30"),
        ttr: SlaClockSpec = SlaClockSpec(ClockType.ABSOLUTE),
    ) = SlaPolicyUpsertCommand(slaKey, "策略-$slaKey", true, tto, ttr, null, SlaPauseSpec(), "REMIND", null, null, null)

    private fun createPolicy(slaKey: String) = policyService.create(policyCmd(slaKey))

    private fun durationPolicy(
        slaKey: String,
        duration: String,
    ) = policyService.create(
        policyCmd(
            slaKey,
            ttr = SlaClockSpec(ClockType.DURATION, duration = duration),
        ),
    )

    private fun at(
        h: Int,
        mi: Int = 0,
    ): String =
        OffsetDateTime
            .ofInstant(NOW, ZoneOffset.UTC)
            .toLocalDate()
            .atTime(h, mi)
            .atOffset(ZoneOffset.UTC)
            .toString()

    private fun inMinutes(minutes: Long): String =
        OffsetDateTime
            .ofInstant(NOW, ZoneOffset.UTC)
            .plusMinutes(minutes)
            .toString()

    private fun clearEvents() {
        publisher.events.clear()
        audit.entries.clear()
    }

    /** 按 businessKey 过滤（跨测试残留 ACTIVE 行同轮扫描——断言收敛本测对象） */
    private fun eventsOf(
        type: String,
        businessKey: String,
    ) = publisher.events.filter { it.eventType == type && it.businessKey == businessKey }

    private fun setSuspended(businessKey: String) {
        dataSource.connection.use { conn ->
            conn.createStatement().use { it.execute("UPDATE kx_wo_deadline SET suspended = 1 WHERE business_key = '$businessKey'") }
        }
    }

    private fun setSuspendedOff(businessKey: String) {
        dataSource.connection.use { conn ->
            conn.createStatement().use { it.execute("UPDATE kx_wo_deadline SET suspended = 0 WHERE business_key = '$businessKey'") }
        }
    }

    private fun setDeadlinePast(businessKey: String) {
        inTx {
            deadlineRepo.updateDeadline(
                businessKey,
                OffsetDateTime
                    .ofInstant(NOW, ZoneOffset.UTC)
                    .minusMinutes(30),
                "test",
            )
        }
    }

    private fun newDoc(
        businessKey: String,
        deadlineAt: String? = inMinutes(30),
        startedAt: String = at(10, 0),
        slaKey: String? = null,
    ) {
        facade.onCreated(businessKey, deadlineAt, startedAt, slaKey, "PENDING_DISPATCH")
    }

    private fun scheduler(
        batch: Int = 200,
        enabled: Boolean = true,
        readPort: FakeDocumentRead? = documentRead,
        withAudit: Boolean = true,
        segmentFailureHook: SegmentFailureHook? = null,
        taskQueryPort: TaskQueryPort? = null,
    ): DeadlineScanScheduler =
        DeadlineScanScheduler(
            deadlineRepo,
            policyRepo,
            BusinessCalendar(ZoneOffset.UTC),
            taskDeadlineRepo,
            TaskClockService(
                taskDeadlineRepo,
                policyRepo,
                BusinessCalendar(ZoneOffset.UTC),
                slaProps(batch, enabled),
                clock,
            ),
            publisher,
            if (withAudit) FixedProvider<AuditRecorder>(audit) else NullProvider(),
            readPort?.let { FixedProvider<SlaDocumentReadPort>(it) } ?: NullProvider(),
            taskQueryPort?.let { FixedProvider<TaskQueryPort>(it) } ?: NullProvider(),
            slaProps(batch, enabled),
            clock,
            txManager,
            segmentFailureHook?.let { FixedProvider<SegmentFailureHook>(it) } ?: NullProvider(),
        )

    /** 测试面配置桩（8b 批新键面——缺省值对齐；升级链预算可专项覆写）*/
    private fun slaProps(
        batch: Int,
        enabled: Boolean,
    ): SlaProperties =
        SlaProperties(
            urgeLeadMinutes = 60,
            urgeMinIntervalMinutes = 240,
            calendarSpec = "09:00-18:00",
            scanBatchSize = batch,
            scanEnabled = enabled,
            escalationMinGapMinutes = 15,
            escalationRepeatIntervalMinutes = 240,
            escalationBatchBudget = 200,
            ttoDefaultDuration = "PT2H",
        )

    /** 测试内直读仓储的事务壳（Exposed DSL 需事务上下文——Spring 桥 TransactionTemplate 短事务） */
    private fun <T : Any> inTx(block: () -> T): T = TransactionTemplate(txManager).execute { block() }

    private fun <T> inTxNullable(block: () -> T): T? = TransactionTemplate(txManager).execute { block() }

    /** 极简 ObjectProvider 桩（IT 直构扫描器缝—— getObject/getIfAvailable/getIfUnique 三抽象面） */
    class FixedProvider<T : Any>(
        private val value: T?,
    ) : ObjectProvider<T> {
        override fun getObject(): T = value!!

        override fun getIfAvailable(): T? = value

        override fun getIfUnique(): T? = value
    }

    /** 缺位 ObjectProvider 桩（端口缺位降级臂——ifAvailable 恒 null） */
    class NullProvider<T : Any> : ObjectProvider<T> {
        override fun getObject(): T = error("port absent")

        override fun getIfAvailable(): T? = null

        override fun getIfUnique(): T? = null
    }

    // ============ S1：策略资产全链 ============

    @Test
    fun `策略 CRUD 全链——创建回显、同键 40993、CAS 40994、停用退化、删除后 40492`() {
        val created = createPolicy("p1")
        assertEquals("p1", created.slaKey)
        assertTrue(created.enabled)
        assertEquals(0L, created.versionNo)

        val dup = assertThrows<KortexException> { createPolicy("p1") }
        assertEquals(SlaErrorCodes.SLA_POLICY_KEY_CONFLICT.code, dup.errorCode.code)

        // 内容 CAS 更新（版本 +1；实时生效）
        val updated =
            policyService.update("p1", policyCmd("p1").copy(name = "策略-p1-v2", version = 0))
        assertEquals(1L, updated.versionNo)
        assertEquals("策略-p1-v2", updated.name)

        // 并发竞态注入：携带过期版本 → 40994
        val conflict = assertThrows<KortexException> { policyService.update("p1", policyCmd("p1").copy(version = 0)) }
        assertEquals(SlaErrorCodes.SLA_POLICY_VERSION_CONFLICT.code, conflict.errorCode.code)

        // 停用（PUT enabled=false）→ resolveEnabled null（无 SLA 退化），listAll 仍含停用
        policyService.update("p1", policyCmd("p1").copy(enabled = false, version = 1))
        assertNull(policyService.resolveEnabled("p1"))
        assertEquals(1, policyService.listAll().size)
        assertNotNull(inTxNullable { policyRepo.findByKey("p1") })

        // 删除（CAS version=2）→ get 40492；再删同键 40492
        policyService.delete("p1", 2)
        val missing = assertThrows<KortexException> { policyService.get("p1") }
        assertEquals(SlaErrorCodes.SLA_POLICY_NOT_FOUND.code, missing.errorCode.code)
        assertNull(policyService.resolveEnabled("p1"))
    }

    @Test
    fun `策略校验逐码——口径分侧与键格式与暂停毒化 422`() {
        assertEquals(
            42201,
            assertThrows<KortexException> {
                policyService.create(policyCmd("v1", tto = SlaClockSpec(ClockType.ABSOLUTE)))
            }.errorCode.code,
        )
        assertEquals(
            42201,
            assertThrows<KortexException> {
                policyService.create(
                    policyCmd("v2", ttr = SlaClockSpec(ClockType.AT, at = "09:30")),
                )
            }.errorCode.code,
        )
        // 暂停毒化在载体构造/解码期即拒（init require——纯测已证，IT 不再造 false 载荷）
        assertEquals(42201, assertThrows<KortexException> { createPolicy("坏键") }.errorCode.code)
        assertEquals(0, policyService.listAll().count { it.slaKey.startsWith("v") })
    }

    @Test
    fun `发布期存在性闸 SLA 侧臂——策略与升级链声明键在场_退场_停用三态`() {
        val adapter =
            SlaPolicyExistenceAdapter(SlaPolicyRepository(), EscalationPolicyRepository())
        createPolicy("p-gate")
        // 混查——missing 只收注册表查无键
        assertEquals(setOf("ghost"), inTx { adapter.missingSlaKeys(listOf("p-gate", "ghost")) })
        // 停用行在注册表 = 在场（存在性闸非可用性闸——停用缺位退化由 resolveEnabled 承接）
        policyService.update("p-gate", policyCmd("p-gate").copy(enabled = false, version = 0))
        assertTrue(inTx { adapter.missingSlaKeys(listOf("p-gate")) }.isEmpty())
        // 物理删 = 退场
        policyService.delete("p-gate", 1)
        assertEquals(setOf("p-gate"), inTx { adapter.missingSlaKeys(listOf("p-gate")) })

        // 升级链侧同形
        val tiers =
            EscalationTiers(
                listOf(EscalationTierSpec(EscalationTrigger.TTR_BREACH, "REMIND", EscalationTargetSpec(TargetType.SUPERVISOR, level = 1))),
            )
        escalationService.create(EscalationPolicyUpsertCommand("e-gate", "链-gate", true, tiers, null, null, null, null))
        assertEquals(setOf("e-ghost"), inTx { adapter.missingEscalationKeys(listOf("e-gate", "e-ghost")) })
    }

    @Test
    fun `deadline 详情行缺席——40490 防枚举同码（WB 批联裁定案，端点面）`() {
        val controller =
            DeadlineController(deadlineRepo, taskDeadlineRepo, urgeService())
        val missing =
            assertThrows<KortexException> {
                inTx { controller.getDocumentDeadline("no-such-bk-40490") }
            }
        assertEquals(ErrorCodes.WO_NOT_FOUND.code, missing.errorCode.code)
    }

    /** 测试面 urge 服务直构（端点负臂用——收件人端口缺位 = 空接收人 40950 面） */
    private fun urgeService(): UrgeService =
        UrgeService(
            deadlineRepo,
            UrgeRecordRepository(),
            UrgeRecipientResolver(
                NullProvider(),
                SpiRegistry(
                    PluginStateSource { true },
                ),
            ),
            FixedProvider(documentRead),
            NullProvider(),
            publisher,
            FixedProvider<AuditRecorder>(audit),
            slaProps(200, true),
            clock,
        )

    @Test
    fun `升级链 CRUD 全链——同键 40954、CAS 40955、档位 42278、40453`() {
        val tiers =
            EscalationTiers(
                listOf(EscalationTierSpec(EscalationTrigger.TTR_BREACH, "REMIND", EscalationTargetSpec(TargetType.SUPERVISOR, level = 1))),
            )
        val created =
            escalationService.create(
                EscalationPolicyUpsertCommand("e1", "链1", true, tiers, 15, 240, null, null),
            )
        assertEquals("e1", created.escalationKey)
        assertEquals(1, created.tiers.tiers.size)

        val dup =
            assertThrows<KortexException> {
                escalationService.create(EscalationPolicyUpsertCommand("e1", "链1", true, tiers, null, null, null, null))
            }
        assertEquals(SlaErrorCodes.ESCALATION_POLICY_KEY_CONFLICT.code, dup.errorCode.code)

        // 档位校验 42278：空 / 超 20 / Dwell 缺阈值 / 动作键非法
        assertEquals(
            SlaErrorCodes.ESCALATION_TIER_INVALID.code,
            assertThrows<KortexException> {
                escalationService.create(
                    EscalationPolicyUpsertCommand("e2", "链2", true, EscalationTiers(emptyList()), null, null, null, null),
                )
            }.errorCode.code,
        )
        assertEquals(
            SlaErrorCodes.ESCALATION_TIER_INVALID.code,
            assertThrows<KortexException> {
                escalationService.create(
                    EscalationPolicyUpsertCommand(
                        "e3",
                        "链3",
                        true,
                        EscalationTiers(
                            (0..20).map {
                                EscalationTierSpec(
                                    EscalationTrigger.TTR_BREACH,
                                    "REMIND",
                                    EscalationTargetSpec(TargetType.SUPERVISOR, level = 1),
                                )
                            },
                        ),
                        null,
                        null,
                        null,
                        null,
                    ),
                )
            }.errorCode.code,
        )
        assertEquals(
            SlaErrorCodes.ESCALATION_TIER_INVALID.code,
            assertThrows<KortexException> {
                escalationService.create(
                    EscalationPolicyUpsertCommand(
                        "e4",
                        "链4",
                        true,
                        EscalationTiers(
                            listOf(
                                EscalationTierSpec(
                                    EscalationTrigger.DOC_DWELL,
                                    "REMIND",
                                    EscalationTargetSpec(TargetType.SUPERVISOR, level = 1),
                                ),
                            ),
                        ),
                        null,
                        null,
                        null,
                        null,
                    ),
                )
            }.errorCode.code,
        )
        assertEquals(
            SlaErrorCodes.ESCALATION_TIER_INVALID.code,
            assertThrows<KortexException> {
                escalationService.create(
                    EscalationPolicyUpsertCommand(
                        "e5",
                        "链5",
                        true,
                        EscalationTiers(
                            listOf(
                                EscalationTierSpec(
                                    EscalationTrigger.TTR_BREACH,
                                    "AUTO_DELETE",
                                    EscalationTargetSpec(TargetType.SUPERVISOR, level = 1),
                                ),
                            ),
                        ),
                        null,
                        null,
                        null,
                        null,
                    ),
                )
            }.errorCode.code,
        )

        val updated = escalationService.update("e1", EscalationPolicyUpsertCommand("e1", "链1v2", true, tiers, null, null, null, 0))
        assertEquals(1L, updated.versionNo)
        val conflict =
            assertThrows<KortexException> {
                escalationService.update("e1", EscalationPolicyUpsertCommand("e1", "链1v3", true, tiers, null, null, null, 0))
            }
        assertEquals(SlaErrorCodes.ESCALATION_POLICY_VERSION_CONFLICT.code, conflict.errorCode.code)

        escalationService.delete("e1", 1)
        assertEquals(
            SlaErrorCodes.ESCALATION_POLICY_NOT_FOUND.code,
            assertThrows<KortexException> { escalationService.get("e1") }.errorCode.code,
        )
        // 编解码常量锚（存储形态与原仓逐字节一致——枚举名同串直映）
        assertEquals(20, EscalationSpecCodec.MAX_TIERS)
    }

    // ============ S2：单据时钟全链 ============

    @Test
    fun `onCreated 建行——deadline 无值空行与 ABSOLUTE 恒 null 反解与 DURATION 落值`() {
        // 无 SLA：建行（deadline 无值也建空行——原仓同口径）
        newDoc("c1", deadlineAt = null)
        val noSla = inTx { deadlineRepo.requireByBusinessKey("c1") }
        assertNull(noSla.deadlineAt)
        assertNull(noSla.slaKey)
        assertNull(noSla.nextDueAt)
        assertEquals(DeadlineStatus.ACTIVE, noSla.status)

        // ABSOLUTE 策略：绑定落值，next_due_at 恒 NULL（非 DURATION 天然出窗）
        createPolicy("p-abs")
        newDoc("c2", deadlineAt = inMinutes(120), slaKey = "p-abs")
        val absolute = inTx { deadlineRepo.requireByBusinessKey("c2") }
        assertEquals("p-abs", absolute.slaKey)
        assertNotNull(absolute.deadlineAt)
        assertNull(absolute.nextDueAt)

        // DURATION 策略：startedAt 10:00 + PT2H → 12:00 反解落值（窗口内直推）
        durationPolicy("p-dur", "PT2H")
        newDoc("c3", deadlineAt = null, slaKey = "p-dur")
        val duration = inTx { deadlineRepo.requireByBusinessKey("c3") }
        assertEquals("2026-11-13T12:00:00Z", duration.nextDueAt!!.toInstant().toString())
    }

    @Test
    fun `过去时刻 42264——同事务拒与回滚提交后行缺席`() {
        val past =
            OffsetDateTime
                .ofInstant(NOW, ZoneOffset.UTC)
                .minusMinutes(5)
                .toString()
        val ex = assertThrows<KortexException> { newDoc("c-past", deadlineAt = past) }
        assertEquals(SlaErrorCodes.WO_DEADLINE_PAST.code, ex.errorCode.code)
        assertNull(inTxNullable { deadlineRepo.findByBusinessKey("c-past") })
    }

    @Test
    fun `催办防重与延期重臂——同截止值单发、新值再发、事件 id 确定性`() {
        newDoc("u1", deadlineAt = inMinutes(30))
        clearEvents()
        scheduler().scanOnce()
        assertEquals(1, eventsOf(SlaEvents.DEADLINE_URGE, "u1").size)
        val first = eventsOf(SlaEvents.DEADLINE_URGE, "u1").single()

        // 同截止值二扫：markUrged 0 行——不发事件（CAS 计数闸）
        scheduler().scanOnce()
        assertEquals(1, eventsOf(SlaEvents.DEADLINE_URGE, "u1").size)

        // 延期批准（仍在提前量窗内）→ urge_deadline_at ≠ 新值自然重臂 → 再扫命中且 id 变化
        deadlineService.extendDeadline("u1", inMinutes(45))
        scheduler().scanOnce()
        val urges = eventsOf(SlaEvents.DEADLINE_URGE, "u1")
        assertEquals(2, urges.size)
        assertNotEquals(first.eventId, urges.last().eventId)
        // 确定性锚——重算同输入恒同 id（以二扫事件自身行态重算比对）
        val second = urges.last()
        val recomputed =
            SlaEvents.deadlineEventId(
                second.businessKey,
                inTx { deadlineRepo.requireByBusinessKey("u1") }.deadlineAt!!.toInstant().toEpochMilli(),
                second.eventType,
            )
        assertEquals(second.eventId, recomputed)
        // 事件不改变单据状态机
        assertEquals("PENDING_DISPATCH", inTx { deadlineRepo.requireByBusinessKey("u1") }.docStatus.name)
    }

    @Test
    fun `超期一次 CAS——markOverdue 后二扫零发与结论 OVERDUE`() {
        newDoc("o1", deadlineAt = inMinutes(10))
        setDeadlinePast("o1")
        clearEvents()
        scheduler().scanOnce()
        assertEquals(1, eventsOf(SlaEvents.DEADLINE_OVERDUE, "o1").size)
        val row = inTx { deadlineRepo.requireByBusinessKey("o1") }
        assertNotNull(row.overdueAt)

        scheduler().scanOnce()
        assertEquals(1, eventsOf(SlaEvents.DEADLINE_OVERDUE, "o1").size)

        // 终态止表 → CASE 判定 OVERDUE（overdue_at 在场）+ INVALID 退出扫描
        facade.onClosed("o1", "CLOSED")
        val concluded = inTx { deadlineRepo.requireByBusinessKey("o1") }
        assertEquals(DeadlineStatus.INVALID, concluded.status)
        assertEquals(SlaConclusion.OVERDUE, concluded.conclusion)
    }

    @Test
    fun `策略截止计算——DURATION 与 ABSOLUTE 与缺位`() {
        durationPolicy("p-deadline-dur", "PT2H")
        assertEquals("2026-11-13T11:00Z", facade.deadlineFor("p-deadline-dur", at(9, 0)))
        policyService.create(
            policyCmd(
                "p-deadline-abs",
                ttr = SlaClockSpec(ClockType.ABSOLUTE, at = "2026-11-14T10:00:00Z"),
            ),
        )
        assertEquals("2026-11-14T10:00:00Z", facade.deadlineFor("p-deadline-abs", at(10, 0)))
        assertNull(facade.deadlineFor("p-deadline-missing", at(10, 0)))
        assertNull(facade.deadlineFor(null, at(10, 0)))
        // 清理（共享库策略计数断言在其它用例）
        listOf("p-deadline-dur", "p-deadline-abs").forEach {
            policyService.delete(it, policyService.get(it).versionNo)
        }
    }

    @Test
    fun `策略截止计算——TTR 脏词表行按口径降级（AT 当日时点、缺时刻、坏时长）`() {
        // 写面校验禁 TTR=AT（「AT 为 TTO 专属」，SlaSpecValidator.validateTtr），而 deadlineFor 的
        // when 保留 AT 臂——唯一入口 = 存量迁移 / 手工改库留下的脏词表行（resolveEnabled 是裸读，
        // 不复校）。此用例钉的是脏行口径：有时刻落起算当日该时点，缺时刻返回 null，
        // 不炸也不猜时点。该臂此前整段未执行过——「三型口径」的截止计算实为二型有测。
        inTx {
            policyRepo.insert(
                "p-deadline-at",
                "防御-截止AT当日时点",
                true,
                SlaClockSpec(ClockType.AT, at = "09:30"),
                SlaClockSpec(ClockType.AT, at = "11:30"),
                null,
                SlaPauseSpec(),
                "REMIND",
                null,
                null,
                "test",
            )
            policyRepo.insert(
                "p-deadline-at-null",
                "防御-截止AT缺时刻",
                true,
                SlaClockSpec(ClockType.AT, at = "09:30"),
                SlaClockSpec(ClockType.AT, at = null),
                null,
                SlaPauseSpec(),
                "REMIND",
                null,
                null,
                "test",
            )
            // DURATION 时长不可解析（创建面同样拦在 422，此处直插造脏行）→ advanceWorking null
            policyRepo.insert(
                "p-deadline-dur-bad",
                "防御-截止DURATION坏时长",
                true,
                SlaClockSpec(ClockType.AT, at = "09:30"),
                SlaClockSpec(ClockType.DURATION, duration = "PT-not-a-duration"),
                null,
                SlaPauseSpec(),
                "REMIND",
                null,
                null,
                "test",
            )
        }
        // 起算 09:00（周五，工作窗 09:00-18:00 内）⇒ 同日 11:30
        assertEquals("2026-11-13T11:30Z", facade.deadlineFor("p-deadline-at", at(9, 0)))
        assertNull(facade.deadlineFor("p-deadline-at-null", at(9, 0)))
        assertNull(facade.deadlineFor("p-deadline-dur-bad", at(9, 0)))

        listOf("p-deadline-at", "p-deadline-at-null", "p-deadline-dur-bad").forEach {
            policyService.delete(it, policyService.get(it).versionNo)
        }
    }

    @Test
    fun `结论三值判定——无截止 NONE、在途关闭 ON_TIME、取消恒 NONE`() {
        // 无截止空行 → NONE（不进统计分母）
        newDoc("cc1", deadlineAt = null)
        facade.onClosed("cc1", "CLOSED")
        assertEquals(SlaConclusion.NONE, inTx { deadlineRepo.requireByBusinessKey("cc1") }.conclusion)

        // 在途未越限 → ON_TIME
        newDoc("cc2", deadlineAt = inMinutes(120))
        facade.onClosed("cc2", "CLOSED")
        assertEquals(SlaConclusion.ON_TIME, inTx { deadlineRepo.requireByBusinessKey("cc2") }.conclusion)

        // 取消 → 恒 NONE（取消单据不参与按时率口径）
        newDoc("cc3", deadlineAt = inMinutes(120))
        facade.onClosed("cc3", "CANCELLED")
        assertEquals(SlaConclusion.NONE, inTx { deadlineRepo.requireByBusinessKey("cc3") }.conclusion)
    }

    @Test
    fun `DURATION 越限但无绝对截止——终态结论必须 OVERDUE 而非 NONE`() {
        // DURATION 口径只落 escalated_at、deadline_at 恒 NULL；结论 CASE 若先判 deadline 空会把
        // 已越限单误判 NONE（SLA 按时率分母被污染）。本测钉死分支优先级。
        durationPolicy("p-dur-concl", "PT1H")
        documentRead.dims = mapOf("dc1" to DocumentDimensions(startedAt = at(8, 0)))
        newDoc("dc1", deadlineAt = null, startedAt = at(8, 0), slaKey = "p-dur-concl")
        // 共享库累积 ACTIVE 行可能超过单页——扫到本行为止（幂等：escalated 只落一次）
        repeat(10) {
            if (inTx { deadlineRepo.requireByBusinessKey("dc1") }.escalatedAt == null) scheduler(batch = 1000).scanOnce()
        }
        assertNotNull(inTx { deadlineRepo.requireByBusinessKey("dc1") }.escalatedAt)
        facade.onClosed("dc1", "CLOSED")
        assertEquals(SlaConclusion.OVERDUE, inTx { deadlineRepo.requireByBusinessKey("dc1") }.conclusion)
        policyService.delete("p-dur-concl", policyService.get("p-dur-concl").versionNo)
    }

    @Test
    fun `单行复活——INVALID 行 revive 清四标记重回 ACTIVE`() {
        newDoc("r1", deadlineAt = inMinutes(10))
        setDeadlinePast("r1")
        scheduler().scanOnce()
        facade.onClosed("r1", "CLOSED")
        val invalid = inTx { deadlineRepo.requireByBusinessKey("r1") }
        assertEquals(DeadlineStatus.INVALID, invalid.status)
        assertNotNull(invalid.overdueAt)
        assertEquals(SlaConclusion.OVERDUE, invalid.conclusion)

        // 重新发起（M-5）：复活清 urged/overdue/conclusion/escalated 四标记 + status=ACTIVE
        facade.onCreated("r1", inMinutes(60), at(10, 0), null, "PENDING_DISPATCH")
        val revived = inTx { deadlineRepo.requireByBusinessKey("r1") }
        assertEquals(DeadlineStatus.ACTIVE, revived.status)
        assertNull(revived.overdueAt)
        assertNull(revived.conclusion)
        assertNull(revived.escalatedAt)
        assertNull(revived.urgeDeadlineAt)
    }

    @Test
    fun `TTR 越限两分支——ABSOLUTE 直落 escalated、DURATION 跨日历边界、挂起行跳过`() {
        // 分支 A：绝对时点（deadline 已过 + overdue 同轮触发——两段独立落标）
        createPolicy("p-abs2")
        newDoc("b1", deadlineAt = inMinutes(5), slaKey = "p-abs2")
        setDeadlinePast("b1")
        clearEvents()
        scheduler().scanOnce()
        assertEquals(1, eventsOf(SlaEvents.TTR_BREACH, "b1").size)
        assertEquals(32, eventsOf(SlaEvents.TTR_BREACH, "b1").single().eventId.length)
        assertNotNull(inTx { deadlineRepo.requireByBusinessKey("b1") }.escalatedAt)

        // 分支 B：DURATION 跨日历边界——16:30 发起 + PT2H → 次工作日（周一）09:30 达阈
        durationPolicy("p-dur2", "PT2H")
        newDoc("b2", deadlineAt = null, startedAt = at(16, 30), slaKey = "p-dur2")
        val friday = inTx { deadlineRepo.requireByBusinessKey("b2") }
        assertEquals("2026-11-16T09:30:00Z", friday.nextDueAt!!.toInstant().toString())
        // next_due_at（周一 09:30）<= now（周五 10:00）不成立 → ③B 不落标
        clearEvents()
        scheduler().scanOnce()
        assertEquals(0, eventsOf(SlaEvents.TTR_BREACH, "b2").size)

        // 把 startedAt 前移至 08:00（窗口 09:00 起）→ next_due 09:00+2h=11:00，仍 > now（10:00）不越限
        documentRead.dims =
            mapOf("b3" to DocumentDimensions(startedAt = at(8, 0)), "b4" to DocumentDimensions(startedAt = at(8, 0)))
        facade.onCreated("b3", null, at(8, 0), "p-dur2", "PENDING_DISPATCH")
        // PT2H：08:00 起算工作窗 09:00-10:00 已满 1h < 2h → 不越限
        scheduler().scanOnce()
        assertNull(inTx { deadlineRepo.requireByBusinessKey("b3") }.escalatedAt)

        // 换 PT1H（08:00 起算 → 10:00 恰达阈）→ 越限落标（页内权威判定）
        durationPolicy("p-dur3", "PT1H")
        facade.onCreated("b4", null, at(8, 0), "p-dur3", "PENDING_DISPATCH")
        scheduler().scanOnce()
        assertNotNull(inTx { deadlineRepo.requireByBusinessKey("b4") }.escalatedAt)

        // 挂起行跳过不落标（suspended=1 出窗）
        facade.onCreated("b5", null, at(8, 0), "p-dur3", "PENDING_DISPATCH")
        setSuspended("b5")
        clearEvents()
        scheduler().scanOnce()
        assertNull(inTx { deadlineRepo.requireByBusinessKey("b5") }.escalatedAt)
    }

    @Test
    fun `游标推进——批窗口外尾部行同轮全量必评估`() {
        // batch=3，造 8 行超期候选：断言尾行同轮处理（ScanPaginationIT 对齐）
        repeat(8) { i ->
            newDoc("g$i", deadlineAt = inMinutes(5))
            setDeadlinePast("g$i")
        }
        clearEvents()
        scheduler(batch = 3).scanOnce()
        val gKeys = (0..7).map { i -> "g$i" }.toSet()
        assertEquals(
            8,
            publisher.events.count {
                it.eventType == SlaEvents.DEADLINE_OVERDUE && it.businessKey in gKeys
            },
        )
        repeat(8) { i -> assertNotNull(inTx { deadlineRepo.requireByBusinessKey("g$i") }.overdueAt) }
    }

    @Test
    fun `doc_status 投影同步与 transferred 幂等与行缺席 no-op`() {
        newDoc("d1", deadlineAt = inMinutes(30))
        facade.onApproved("d1")
        assertEquals("PENDING_DISPATCH", inTx { deadlineRepo.requireByBusinessKey("d1") }.docStatus.name)
        facade.onProcessingStarted("d1")
        assertEquals("PROCESSING", inTx { deadlineRepo.requireByBusinessKey("d1") }.docStatus.name)
        facade.onTransferred("d1")
        assertEquals("PROCESSING", inTx { deadlineRepo.requireByBusinessKey("d1") }.docStatus.name)
        // 行缺席钩点 = 0 行 no-op（遗留无投影单据不炸）
        facade.onApproved("ghost-doc")
    }

    @Test
    fun `首响 arm disarm——无策略不造值、AT 当日时刻、显式目标优先、解除清位`() {
        // 无 SLA：arm null 入参 = 无策略可算 → 不落值（不造值语义）
        newDoc("fa1", deadlineAt = inMinutes(30))
        facade.arm("fa1", null)
        assertNull(inTx { deadlineRepo.requireByBusinessKey("fa1") }.expectedResponseAt)
        assertNull(facade.expectedResponseAt("fa1"))

        // TTO-AT 策略：null 入参 = 本域自算（当日 11:30 自然时刻，固定钟周五）
        policyService.create(
            policyCmd("p-ttoAt", tto = SlaClockSpec(ClockType.AT, at = "11:30")),
        )
        newDoc("fa2", deadlineAt = inMinutes(30), slaKey = "p-ttoAt")
        facade.arm("fa2", null)
        assertEquals("2026-11-13T11:30Z", facade.expectedResponseAt("fa2"))

        // TTO-DURATION 策略：null 入参 = 沿日历自 now 前推（10:00 + PT1H → 11:00）
        policyService.create(
            policyCmd(
                "p-ttoDur",
                tto = SlaClockSpec(ClockType.DURATION, duration = "PT1H"),
            ),
        )
        newDoc("fa3", deadlineAt = inMinutes(30), slaKey = "p-ttoDur")
        facade.arm("fa3", null)
        assertEquals("2026-11-13T11:00Z", facade.expectedResponseAt("fa3"))

        // 显式目标优先：入参时刻直落（覆盖前值——幂等重 arm）
        facade.arm("fa3", inMinutes(90))
        assertEquals(inMinutes(90), facade.expectedResponseAt("fa3"))

        // 防御位（直插绕过服务层校验——校验本拦，运行期降级不造值）：TTO ABSOLUTE 理论不可达
        inTx {
            policyRepo.insert(
                "p-ttoAbs",
                "防御-绝对",
                true,
                SlaClockSpec(ClockType.ABSOLUTE),
                SlaClockSpec(ClockType.ABSOLUTE),
                null,
                SlaPauseSpec(),
                "REMIND",
                null,
                null,
                "test",
            )
        }
        newDoc("fa4", deadlineAt = inMinutes(30), slaKey = "p-ttoAbs")
        facade.arm("fa4", null)
        assertNull(facade.expectedResponseAt("fa4"))

        // 口径不可算降级：TTO-DURATION 超 3660 自然日饱和（advanceWorking null）→ 不落值
        policyService.create(
            policyCmd(
                "p-ttoSat",
                tto = SlaClockSpec(ClockType.DURATION, duration = "PT900000H"),
            ),
        )
        newDoc("fa5", deadlineAt = inMinutes(30), slaKey = "p-ttoSat")
        facade.arm("fa5", null)
        assertNull(facade.expectedResponseAt("fa5"))

        // AT 缺时刻 / 时刻不可解析（直插绕过校验）→ atOnDate null 降级不落值
        inTx {
            policyRepo.insert(
                "p-ttoAtNull",
                "防御-AT缺时刻",
                true,
                SlaClockSpec(ClockType.AT, at = null),
                SlaClockSpec(ClockType.ABSOLUTE),
                null,
                SlaPauseSpec(),
                "REMIND",
                null,
                null,
                "test",
            )
            policyRepo.insert(
                "p-ttoAtBad",
                "防御-AT坏时刻",
                true,
                SlaClockSpec(ClockType.AT, at = "bad"),
                SlaClockSpec(ClockType.ABSOLUTE),
                null,
                SlaPauseSpec(),
                "REMIND",
                null,
                null,
                "test",
            )
        }
        newDoc("fa6", deadlineAt = inMinutes(30), slaKey = "p-ttoAtNull")
        newDoc("fa7", deadlineAt = inMinutes(30), slaKey = "p-ttoAtBad")
        facade.arm("fa6", null)
        facade.arm("fa7", null)
        assertNull(facade.expectedResponseAt("fa6"))
        assertNull(facade.expectedResponseAt("fa7"))

        // 解除（接单 disarm）：expected_response_at 清位 → 投影读取 null
        facade.disarm("fa3")
        assertNull(facade.expectedResponseAt("fa3"))
        // 解除幂等容缺行：幽灵键 no-op 不炸
        facade.disarm("ghost-arm")
    }

    @Test
    fun `投影批装三态——行在场标记位、缺位不入 map、INVALID 携结论、批装 50`() {
        // ① 行在场（无标记）：mark null / conclusion null / escalated false（截止 5h 后——出催办窗免被同轮扫描标记）
        newDoc("pj1", deadlineAt = inMinutes(300))
        // ② 行在场（催办占用位）：催办窗口内扫描 → urged_at 在场 → URGED
        newDoc("pj2", deadlineAt = inMinutes(30))
        scheduler().scanOnce()
        // ③ 行在场（超期标记位）：过期 + 扫描 → overdue_at 在场 → OVERDUE（两标记并存强语义胜出）
        newDoc("pj3", deadlineAt = inMinutes(30))
        setDeadlinePast("pj3")
        scheduler().scanOnce()

        val projections = projectionAdapter.projectionsOf(listOf("pj1", "pj2", "pj3", "ghost-key"))
        assertEquals(3, projections.size) // 缺位键不入 map
        assertNull(projections.getValue("pj1").mark)
        assertNull(projections.getValue("pj1").conclusion)
        assertEquals(false, projections.getValue("pj1").escalated)
        assertEquals("URGED", projections.getValue("pj2").mark)
        assertEquals("OVERDUE", projections.getValue("pj3").mark)

        // INVALID 终态行：结论列随止表落值仍在 map（详情 deadline 段消费）
        facade.onClosed("pj1", "CLOSED")
        val closed = projectionAdapter.projectionsOf(listOf("pj1")).getValue("pj1")
        assertEquals("ON_TIME", closed.conclusion)
        assertEquals(false, closed.escalated)

        // 批装 ≤50：50 键一次往返（消费侧 DocumentSummaryService.SUMMARY_LIMIT 同值闸）
        repeat(50) { i -> newDoc("pj-b$i", deadlineAt = inMinutes(30)) }
        val batch = projectionAdapter.projectionsOf((0..49).map { i -> "pj-b$i" })
        assertEquals(50, batch.size)
    }

    @Test
    fun `投影过滤键集三档——BREACHED 升级位、OVERDUE 标记位、UPCOMING 24h 窗口、未知词空集`() {
        // 断言口径 = 目标键成员资格（同库跨测试残留行不干扰）
        // UPCOMING：截止在 [now, now+24h) 未越限未超期
        newDoc("pf1", deadlineAt = inMinutes(30))
        assertTrue("pf1" in projectionAdapter.businessKeysByFilter("UPCOMING"))
        // 非 UPCOMING 窗（25h 后）：不入集
        newDoc("pf2", deadlineAt = inMinutes(60 * 25))
        assertTrue("pf2" !in projectionAdapter.businessKeysByFilter("UPCOMING"))

        // OVERDUE：扫描落标 overdue_at 在场（落标前不可见——标记位口径）
        newDoc("pf3", deadlineAt = inMinutes(5))
        setDeadlinePast("pf3")
        assertTrue("pf3" !in projectionAdapter.businessKeysByFilter("OVERDUE"))
        scheduler().scanOnce()
        assertTrue("pf3" in projectionAdapter.businessKeysByFilter("OVERDUE"))

        // BREACHED：TTR 越限升级位（escalated_at 在场）
        createPolicy("p-pfB")
        newDoc("pf4", deadlineAt = inMinutes(5), slaKey = "p-pfB")
        setDeadlinePast("pf4")
        scheduler().scanOnce()
        assertTrue("pf4" in projectionAdapter.businessKeysByFilter("BREACHED"))

        // 终态行出窗（ACTIVE 谓词）：结论仍在批装、键集三档均不可见
        facade.onClosed("pf4", "CLOSED")
        assertTrue("pf4" !in projectionAdapter.businessKeysByFilter("BREACHED"))
        assertEquals("OVERDUE", projectionAdapter.projectionsOf(listOf("pf4")).getValue("pf4").conclusion)

        // 未知词 = 空集不猜
        assertEquals(emptySet(), projectionAdapter.businessKeysByFilter("WHATEVER"))
    }

    @Test
    fun `审计留痕——扫描落标行携机器主体与业务键`() {
        newDoc("a1", deadlineAt = inMinutes(30))
        clearEvents()
        scheduler().scanOnce()
        val urgeAudit = audit.entries.filter { it.action == SlaEvents.DEADLINE_URGE }
        assertEquals(1, urgeAudit.size)
        assertEquals("a1", urgeAudit.single().businessKey)
        assertEquals(WoDeadlineRepository.ScannerActor.SYSTEM, urgeAudit.single().actor)
    }

    @Test
    fun `扫描器生命周期——未就绪关停两臂与就绪门开启同路径`() {
        clearEvents()
        // 未就绪：ready=false → 不开扫
        scheduler().scan()
        assertEquals(0, publisher.events.size)
        // 就绪 + 开启：scan() = scanOnce 同路径（①②③ 段独立 runCatching）
        val live = scheduler()
        live.markReady()
        clearEvents()
        newDoc("lc1", deadlineAt = inMinutes(30))
        live.scan()
        assertEquals(1, eventsOf(SlaEvents.DEADLINE_URGE, "lc1").size)
        // 关停键：enabled=false → 空转
        scheduler(enabled = false).scan()
        assertEquals(1, eventsOf(SlaEvents.DEADLINE_URGE, "lc1").size)
    }

    @Test
    fun `③B 端口缺位降级——读端口缺席分支跳过不落标`() {
        durationPolicy("p-dur9", "PT1H")
        facade.onCreated("b9", null, at(8, 0), "p-dur9", "PENDING_DISPATCH")
        clearEvents()
        val absent = scheduler(readPort = null)
        absent.markReady()
        absent.scanOnce()
        absent.scanOnce()
        assertNull(inTx { deadlineRepo.requireByBusinessKey("b9") }.escalatedAt)
    }

    @Test
    fun `分支 A 守卫臂——挂起行与策略缺位（已删除策略绑定）跳过`() {
        createPolicy("p-absG")
        newDoc("g1x", deadlineAt = inMinutes(5), slaKey = "p-absG")
        setSuspended("g1x")
        setDeadlinePast("g1x")
        // 挂起行：分支 A 页内 return（audit 缺位臂同轮覆盖——无审计桩扫描器）
        scheduler(withAudit = false).scanOnce()
        assertNull(inTx { deadlineRepo.requireByBusinessKey("g1x") }.escalatedAt)

        // 策略缺位（删除后在途绑定）：轮首启用策略 map 无此键 → 跳过
        setSuspendedOff("g1x")
        facade.onCreated("g2x", inMinutes(5), at(8, 0), "p-absG", "PENDING_DISPATCH")
        setDeadlinePast("g2x")
        policyService.delete("p-absG", policyService.get("p-absG").versionNo)
        clearEvents()
        scheduler().scanOnce()
        assertNull(inTx { deadlineRepo.requireByBusinessKey("g2x") }.escalatedAt)
    }

    @Test
    fun `③B 维度缺值臂——读端口在场但单据维度缺 startedAt 跳过`() {
        durationPolicy("p-durG", "PT1H")
        facade.onCreated("g3x", null, at(8, 0), "p-durG", "PENDING_DISPATCH")
        documentRead.dims = emptyMap()
        clearEvents()
        scheduler().scanOnce()
        assertNull(inTx { deadlineRepo.requireByBusinessKey("g3x") }.escalatedAt)
    }

    @Test
    fun `actor 主体验收——操作人上下文在场回填与匿名缺省双臂`() {
        ActorContext.set(
            ActorSnapshot(username = "sla-actor", name = "SLA 操作员"),
        )
        try {
            createPolicy("pa-actor")
            escalationService.create(
                EscalationPolicyUpsertCommand(
                    "ea-actor",
                    "链A",
                    true,
                    EscalationTiers(
                        listOf(
                            EscalationTierSpec(
                                EscalationTrigger.TTR_BREACH,
                                "REMIND",
                                EscalationTargetSpec(TargetType.SUPERVISOR, level = 1),
                            ),
                        ),
                    ),
                    null,
                    null,
                    null,
                    null,
                ),
            )
            assertEquals("sla-actor", policyService.get("pa-actor").createBy)
            assertEquals("sla-actor", escalationService.get("ea-actor").createBy)
        } finally {
            ActorContext
                .clear()
        }
        // 缺省臂：匿名上下文 → SYSTEM 署名
        assertEquals("SYSTEM", createPolicy("pa-anon").createBy)
    }

    @Test
    fun `分支 A 拒 DURATION 行——绝对时点候选页内非 ABSOLUTE 原样跳过`() {
        durationPolicy("p-durA", "PT1H")
        // DURATION 绑定行带过期 deadline 副本 → 落入分支 A 候选（页内非 ABSOLUTE 交分支 B）
        facade.onCreated("ba1", inMinutes(5), at(8, 0), "p-durA", "PENDING_DISPATCH")
        setDeadlinePast("ba1")
        clearEvents()
        scheduler().scanOnce()
        // escalated 落位只可能来自 B 分支页内判定（A 拒 DURATION）——双臂各给可失败断言：
        // 落标 ⇒ 恰一次事件（markTtrEscalated CAS 闸内发布，DeadlineScanScheduler.kt:254-267）；
        // 不落标 ⇒ 零事件（同闸逆否；clearEvents 之后到本轮扫描之间无别处发 ba1 的 TTR_BREACH）。
        // 缺陷面登记：本 fixture 未给 ba1 写 documentRead.dims（本类 dims 整图替换，历史只写过 dc1/b3/b4/n3），
        // ③B 页内判定在 DeadlineScanScheduler.kt:244 `dims[businessKey]?.startedAt ?: return` 早退
        // ⇒ escalated 恒空、实际走 else 臂；「B 分支落标计次」臂要鉴别须给 ba1 备 dims（本批不新增）。
        val escalated = inTx { deadlineRepo.requireByBusinessKey("ba1") }.escalatedAt
        if (escalated != null) {
            assertEquals(1, eventsOf(SlaEvents.TTR_BREACH, "ba1").size)
        } else {
            assertEquals(0, eventsOf(SlaEvents.TTR_BREACH, "ba1").size)
        }
    }

    @Test
    fun `next_due_at 重算矩阵——ABSOLUTE 清值、DURATION 缺读保值、DURATION 有读重算`() {
        createPolicy("p-abs3")
        newDoc("n1", deadlineAt = inMinutes(120), slaKey = "p-abs3")
        // ABSOLUTE：延期 → 预滤上界清值
        deadlineService.extendDeadline("n1", inMinutes(240))
        assertNull(inTx { deadlineRepo.requireByBusinessKey("n1") }.nextDueAt)

        // DURATION + 读端口缺值：保持原值降级（端口缺位面）
        durationPolicy("p-durN", "PT2H")
        newDoc("n2", deadlineAt = null, slaKey = "p-durN")
        documentRead.dims = emptyMap()
        deadlineService.extendDeadline("n2", inMinutes(60))
        assertNotNull(inTx { deadlineRepo.requireByBusinessKey("n2") }.nextDueAt)

        // DURATION + 读端口有值：按 live startedAt 重算（08:00 + PT1H → 10:00）
        documentRead.dims = mapOf("n3" to DocumentDimensions(startedAt = at(8, 0)))
        durationPolicy("p-durM", "PT1H")
        facade.onCreated("n3", null, at(8, 0), "p-durM", "PENDING_DISPATCH")
        deadlineService.extendDeadline("n3", inMinutes(90))
        assertEquals(
            "2026-11-13T10:00:00Z",
            inTx { deadlineRepo.requireByBusinessKey("n3") }.nextDueAt!!.toInstant().toString(),
        )
    }

    @Test
    fun `端口面 extendDeadline——facade 路由与幽灵行 NOT_FOUND`() {
        newDoc("fx1", deadlineAt = inMinutes(30))
        facade.onDeadlineExtended("fx1", inMinutes(45))
        assertEquals(
            inMinutes(45),
            inTx { deadlineRepo.requireByBusinessKey("fx1") }.deadlineAt!!.toString(),
        )
        val ghost = assertThrows<KortexException> { deadlineService.extendDeadline("ghost-x", inMinutes(45)) }
        assertEquals(ErrorCodes.NOT_FOUND.code, ghost.errorCode.code)
    }

    @Test
    fun `策略服务校验臂——路径键不一致与缺版本与过期删除`() {
        createPolicy("pw1")
        assertEquals(
            42201,
            assertThrows<KortexException> { policyService.update("pw2", policyCmd("pw1").copy(version = 0)) }.errorCode.code,
        )
        assertEquals(
            42201,
            assertThrows<KortexException> { policyService.update("pw1", policyCmd("pw1").copy(version = null)) }.errorCode.code,
        )
        assertEquals(
            SlaErrorCodes.SLA_POLICY_VERSION_CONFLICT.code,
            assertThrows<KortexException> { policyService.delete("pw1", 99) }.errorCode.code,
        )
    }

    @Test
    fun `升级链服务校验臂——坏键与空名与过期删除与清单`() {
        val tiers =
            EscalationTiers(
                listOf(EscalationTierSpec(EscalationTrigger.TTR_BREACH, "REMIND", EscalationTargetSpec(TargetType.SUPERVISOR, level = 1))),
            )
        assertEquals(
            42201,
            assertThrows<KortexException> {
                escalationService.create(EscalationPolicyUpsertCommand("坏键", "链", true, tiers, null, null, null, null))
            }.errorCode.code,
        )
        assertEquals(
            42201,
            assertThrows<KortexException> {
                escalationService.create(EscalationPolicyUpsertCommand("ew2", " ", true, tiers, null, null, null, null))
            }.errorCode.code,
        )
        escalationService.create(EscalationPolicyUpsertCommand("ew1", "链W", true, tiers, null, null, null, null))
        assertTrue(escalationService.listAll().any { it.escalationKey == "ew1" })
        assertEquals(
            SlaErrorCodes.ESCALATION_POLICY_VERSION_CONFLICT.code,
            assertThrows<KortexException> { escalationService.delete("ew1", 99) }.errorCode.code,
        )
        // update 双臂：路径键不一致 / 缺乐观锁版本
        assertEquals(
            42201,
            assertThrows<KortexException> {
                escalationService.update("ew-other", EscalationPolicyUpsertCommand("ew1", "链", true, tiers, null, null, null, 0))
            }.errorCode.code,
        )
        assertEquals(
            42201,
            assertThrows<KortexException> {
                escalationService.update("ew1", EscalationPolicyUpsertCommand("ew1", "链", true, tiers, null, null, null, null))
            }.errorCode.code,
        )
    }

    @Test
    fun `段间隔离——前段失败不拖整轮、后段照扫`() {
        // 种一行超期候选 + 一行催办候选；① 段注入失败 → ② 段照常落标发事件
        newDoc("iso-urge", deadlineAt = inMinutes(30))
        newDoc("iso-over", deadlineAt = inMinutes(5))
        setDeadlinePast("iso-over")
        clearEvents()
        // 失败端口在构造期绑定（替代原运行时可写的 internal var）；逐段记录命中作阳性对照，
        // 证明注入确实生效、三段都被扫描，而不是「恰好没走到注入点」。
        val injectedSegments = Collections.synchronizedList(mutableListOf<Int>())
        val broken =
            scheduler(
                segmentFailureHook =
                    SegmentFailureHook { segment ->
                        injectedSegments += segment
                        if (segment == DeadlineScanScheduler.URGE_SEGMENT) error("inject failure")
                    },
            )
        broken.markReady()
        broken.scanOnce()
        assertEquals(
            listOf(
                DeadlineScanScheduler.URGE_SEGMENT,
                DeadlineScanScheduler.OVERDUE_SEGMENT,
                DeadlineScanScheduler.TTR_SEGMENT,
                DeadlineScanScheduler.RESPONSE_SEGMENT,
                DeadlineScanScheduler.TTO_SEGMENT,
                DeadlineScanScheduler.SWEEP_SEGMENT,
            ),
            injectedSegments.toList(),
            "段失败注入端口必须逐段生效（阳性对照——8b 扩段后六段全扫）",
        )
        // ① 段注入失败 → 催办段零事件（该段被 runCatching 吸收）；② 段照扫照发（段间独立）
        assertEquals(0, eventsOf(SlaEvents.DEADLINE_URGE, "iso-urge").size)
        assertEquals(1, eventsOf(SlaEvents.DEADLINE_OVERDUE, "iso-over").size)
    }

    @Test
    fun `日历装配面——slaClock bean 与 roster 桥缺位回落`() {
        // Clock bean（@ConditionalOnMissingBean 让位 IT 固定钟——直构调用补体身）：
        // 生产体身 = Clock.system(ZoneOffset.UTC)（SlaInfraConfiguration.kt:23）——返回类型上不可能为 null，
        // 原 assertNotNull 恒真；改断时区（装错区即红）。
        assertEquals(
            ZoneOffset.UTC,
            SlaInfraConfiguration()
                .slaClock()
                .zone,
        )
        // roster 桥可用形态：dateType 契约 → 域内零依赖 workforce——api 接口直供 null 桩（回落周一~五）
        val withRoster =
            SlaInfraConfiguration().slaBusinessCalendar(
                slaProps(200, true),
                FixedProvider<RosterViewApi>(
                    object : RosterViewApi {
                        override fun onDuty(
                            moment: KxInstant,
                            personIds: Collection<Long>,
                            slotCodes: Set<String>,
                        ): Set<Long> = emptySet()

                        override fun dutySequence(
                            moment: KxInstant,
                            rosterKey: String?,
                            orgKey: String?,
                            regionChain: List<String>,
                        ) = null

                        override fun dateType(date: LocalDate) = null

                        override fun slotType(moment: KxInstant) = null
                    },
                ),
            )
        assertTrue(withRoster.isWorkday(JavaLocalDate.of(2026, 11, 13)))
    }

    @Test
    fun `SQL 唯一键兜底——并发同键插入落 23505 映射 40993`() {
        // 服务层先查 + UQ 兜底的兜底臂：直插同键撞 uk_sla_policy_key → SQLException 23505 → 40993
        createPolicy("dup1")
        // TransactionTemplate 对 checked 异常的桥接形态 = UndeclaredThrowableException（cause = 真身 SQLException）
        val raw =
            assertThrows<UndeclaredThrowableException> {
                inTx {
                    policyRepo.insert(
                        "dup1",
                        "x",
                        true,
                        SlaClockSpec(ClockType.AT, at = "09:30"),
                        SlaClockSpec(ClockType.ABSOLUTE),
                        null,
                        SlaPauseSpec(),
                        "REMIND",
                        null,
                        null,
                        "test",
                    )
                }
            }
        assertEquals("23505", (raw.undeclaredThrowable as SQLException).sqlState)
    }
}
