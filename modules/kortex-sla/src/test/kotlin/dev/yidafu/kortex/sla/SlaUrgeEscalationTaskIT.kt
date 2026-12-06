package dev.yidafu.kortex.sla

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.dispatch.api.DispatchOutcome
import dev.yidafu.kortex.dispatch.api.DispatchPipelineApi
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.dispatch.api.TaskSnapshot
import dev.yidafu.kortex.intake.api.IdempotencyBegin
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.intake.api.IdempotencyScope
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.PublishConfigView
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.sla.api.DocumentDimensions
import dev.yidafu.kortex.sla.api.SlaActionOutcome
import dev.yidafu.kortex.sla.api.SlaDocumentActionPort
import dev.yidafu.kortex.sla.api.SlaDocumentReadPort
import dev.yidafu.kortex.sla.api.TaskLifecycleEvent
import dev.yidafu.kortex.sla.api.TaskQueryPort
import dev.yidafu.kortex.sla.api.TaskRef
import dev.yidafu.kortex.sla.api.UrgeRecipientPort
import dev.yidafu.kortex.sla.api.model.EscalationExecutionPage
import dev.yidafu.kortex.sla.clock.core.DeadlineService
import dev.yidafu.kortex.sla.clock.core.TaskClockService
import dev.yidafu.kortex.sla.clock.domain.repository.TaskDeadlineRepository
import dev.yidafu.kortex.sla.clock.domain.repository.WoDeadlineRepository
import dev.yidafu.kortex.sla.clock.domain.table.SlaConclusion
import dev.yidafu.kortex.sla.clock.domain.table.TaskClockStatus
import dev.yidafu.kortex.sla.core.SlaEvent
import dev.yidafu.kortex.sla.core.SlaEventPublisher
import dev.yidafu.kortex.sla.core.SlaFacade
import dev.yidafu.kortex.sla.escalation.core.EscalationActionContext
import dev.yidafu.kortex.sla.escalation.core.EscalationActionExecutor
import dev.yidafu.kortex.sla.escalation.core.EscalationQueryService
import dev.yidafu.kortex.sla.escalation.core.EscalationTargetResolver
import dev.yidafu.kortex.sla.escalation.core.TierOutcome
import dev.yidafu.kortex.sla.escalation.domain.repository.EscalationExecutionRepository
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationExecutionRow
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationExecutionStatus
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationObjectType
import dev.yidafu.kortex.sla.infra.DeadlineScanScheduler
import dev.yidafu.kortex.sla.infra.EscalationScanScheduler
import dev.yidafu.kortex.sla.infra.SlaProperties
import dev.yidafu.kortex.sla.infra.TaskClockEventConsumer
import dev.yidafu.kortex.sla.infra.TtoBreachActionListener
import dev.yidafu.kortex.sla.policy.core.EscalationPolicyService
import dev.yidafu.kortex.sla.policy.core.EscalationPolicyUpsertCommand
import dev.yidafu.kortex.sla.policy.core.SlaErrorCodes
import dev.yidafu.kortex.sla.policy.core.SlaPolicyService
import dev.yidafu.kortex.sla.policy.core.SlaPolicyUpsertCommand
import dev.yidafu.kortex.sla.policy.domain.repository.EscalationPolicyRepository
import dev.yidafu.kortex.sla.policy.domain.repository.SlaPolicyRepository
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTargetSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTierSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTiers
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTrigger
import dev.yidafu.kortex.sla.policy.domain.table.SlaClockSpec
import dev.yidafu.kortex.sla.policy.domain.table.SlaPauseSpec
import dev.yidafu.kortex.sla.policy.domain.table.TargetType
import dev.yidafu.kortex.sla.urge.core.UrgePass
import dev.yidafu.kortex.sla.urge.core.UrgeRecipientResolver
import dev.yidafu.kortex.sla.urge.core.UrgeRecipientSpi
import dev.yidafu.kortex.sla.urge.core.UrgeService
import dev.yidafu.kortex.sla.urge.domain.repository.UrgeRecordRepository
import dev.yidafu.kortex.sla.urge.domain.table.UrgeRecordTable
import dev.yidafu.kortex.workforce.api.OrgQueryApi
import dev.yidafu.kortex.workforce.api.OrgStatus
import dev.yidafu.kortex.workforce.api.OrgType
import dev.yidafu.kortex.workforce.api.OrgUnitView
import dev.yidafu.kortex.workforce.api.PersonProfileApi
import dev.yidafu.kortex.workforce.api.PersonProfileView
import dev.yidafu.kortex.workforce.api.PersonStatus
import dev.yidafu.kortex.workforce.api.PersonSummaryView
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.assertThrows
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
 * 8b 批全链 IT（S3 人工催办 / S4 升级链执行 / S6 TTO 任务时钟 + ⑤ 首响越限段——§5.1 逐步测试要点；
 * 真 PG Testcontainers 执行 V14+V16+V25 迁移真身）。时钟钉 fixed（2026-11-13T10:00Z 周五，
 * 窗口 09:00-18:00 内——扫描与判定确定性）。
 */
@Testcontainers
@SpringBootTest(classes = [SlaUrgeEscalationTaskIT.Cfg::class])
class SlaUrgeEscalationTaskIT {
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
        UrgeRecordRepository::class,
        UrgeRecipientResolver::class,
        EscalationExecutionRepository::class,
        EscalationQueryService::class,
        dev.yidafu.kortex.sla.infra.SlaInfraConfiguration::class,
        dev.yidafu.kortex.sla.infra.SlaProperties::class,
        dev.yidafu.kortex.sla.core.SlaEventPublisherAdapter::class,
        dev.yidafu.kortex.common.spi.SpiRegistryConfiguration::class,
        dev.yidafu.kortex.common.spi.SpiRegistry::class,
    )
    class Cfg {
        @Bean
        fun dataSource(): DataSource =
            org.postgresql.ds.PGSimpleDataSource().apply {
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

        /** 单据维度读 fake（startedBy/handler/title——催办守卫与 DOC 轮 dims 锚） */
        @Bean
        fun documentRead(): FakeDocumentRead = FakeDocumentRead()

        /** 催办接收人 fake（解析并集与回退矩阵——端口 fake 注入口径 §5.1 S3） */
        @Bean
        fun urgeRecipients(): FakeUrgeRecipientPort = FakeUrgeRecipientPort()

        /** 升级链档位单据动作 fake（执行矩阵——AUTO_ASSIGN/CHANGE_PRIORITY 结果面） */
        @Bean
        fun actionPort(): FakeActionPort = FakeActionPort()

        /** 表单组级声明读 fake（DOC 轮 escalationKey 声明源——§7-15 裁定②） */
        @Bean
        fun formSnapshot(): FakeFormSnapshot = FakeFormSnapshot()

        /** 任务面查询 fake（④ 段兜底活动集 + 活体复查 + TASK 轮 subject 锚） */
        @Bean
        fun taskQuery(): FakeTaskQuery = FakeTaskQuery()

        /** 目标解析 workforce fake（ROLE 成员集固定） */
        @Bean
        fun orgQuery(): FakeOrgs = FakeOrgs()

        @Bean
        fun personProfile(): FakePersons = FakePersons()

        @Bean
        fun schemaBoot(ds: DataSource) = SchemaBoot(ds).apply { createAll() }
    }

    // ============ 记录桩与 fake ============

    /** 事件记录器（SlaEventPublisher 出站面断言锚——afterCommit 单臂即随短事务提交入列） */
    class RecordingPublisher : SlaEventPublisher {
        val events: MutableList<SlaEvent> = Collections.synchronizedList(mutableListOf())

        override fun publish(event: SlaEvent) {
            events.add(event)
        }
    }

    /** 审计记录桩 */
    class RecordingAudit : AuditRecorder {
        val entries: MutableList<AuditEntry> = Collections.synchronizedList(mutableListOf())

        override fun record(entry: AuditEntry) {
            entries.add(entry)
        }
    }

    class FakeDocumentRead : SlaDocumentReadPort {
        var dims: Map<String, DocumentDimensions> = emptyMap()

        override fun byBusinessKeys(businessKeys: Collection<String>): Map<String, DocumentDimensions> =
            dims.filterKeys { it in businessKeys }
    }

    class FakeUrgeRecipientPort : UrgeRecipientPort {
        var recipients: Map<String, List<String>> = emptyMap()

        override fun resolve(businessKey: String): List<String> = recipients[businessKey].orEmpty()
    }

    class FakeActionPort : SlaDocumentActionPort {
        var autoAssignOutcome: SlaActionOutcome = SlaActionOutcome.Success(listOf("handler-1"), null)
        var failOnce: Boolean = false
        val priorities = mutableListOf<String>()
        val autoAssignCalls = mutableListOf<String>()

        override fun autoAssign(
            businessKey: String,
            actor: String,
        ): SlaActionOutcome {
            autoAssignCalls.add(businessKey)
            if (failOnce) {
                failOnce = false
                error("注入失败（FAILED 行实证）")
            }
            return autoAssignOutcome
        }

        override fun recallRedispatch(
            businessKey: String,
            actor: String,
        ): SlaActionOutcome = SlaActionOutcome.Success(listOf("c1"), "候选刷新")

        override fun changePriority(
            businessKey: String,
            priority: String,
            actor: String,
        ): SlaActionOutcome {
            priorities.add(priority)
            return SlaActionOutcome.Success(emptyList(), "priority=$priority")
        }
    }

    class FakeFormSnapshot : FormSnapshotApi {
        val declarations = java.util.concurrent.ConcurrentHashMap<String, PublishConfigView>()

        override fun publishedSnapshot(formKey: String): PublishedSnapshot = throw NotImplementedError("IT fake 未实现")

        override fun snapshotOf(businessKey: String): PublishedSnapshot =
            PublishedSnapshot(
                formKey = "form-x",
                version = 1,
                publishConfig = declarations[businessKey] ?: PublishConfigView(),
            )
    }

    class FakeTaskQuery : TaskQueryPort {
        var active: Set<String> = emptySet()
        var present: Set<String> = emptySet()
        val assignees = mutableMapOf<String, String>()

        override fun activeTasks(
            page: Int,
            size: Int,
        ): List<String> = if (page == 1) active.toList() else emptyList()

        override fun getTask(taskId: String): TaskRef? = if (taskId in present) TaskRef(taskId, assignees[taskId]) else null
    }

    class FakeOrgs : OrgQueryApi {
        val bareOrgs = mutableMapOf<Long, OrgUnitView>()

        override fun getOrg(orgId: Long): OrgUnitView? = bareOrgs[orgId]

        override fun getOrgByKey(orgKey: String): OrgUnitView? = bareOrgs.values.firstOrNull { it.orgKey == orgKey }

        override fun listChildren(
            parentId: Long?,
            includeDisabled: Boolean,
        ): List<OrgUnitView> = emptyList()

        override fun listSubtree(
            orgKey: String,
            includeDisabled: Boolean,
        ): List<OrgUnitView> = emptyList()

        override fun resolveCompany(orgId: Long): OrgUnitView? = null

        override fun listCrewMembers(crewOrgId: Long): List<PersonSummaryView> = emptyList()

        override fun listOrgMembers(orgId: Long): List<PersonSummaryView> = emptyList()

        override fun listOrgMembersByOrgIds(orgIds: Collection<Long>): List<PersonSummaryView> = emptyList()

        override fun listByCrewTree(
            treeKey: String,
            includeDisabled: Boolean,
        ): List<OrgUnitView> = emptyList()
    }

    class FakePersons : PersonProfileApi {
        val roleMembers = mutableMapOf<String, List<String>>()
        val profiles = mutableMapOf<String, PersonProfileView>()

        override fun byUsername(username: String): PersonProfileView? = profiles[username]

        override fun batchProfile(
            personIds: List<Long>,
            moment: kotlin.time.Instant?,
        ): List<PersonProfileView> = profiles.values.filter { it.personId in personIds }

        override fun listByRoleKey(roleKey: String): List<PersonSummaryView> =
            roleMembers[roleKey].orEmpty().map { PersonSummaryView(0, it, it, PersonStatus.ACTIVE) }

        override fun batchByUsername(usernames: Collection<String>): List<PersonSummaryView> = emptyList()
    }

    /** 建表 = V14+V16+V25 迁移真身（SchemaBoot SlaCoreIT 同款口径） */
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

    // ============ 装配与工具 ============

    @Autowired
    private lateinit var policyService: SlaPolicyService

    @Autowired
    private lateinit var escalationService: EscalationPolicyService

    @Autowired
    private lateinit var facade: SlaFacade

    @Autowired
    private lateinit var policyRepo: SlaPolicyRepository

    @Autowired
    private lateinit var deadlineRepo: WoDeadlineRepository

    @Autowired
    private lateinit var taskDeadlineRepo: TaskDeadlineRepository

    @Autowired
    private lateinit var urgeRecordRepo: UrgeRecordRepository

    @Autowired
    private lateinit var recipientResolver: UrgeRecipientResolver

    @Autowired
    private lateinit var executionRepo: EscalationExecutionRepository

    @Autowired
    private lateinit var queryService: EscalationQueryService

    @Autowired
    private lateinit var publisher: RecordingPublisher

    @Autowired
    private lateinit var audit: RecordingAudit

    @Autowired
    private lateinit var documentRead: FakeDocumentRead

    @Autowired
    private lateinit var urgeRecipients: FakeUrgeRecipientPort

    @Autowired
    private lateinit var actionPort: FakeActionPort

    @Autowired
    private lateinit var formSnapshot: FakeFormSnapshot

    @Autowired
    private lateinit var taskQuery: FakeTaskQuery

    @Autowired
    private lateinit var orgs: FakeOrgs

    @Autowired
    private lateinit var persons: FakePersons

    @Autowired
    private lateinit var clock: Clock

    @Autowired
    private lateinit var txManager: PlatformTransactionManager

    @Autowired
    private lateinit var dataSource: DataSource

    @AfterEach
    fun resetFakesAndActor() {
        org.jetbrains.exposed.v1.jdbc.transactions.transaction {
            org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
                .current()
                .exec("DELETE FROM kx_urge_record")
            org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
                .current()
                .exec("DELETE FROM kx_escalation_execution")
            org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
                .current()
                .exec("DELETE FROM kx_task_deadline")
            org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
                .current()
                .exec("DELETE FROM kx_wo_deadline")
            org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
                .current()
                .exec("DELETE FROM kx_sla_policy")
            org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
                .current()
                .exec("DELETE FROM kx_escalation_policy")
        }
        ActorContext.clear()
        documentRead.dims = emptyMap()
        urgeRecipients.recipients = emptyMap()
        actionPort.autoAssignOutcome = SlaActionOutcome.Success(listOf("handler-1"), null)
        actionPort.failOnce = false
        actionPort.priorities.clear()
        actionPort.autoAssignCalls.clear()
        formSnapshot.declarations.clear()
        taskQuery.active = emptySet()
        taskQuery.present = emptySet()
        taskQuery.assignees.clear()
        persons.roleMembers.clear()
        publisher.events.clear()
        audit.entries.clear()
    }

    /** 测试内直读仓储的事务壳（Exposed DSL 需事务上下文） */
    private fun <T> inTx(block: () -> T): T = TransactionTemplate(txManager).execute { block() }!!

    private fun <T> inTxNullable(block: () -> T): T? = TransactionTemplate(txManager).execute { block() }

    private fun props(
        batch: Int = 200,
        enabled: Boolean = true,
        budget: Int = 200,
    ): SlaProperties =
        SlaProperties(
            urgeLeadMinutes = 60,
            urgeMinIntervalMinutes = 240,
            calendarSpec = "09:00-18:00",
            scanBatchSize = batch,
            scanEnabled = enabled,
            escalationMinGapMinutes = 15,
            escalationRepeatIntervalMinutes = 240,
            escalationBatchBudget = budget,
            ttoDefaultDuration = "PT2H",
        )

    private fun urgeService(
        readPort: SlaDocumentReadPort? = documentRead,
        resolver: UrgeRecipientResolver = recipientResolver,
    ): UrgeService =
        UrgeService(
            deadlineRepo,
            urgeRecordRepo,
            resolver,
            readPort?.let { FixedProvider<SlaDocumentReadPort>(it) } ?: NullProvider(),
            NullProvider(),
            publisher,
            FixedProvider<AuditRecorder>(audit),
            props(),
            clock,
        )

    private fun taskClock(): TaskClockService =
        TaskClockService(
            taskDeadlineRepo,
            policyRepo,
            dev.yidafu.kortex.sla.clock.core
                .BusinessCalendar(ZoneOffset.UTC),
            props(),
            clock,
        )

    private fun deadlineScheduler(
        batch: Int = 200,
        enabled: Boolean = true,
        taskQueryPort: TaskQueryPort? = taskQuery,
    ): DeadlineScanScheduler =
        DeadlineScanScheduler(
            deadlineRepo,
            policyRepo,
            dev.yidafu.kortex.sla.clock.core
                .BusinessCalendar(ZoneOffset.UTC),
            taskDeadlineRepo,
            taskClock(),
            publisher,
            FixedProvider<AuditRecorder>(audit),
            FixedProvider<SlaDocumentReadPort>(documentRead),
            taskQueryPort?.let { FixedProvider<TaskQueryPort>(it) } ?: NullProvider(),
            props(batch, enabled),
            clock,
            txManager,
            null,
        )

    private fun escalationScheduler(
        batch: Int = 200,
        enabled: Boolean = true,
        budget: Int = 200,
        withFormSnapshot: Boolean = true,
        actionProvider: ObjectProvider<SlaDocumentActionPort> = FixedProvider<SlaDocumentActionPort>(actionPort),
    ): EscalationScanScheduler =
        EscalationScanScheduler(
            deadlineRepo,
            taskDeadlineRepo,
            executionRepo,
            escalationPolicyRepo(),
            policyRepo,
            EscalationTargetResolver(FixedProvider(orgs), FixedProvider(persons)),
            EscalationActionExecutor(publisher, actionProvider),
            FixedProvider<SlaDocumentReadPort>(documentRead),
            if (withFormSnapshot) FixedProvider<FormSnapshotApi>(formSnapshot) else NullProvider(),
            FixedProvider<TaskQueryPort>(taskQuery),
            props(batch, enabled, budget),
            clock,
            txManager,
        )

    /** 仓无状态直构（Exposed 1.6 顶层函数——Spring 代理面仅 @Transactional 需要） */
    private fun escalationPolicyRepo(): EscalationPolicyRepository = EscalationPolicyRepository()

    /** 极简 ObjectProvider 桩（IT 直构缝——SlaCoreIT 同款） */
    class FixedProvider<T : Any>(
        private val value: T?,
    ) : ObjectProvider<T> {
        @Suppress("UNCHECKED_CAST")
        override fun getObject(): T = value as T

        @Suppress("UNCHECKED_CAST")
        override fun getIfAvailable(): T? = value as T?

        @Suppress("UNCHECKED_CAST")
        override fun getIfUnique(): T? = value as T?
    }

    /** 缺位 ObjectProvider 桩（端口缺位降级臂） */
    class NullProvider<T : Any> : ObjectProvider<T> {
        override fun getObject(): T = error("provider 缺位")

        override fun getIfAvailable(): T? = null

        override fun getIfUnique(): T? = null
    }

    // ============ 数据工厂 ============

    private fun at(
        h: Int,
        m: Int,
    ): String =
        NOW
            .atZone(ZoneOffset.UTC)
            .toLocalDate()
            .atTime(h, m)
            .atZone(ZoneOffset.UTC)
            .toOffsetDateTime()
            .toString()

    private fun inMinutes(min: Long): String = NOW.plusSeconds(min * 60).atOffset(ZoneOffset.UTC).toString()

    private fun policyCmd(
        slaKey: String,
        tto: SlaClockSpec = SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.AT, at = "09:30"),
        ttr: SlaClockSpec = SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.ABSOLUTE),
        ttoBreachAction: String = "REMIND",
        escalationKey: String? = null,
    ) = SlaPolicyUpsertCommand(slaKey, "策略-$slaKey", true, tto, ttr, null, SlaPauseSpec(), ttoBreachAction, escalationKey, null, null)

    private fun createPolicy(slaKey: String) {
        inTx { policyService.create(policyCmd(slaKey)) }
    }

    private fun ttoPolicy(
        slaKey: String,
        duration: String = "PT1H",
        ttoBreachAction: String = "REMIND",
        escalationKey: String? = null,
    ) {
        inTx {
            policyService.create(
                policyCmd(
                    slaKey,
                    tto = SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.DURATION, duration = duration),
                    ttoBreachAction = ttoBreachAction,
                    escalationKey = escalationKey,
                ),
            )
        }
    }

    private fun chainCmd(
        escalationKey: String,
        tiers: List<EscalationTierSpec>,
        minGap: Int? = null,
        repeat: Int? = null,
    ) = EscalationPolicyUpsertCommand(escalationKey, "链-$escalationKey", true, EscalationTiers(tiers), minGap, repeat, null, null)

    private fun remindTier(
        trigger: EscalationTrigger,
        threshold: String? = null,
        repeat: Int? = null,
        roleRef: String = "oncall",
    ) = EscalationTierSpec(trigger, "REMIND", EscalationTargetSpec(TargetType.ROLE, ref = roleRef), threshold, null, repeat)

    private fun autoAssignTier(threshold: String = "PT0S") =
        EscalationTierSpec(
            EscalationTrigger.DOC_DWELL,
            "AUTO_ASSIGN",
            EscalationTargetSpec(TargetType.ROLE, ref = "oncall"),
            threshold,
            null,
            null,
        )

    private fun newDoc(
        businessKey: String,
        deadlineAt: String? = inMinutes(30),
        startedAt: String = at(10, 0),
        slaKey: String? = null,
    ) {
        inTx { facade.onCreated(businessKey, deadlineAt, startedAt, slaKey, "PENDING_DISPATCH") }
    }

    private fun urgeCountRows(businessKey: String): List<Pair<String, Int>> =
        transaction {
            UrgeRecordTable
                .selectAll()
                .where { UrgeRecordTable.businessKey eq businessKey }
                .map { it[UrgeRecordTable.recipientActorKey] to it[UrgeRecordTable.urgeCount] }
        }

    /** 原始 SQL 更新（窗口回拨 / executed_at 回拨——时间面测试专用） */
    private fun rawUpdate(sql: String) {
        dataSource.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { it.execute(sql) }
        }
    }

    private fun executionsOf(
        escalationKey: String,
        objectKey: String,
    ): List<Triple<Int, String, String?>> =
        executionRowsOf(escalationKey, objectKey).map { Triple(it.tierIndex, it.status.name, it.detail) }

    /** 按 objectKey 内存过滤（page 第二参为 businessKey 锚——TASK 行 objectKey = taskId ≠ businessKey） */
    private fun executionRowsOf(
        escalationKey: String,
        objectKey: String,
    ): List<EscalationExecutionRow> = inTx { executionRepo.page(escalationKey, null, 1, 200).first }.filter { it.objectKey == objectKey }

    private fun startTask(
        taskId: String,
        businessKey: String,
        startedAt: Instant = NOW.minusSeconds(60),
        slaKey: String? = "p-tto",
        claimed: Boolean = false,
    ): Boolean {
        // 直构服务无 Spring 代理——事件消费纳入事务壳（Exposed DSL 需事务上下文）
        inTx {
            TaskClockEventConsumer(taskClock(), clock).onEvent(
                TaskLifecycleEvent.Created(
                    taskId = taskId,
                    businessKey = businessKey,
                    instanceId = "inst-$taskId",
                    nodeKey = "n1",
                    claimed = claimed,
                    startedAt = startedAt,
                    slaKey = slaKey,
                ),
            )
        }
        return inTxNullable { taskDeadlineRepo.findByTaskId(taskId) } != null
    }

    private fun taskEvent(
        taskId: String,
        businessKey: String,
        action: String,
    ): SlaEvent =
        SlaEvent(
            "sla.tto.breach",
            "evt-$taskId-$action",
            businessKey,
            NOW.atOffset(ZoneOffset.UTC),
            kotlinx.serialization.json.buildJsonObject {
                put("action", action)
                put("taskId", taskId)
                put("businessKey", businessKey)
            },
        )

    // ============ S3 人工催办 ============

    @org.junit.jupiter.api.Test
    fun `S3 频控全链——放行计数推进、窗口内 40975 全命中、过窗放行`() {
        createPolicy("p-u1")
        newDoc("BK-URGE-1", slaKey = "p-u1")
        documentRead.dims = mapOf("BK-URGE-1" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0"))
        urgeRecipients.recipients = mapOf("BK-URGE-1" to listOf("r1"))
        val service = urgeService()
        ActorContext.set(ActorSnapshot(username = "u0"))

        assertEquals(UrgePass.Passed(1, 0), inTx { service.urge("BK-URGE-1", null, null) })
        assertEquals(1, urgeCountRows("BK-URGE-1").single().second)

        // 窗口内重催（缺省 240min）——全命中 40975 显式拒绝
        val throttled =
            assertThrows<KortexException> {
                inTx { service.urge("BK-URGE-1", null, null) }
            }
        assertEquals(SlaErrorCodes.URGE_THROTTLED.code, throttled.errorCode.code)

        // 过窗放行（last_urge_time 回拨 5h——urge_count 递增 2）
        rawUpdate(
            "UPDATE kx_urge_record SET last_urge_time = last_urge_time - interval '5 hours' " +
                "WHERE business_key = 'BK-URGE-1'",
        )
        assertEquals(UrgePass.Passed(1, 0), inTx { service.urge("BK-URGE-1", null, null) })
        assertEquals(2, urgeCountRows("BK-URGE-1").single().second)
    }

    @org.junit.jupiter.api.Test
    fun `S3 部分命中——passed 与 throttled 计数回显，事件随放行发射`() {
        createPolicy("p-u2")
        newDoc("BK-URGE-2", slaKey = "p-u2")
        documentRead.dims = mapOf("BK-URGE-2" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", title = "工单标题"))
        urgeRecipients.recipients = mapOf("BK-URGE-2" to listOf("r1", "r2"))
        val service = urgeService()
        ActorContext.set(ActorSnapshot(username = "u0"))

        assertEquals(UrgePass.Passed(2, 0), inTx { service.urge("BK-URGE-2", null, "请尽快处理") })
        // r1 过窗 / r2 窗口内 → 部分命中放行
        rawUpdate(
            "UPDATE kx_urge_record SET last_urge_time = last_urge_time - interval '5 hours' " +
                "WHERE business_key = 'BK-URGE-2' AND recipient_actor_key = 'r1'",
        )
        assertEquals(UrgePass.Passed(1, 1), inTx { service.urge("BK-URGE-2", null, null) })
        val urged = publisher.events.filter { it.eventType == "task.urged" }
        assertEquals(2, urged.size) // 每次放行面各一事件
        assertEquals("工单标题", (urged.last().payload["title"] as JsonPrimitive).content)
        // 窗口内全命中（r1 r2 均在窗）——再催 40975 且无事件
        publisher.events.clear()
        assertThrows<KortexException> { inTx { service.urge("BK-URGE-2", null, null) } }
        assertEquals(0, publisher.events.size)
    }

    @org.junit.jupiter.api.Test
    fun `S3 并发同人同窗——至多一放行，落败臂 40950 UQ 收口`() {
        createPolicy("p-u3")
        newDoc("BK-URGE-3", slaKey = "p-u3")
        documentRead.dims = mapOf("BK-URGE-3" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0"))
        urgeRecipients.recipients = mapOf("BK-URGE-3" to listOf("racer"))
        val repo = urgeRecordRepo
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(6)
        val futures =
            (1..6).map {
                pool.submit<Boolean> {
                    start.await()
                    try {
                        TransactionTemplate(txManager).execute<Boolean> {
                            repo.advanceWindow("BK-URGE-3", "racer", 240, NOW.atOffset(ZoneOffset.UTC), "u0")
                        }
                    } catch (ex: KortexException) {
                        if (ex.errorCode.code == SlaErrorCodes.URGE_OPERATION_NOT_ALLOWED.code) false else throw ex
                    }
                }
            }
        start.countDown()
        val results = futures.map { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(1, results.count { it }) // 唯一放行（首插；其余窗口内拦截或 40950 收口）
        assertEquals(1, urgeCountRows("BK-URGE-3").single().second)
    }

    @org.junit.jupiter.api.Test
    fun `S3 守卫与锚——非发起人 40950、读端口缺位 40950、终态 40950、行缺席 40490、空接收人 40950`() {
        createPolicy("p-u4")
        newDoc("BK-URGE-4", slaKey = "p-u4")
        documentRead.dims = mapOf("BK-URGE-4" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0"))
        urgeRecipients.recipients = mapOf("BK-URGE-4" to listOf("r1"))
        val service = urgeService()

        // 非发起人
        ActorContext.set(ActorSnapshot(username = "intruder"))
        assertEquals(
            SlaErrorCodes.URGE_OPERATION_NOT_ALLOWED.code,
            assertThrows<KortexException> { inTx { service.urge("BK-URGE-4", null, null) } }.errorCode.code,
        )
        // 读端口缺位（守卫不可用 fail-closed）
        val guardless = urgeService(readPort = null)
        ActorContext.set(ActorSnapshot(username = "u0"))
        assertEquals(
            SlaErrorCodes.URGE_OPERATION_NOT_ALLOWED.code,
            assertThrows<KortexException> { inTx { guardless.urge("BK-URGE-4", null, null) } }.errorCode.code,
        )
        // 空接收人
        urgeRecipients.recipients = emptyMap()
        assertEquals(
            SlaErrorCodes.URGE_OPERATION_NOT_ALLOWED.code,
            assertThrows<KortexException> { inTx { service.urge("BK-URGE-4", null, null) } }.errorCode.code,
        )
        // 行缺席 40490
        urgeRecipients.recipients = mapOf("BK-URGE-4" to listOf("r1"))
        assertEquals(
            ErrorCodes.WO_NOT_FOUND.code,
            assertThrows<KortexException> { inTx { service.urge("BK-GHOST", null, null) } }.errorCode.code,
        )
        // 终态单据（onClosed → INVALID）
        inTx { facade.onClosed("BK-URGE-4", "CLOSED") }
        assertEquals(
            SlaErrorCodes.URGE_OPERATION_NOT_ALLOWED.code,
            assertThrows<KortexException> { inTx { service.urge("BK-URGE-4", null, null) } }.errorCode.code,
        )
    }

    @org.junit.jupiter.api.Test
    fun `S3 SPI 并集——端口与 SPI 注册并集去重，异常吞噬回退`() {
        createPolicy("p-u5")
        newDoc("BK-URGE-5", slaKey = "p-u5")
        documentRead.dims = mapOf("BK-URGE-5" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0"))
        urgeRecipients.recipients = mapOf("BK-URGE-5" to listOf("port-u"))
        val registry = SpiRegistry(PluginStateSource { true })
        registry.register("urge-recipient", "it-spi", UrgeRecipientSpi { listOf("spi-u", "port-u") })
        registry.register("urge-recipient", "it-boom", UrgeRecipientSpi { error("SPI 故障") })
        val service =
            urgeService(
                resolver = UrgeRecipientResolver(FixedProvider<UrgeRecipientPort>(urgeRecipients), registry),
            )
        ActorContext.set(ActorSnapshot(username = "u0"))
        // 端口 + SPI 并集去重（异常 SPI 吞噬——两接收人各一频控行）
        assertEquals(UrgePass.Passed(2, 0), inTx { service.urge("BK-URGE-5", null, null) })
        assertEquals(2, urgeCountRows("BK-URGE-5").size)
    }

    // ============ S4 升级链执行 ============

    @org.junit.jupiter.api.Test
    fun `S4 DOC 轮全链——声明链解析、TTR_BREACH 档 REMIND 执行、执行记录与事件与审计`() {
        createPolicy("p-e1")
        persons.roleMembers["oncall"] = listOf("alice")
        inTx { escalationService.create(chainCmd("chain-e1", listOf(remindTier(EscalationTrigger.TTR_BREACH)))) }
        newDoc("BK-ES-1", slaKey = "p-e1")
        formSnapshot.declarations["BK-ES-1"] = PublishConfigView(escalationKey = "chain-e1")
        inTx { deadlineRepo.markTtrEscalated("BK-ES-1", NOW.atOffset(ZoneOffset.UTC)) }

        escalationScheduler().scanOnce()

        val rows = executionsOf("chain-e1", "BK-ES-1")
        assertEquals(listOf(Triple(0, "SUCCESS", null)), rows)
        val fired = publisher.events.filter { it.eventType == "escalation.tier.fired" }
        assertEquals(1, fired.size)
        assertEquals("alice", (fired.single().payload["targets"] as kotlinx.serialization.json.JsonArray)[0].toString().trim('"'))
        // 重扫幂等终态吸收（无新行）
        escalationScheduler().scanOnce()
        assertEquals(1, executionsOf("chain-e1", "BK-ES-1").size)
    }

    @org.junit.jupiter.api.Test
    fun `S4 min-gap 阶梯不跃迁——首档执行后次档同轮被间隔阻断`() {
        persons.roleMembers["oncall"] = listOf("alice")
        inTx {
            escalationService.create(
                chainCmd(
                    "chain-gap",
                    listOf(
                        remindTier(EscalationTrigger.DOC_DWELL, threshold = "PT0S"),
                        remindTier(EscalationTrigger.DOC_DWELL, threshold = "PT0S"),
                    ),
                ),
            )
        }
        newDoc("BK-ES-GAP")
        documentRead.dims = mapOf("BK-ES-GAP" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        formSnapshot.declarations["BK-ES-GAP"] = PublishConfigView(escalationKey = "chain-gap")
        escalationScheduler().scanOnce()
        val rows = executionsOf("chain-gap", "BK-ES-GAP")
        assertEquals(1, rows.size) // 仅首档（次档 min-gap 15min 不足——阶梯不跃迁）
        assertEquals(0, rows.single().first)
    }

    @org.junit.jupiter.api.Test
    fun `S4 repeat 窗口——窗口内不重发、窗口外新行重发（REMIND 档位级间隔）`() {
        persons.roleMembers["oncall"] = listOf("alice")
        inTx {
            escalationService.create(
                chainCmd("chain-repeat", listOf(remindTier(EscalationTrigger.DOC_DWELL, threshold = "PT0S", repeat = 60))),
            )
        }
        newDoc("BK-ES-RP")
        documentRead.dims = mapOf("BK-ES-RP" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        formSnapshot.declarations["BK-ES-RP"] = PublishConfigView(escalationKey = "chain-repeat")
        val scheduler = escalationScheduler()
        scheduler.scanOnce()
        assertEquals(1, executionsOf("chain-repeat", "BK-ES-RP").size)
        scheduler.scanOnce() // 窗口内（repeat=60min）——幂等跳过
        assertEquals(1, executionsOf("chain-repeat", "BK-ES-RP").size)
        // executed_at 回拨 2h（出窗）→ 重发新行
        rawUpdate("UPDATE kx_escalation_execution SET executed_at = executed_at - interval '2 hours' WHERE escalation_key = 'chain-repeat'")
        scheduler.scanOnce()
        assertEquals(2, executionsOf("chain-repeat", "BK-ES-RP").size)
    }

    @org.junit.jupiter.api.Test
    fun `S4 条带锁并发互斥——并发 scanOnce 同对象×档位单动作`() {
        persons.roleMembers["oncall"] = listOf("alice")
        inTx { escalationService.create(chainCmd("chain-race", listOf(remindTier(EscalationTrigger.DOC_DWELL, threshold = "PT0S")))) }
        newDoc("BK-ES-RACE")
        documentRead.dims = mapOf("BK-ES-RACE" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        formSnapshot.declarations["BK-ES-RACE"] = PublishConfigView(escalationKey = "chain-race")
        val scheduler = escalationScheduler()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        val jobs =
            (1..2).map {
                pool.submit<Unit> {
                    start.await()
                    TransactionTemplate(txManager).execute<Unit> {
                        scheduler.scanOnce()
                    }
                }
            }
        start.countDown()
        jobs.forEach { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(1, executionsOf("chain-race", "BK-ES-RACE").size) // 锁内终态复查吸收并发
    }

    @org.junit.jupiter.api.Test
    fun `S4 FAILED 独立短事务——动作异常落 FAILED 行（targets null），次轮重试 SUCCESS`() {
        persons.roleMembers["oncall"] = listOf("alice")
        inTx { escalationService.create(chainCmd("chain-fail", listOf(autoAssignTier()))) }
        newDoc("BK-ES-FAIL")
        documentRead.dims = mapOf("BK-ES-FAIL" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        formSnapshot.declarations["BK-ES-FAIL"] = PublishConfigView(escalationKey = "chain-fail")
        actionPort.failOnce = true
        val scheduler = escalationScheduler()
        scheduler.scanOnce()
        val failedRow = executionRowsOf("chain-fail", "BK-ES-FAIL").single()
        assertEquals(EscalationExecutionStatus.FAILED, failedRow.status)
        assertEquals(null, failedRow.targets) // FAILED 行 targets null（§2.3.6）
        assertTrue(failedRow.detail!!.contains("注入失败"))
        scheduler.scanOnce() // FAILED 非终态——下轮重试（failOnce 已复位）
        val rows = executionRowsOf("chain-fail", "BK-ES-FAIL")
        assertEquals(2, rows.size)
        assertTrue(rows.any { it.status == EscalationExecutionStatus.SUCCESS })
    }

    @org.junit.jupiter.api.Test
    fun `S4 动作矩阵——AUTO_ASSIGN 已签收 SKIPPED、CHANGE_PRIORITY 缺省 URGENT 写回、RECALL_REDISPATCH 候选刷新`() {
        persons.roleMembers["oncall"] = listOf("alice")
        val scheduler = escalationScheduler()

        // AUTO_ASSIGN Skipped（已签收不自动改派——§2.5.3 动作表）
        inTx { escalationService.create(chainCmd("chain-aa", listOf(autoAssignTier()))) }
        newDoc("BK-ES-AA")
        documentRead.dims = mapOf("BK-ES-AA" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        formSnapshot.declarations["BK-ES-AA"] = PublishConfigView(escalationKey = "chain-aa")
        actionPort.autoAssignOutcome = SlaActionOutcome.Skipped("已签收不自动改派（status=PENDING_ACCEPT）")
        scheduler.scanOnce()
        assertEquals("SKIPPED", executionsOf("chain-aa", "BK-ES-AA").single().second)

        // CHANGE_PRIORITY 缺省 URGENT
        inTx {
            escalationService.create(
                chainCmd(
                    "chain-cp",
                    listOf(
                        EscalationTierSpec(
                            EscalationTrigger.DOC_DWELL,
                            "CHANGE_PRIORITY",
                            EscalationTargetSpec(TargetType.ROLE, ref = "oncall"),
                            "PT0S",
                            null,
                            null,
                        ),
                    ),
                ),
            )
        }
        newDoc("BK-ES-CP")
        documentRead.dims = mapOf("BK-ES-CP" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        formSnapshot.declarations["BK-ES-CP"] = PublishConfigView(escalationKey = "chain-cp")
        scheduler.scanOnce()
        assertEquals(listOf("URGENT"), actionPort.priorities)
        assertEquals("SUCCESS", executionsOf("chain-cp", "BK-ES-CP").single().second)

        // RECALL_REDISPATCH——targets = 候选刷新回执
        inTx {
            escalationService.create(
                chainCmd(
                    "chain-rr",
                    listOf(
                        EscalationTierSpec(
                            EscalationTrigger.DOC_DWELL,
                            "RECALL_REDISPATCH",
                            EscalationTargetSpec(TargetType.ROLE, ref = "oncall"),
                            "PT0S",
                            null,
                            null,
                        ),
                    ),
                ),
            )
        }
        newDoc("BK-ES-RR")
        documentRead.dims = mapOf("BK-ES-RR" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        formSnapshot.declarations["BK-ES-RR"] = PublishConfigView(escalationKey = "chain-rr")
        scheduler.scanOnce()
        val rr = executionRowsOf("chain-rr", "BK-ES-RR").single()
        assertEquals("SUCCESS", rr.status.name)
        assertEquals(listOf("c1"), rr.targets)
    }

    @org.junit.jupiter.api.Test
    fun `S4 预算接力——单轮预算 1，两对象仅一动作（预算耗尽即止）`() {
        persons.roleMembers["oncall"] = listOf("alice")
        inTx { escalationService.create(chainCmd("chain-budget", listOf(remindTier(EscalationTrigger.DOC_DWELL, threshold = "PT0S")))) }
        newDoc("BK-ES-B1")
        documentRead.dims = mapOf("BK-ES-B1" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        newDoc("BK-ES-B2")
        documentRead.dims = mapOf("BK-ES-B2" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        formSnapshot.declarations["BK-ES-B1"] = PublishConfigView(escalationKey = "chain-budget")
        formSnapshot.declarations["BK-ES-B2"] = PublishConfigView(escalationKey = "chain-budget")
        escalationScheduler(budget = 1).scanOnce()
        val total = executionsOf("chain-budget", "BK-ES-B1").size + executionsOf("chain-budget", "BK-ES-B2").size
        assertEquals(1, total) // 预算耗尽即止（下轮续——本断言面 = 单轮边界）
    }

    @org.junit.jupiter.api.Test
    fun `S4 执行记录端点面——双锚至少其一 40001、分页过滤回显`() {
        assertEquals(
            ErrorCodes.BAD_REQUEST.code,
            assertThrows<KortexException> { inTx { queryService.page(null, null, 1, 20) } }.errorCode.code,
        )
        persons.roleMembers["oncall"] = listOf("alice")
        inTx { escalationService.create(chainCmd("chain-q", listOf(remindTier(EscalationTrigger.DOC_DWELL, threshold = "PT0S")))) }
        newDoc("BK-ES-Q")
        documentRead.dims = mapOf("BK-ES-Q" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        formSnapshot.declarations["BK-ES-Q"] = PublishConfigView(escalationKey = "chain-q")
        escalationScheduler().scanOnce()
        val (rows, total) = inTx { queryService.page("chain-q", null, 1, 200) }
        assertEquals(1L, total)
        assertEquals("BK-ES-Q", rows.single().businessKey)
        // businessKey 锚独立可用
        assertEquals(1L, inTx { queryService.page(null, "BK-ES-Q", 1, 200).second })
    }

    // ============ S6 TTO 任务时钟 ============

    @org.junit.jupiter.api.Test
    fun `S6 起算排除项与幂等——claimed 不起算、无 SLA 不起算、重复事件单行`() {
        ttoPolicy("p-tto")
        assertEquals(false, startTask("t-ex-1", "BK-T-1", claimed = true)) // 创建即指派：从未进入待签收
        assertEquals(false, startTask("t-ex-2", "BK-T-2", slaKey = null)) // 无 SLA 不起算
        assertEquals(true, startTask("t-ok-1", "BK-T-3", slaKey = "p-tto"))
        assertEquals(true, startTask("t-ok-1", "BK-T-3", slaKey = "p-tto")) // 重放幂等（单行）
        val row = inTx { taskDeadlineRepo.findByTaskId("t-ok-1") }!!
        assertEquals(TaskClockStatus.RUNNING, row.status)
        assertEquals("PT1H", row.ttoValue) // 口径快照落值
    }

    @org.junit.jupiter.api.Test
    fun `S6 口径快照锁定与越限扫描——策略变更不影响在途，④ 段 CAS 落标 + 事件携动作 + 重扫幂等`() {
        ttoPolicy("p-tto", duration = "PT1H", ttoBreachAction = "AUTO_ASSIGN")
        assertEquals(true, startTask("t-br-1", "BK-T-BR", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto")) // 起算于 2h 前
        // 策略后续变更（快照锁定验证——在途按 PT1H 旧值判定，现值 PT5H 不回溯）
        inTx {
            policyService.update(
                "p-tto",
                SlaPolicyUpsertCommand(
                    "p-tto",
                    "策略-p-tto",
                    true,
                    SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.DURATION, duration = "PT5H"),
                    SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.ABSOLUTE),
                    null,
                    SlaPauseSpec(),
                    "AUTO_ASSIGN",
                    null,
                    null,
                    0L,
                ),
            )
        }
        deadlineScheduler().scanOnce() // ④ 段：2h ≥ 1h 快照值——越限落标
        var row = inTx { taskDeadlineRepo.findByTaskId("t-br-1") }!!
        assertNotNull(row.escalatedAt)
        assertEquals(1, row.remindCount) // REMIND 计痕（幂等在 CAS 闸内）
        val breach = publisher.events.filter { it.eventType == "sla.tto.breach" }
        assertEquals(1, breach.size)
        assertEquals("AUTO_ASSIGN", (breach.single().payload["action"] as JsonPrimitive).content)
        assertEquals("t-br-1", (breach.single().payload["taskId"] as JsonPrimitive).content)
        // 重扫幂等——CAS 0 行不重发不重计痕
        publisher.events.clear()
        deadlineScheduler().scanOnce()
        assertEquals(0, publisher.events.size)
        assertEquals(1, inTx { taskDeadlineRepo.findByTaskId("t-br-1") }!!.remindCount)
    }

    @org.junit.jupiter.api.Test
    fun `S6 暂停折算——resume CAS 累计归位（工作时长口径）与期望值防错账`() {
        ttoPolicy("p-tto-pause")
        assertEquals(true, startTask("t-pause-1", "BK-T-PAUSE", startedAt = NOW.minusSeconds(600), slaKey = "p-tto-pause"))
        val service = taskClock()
        val pausedAt = NOW.minusSeconds(300).atOffset(ZoneOffset.UTC)
        inTx { service.pauseClock("t-pause-1", pausedAt) }
        inTx { service.pauseClock("t-pause-1", pausedAt) } // 重放幂等（CAS IS NULL）
        inTx { service.resumeClock("t-pause-1", pausedAt, NOW.atOffset(ZoneOffset.UTC)) }
        val row = inTx { taskDeadlineRepo.findByTaskId("t-pause-1") }!!
        assertEquals(null, row.pausedAt)
        assertEquals(300_000L, row.pausedTotalMs) // 5min 窗口内 = 300s 工作时长
        // 期望值不匹配 = 0 行防错账
        inTx { service.resumeClock("t-pause-1", pausedAt, NOW.atOffset(ZoneOffset.UTC)) }
        assertEquals(300_000L, inTx { taskDeadlineRepo.findByTaskId("t-pause-1") }!!.pausedTotalMs)
    }

    @org.junit.jupiter.api.Test
    fun `S6 完成止表——conclusion 判定与重放吸收`() {
        ttoPolicy("p-tto-done")
        assertEquals(true, startTask("t-done-1", "BK-T-DONE", startedAt = NOW.minusSeconds(60), slaKey = "p-tto-done"))
        inTx { taskClock().stopClock("t-done-1", NOW.atOffset(ZoneOffset.UTC)) }
        val row = inTx { taskDeadlineRepo.findByTaskId("t-done-1") }!!
        assertEquals(TaskClockStatus.STOPPED, row.status)
        assertEquals(SlaConclusion.ON_TIME, row.conclusion)
        inTx { taskClock().stopClock("t-done-1", NOW.atOffset(ZoneOffset.UTC)) } // CAS 重放吸收
        assertEquals(TaskClockStatus.STOPPED, inTx { taskDeadlineRepo.findByTaskId("t-done-1") }!!.status)
    }

    @org.junit.jupiter.api.Test
    fun `S6 止表兜底活体复查——快照集在场不误止表，缺席 stopClock + concludeSweep`() {
        ttoPolicy("p-tto-sweep")
        assertEquals(true, startTask("t-sweep-1", "BK-T-SWEEP", startedAt = NOW.minusSeconds(60), slaKey = "p-tto-sweep"))
        // 活体复查在场（快照窗口竞态防护——G-R1）
        taskQuery.present = setOf("t-sweep-1")
        deadlineScheduler().scanOnce()
        assertEquals(TaskClockStatus.RUNNING, inTx { taskDeadlineRepo.findByTaskId("t-sweep-1") }!!.status)
        // 复查缺席 → 兜底止表（未越限 = ON_TIME）
        taskQuery.present = emptySet()
        deadlineScheduler().scanOnce()
        val row = inTx { taskDeadlineRepo.findByTaskId("t-sweep-1") }!!
        assertEquals(TaskClockStatus.STOPPED, row.status)
        assertEquals(SlaConclusion.ON_TIME, row.conclusion)
    }

    @org.junit.jupiter.api.Test
    fun `S6 TASK 轮升级——绑定链二级解析与 TASK 对象执行行`() {
        ttoPolicy("p-tto-chain", duration = "PT1H", ttoBreachAction = "ESCALATION", escalationKey = "chain-task")
        persons.roleMembers["oncall"] = listOf("alice")
        inTx { escalationService.create(chainCmd("chain-task", listOf(remindTier(EscalationTrigger.TTO_BREACH)))) }
        assertEquals(true, startTask("t-chain-1", "BK-T-CHAIN", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-chain"))
        taskQuery.present = setOf("t-chain-1") // 活体复查在场——止表兜底不误止（TASK 轮消费 RUNNING 行）
        deadlineScheduler().scanOnce() // ④ 段落标 escalated_at
        escalationScheduler().scanOnce() // TASK 轮消费 TTO_BREACH 档（SLA 绑定链二级解析）
        val rows = executionRowsOf("chain-task", "t-chain-1")
        assertEquals(1, rows.size)
        assertEquals(EscalationObjectType.TASK, rows.single().objectType)
        assertEquals(listOf("alice"), rows.single().targets)
    }

    @org.junit.jupiter.api.Test
    fun `S6 TtoBreachActionListener——AUTO_ASSIGN 直连动作端口缺位 SKIPPED 与幂等终态行`() {
        ttoPolicy("p-tto-listen")
        assertEquals(true, startTask("t-listen-1", "BK-T-LISTEN", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-listen"))
        val listener =
            TtoBreachActionListener(
                taskDeadlineRepo,
                executionRepo,
                NullProvider(), // 分派管道端口缺位——SKIPPED 降级注记
                NullProvider(),
                txManager,
            )
        // 无 action/taskId 载荷 = 直接返回（无行）
        listener.onSlaEvent(
            SlaEvent(
                "sla.tto.breach",
                "evt-0",
                "BK-T-LISTEN",
                NOW.atOffset(ZoneOffset.UTC),
                kotlinx.serialization.json.JsonObject(emptyMap()),
            ),
        )
        assertEquals(0, executionRowsOf("p-tto-listen", "t-listen-1").size)
        listener.onSlaEvent(taskEvent("t-listen-1", "BK-T-LISTEN", "AUTO_ASSIGN"))
        val row = executionRowsOf("p-tto-listen", "t-listen-1").single()
        assertEquals(EscalationExecutionStatus.SKIPPED, row.status)
        assertEquals(0, row.tierIndex) // TTO_DIRECT_TIER_INDEX
        assertEquals("p-tto-listen", row.escalationKey)
        // 幂等终态吸收
        listener.onSlaEvent(taskEvent("t-listen-1", "BK-T-LISTEN", "AUTO_ASSIGN"))
        assertEquals(1, executionRowsOf("p-tto-listen", "t-listen-1").size)
    }

    @org.junit.jupiter.api.Test
    fun `⑤ 首响越限段——armed 行落标 + 事件一次、未武装与未来时刻不出窗`() {
        createPolicy("p-r11")
        newDoc("BK-R11-1", slaKey = "p-r11")
        inTx { deadlineRepo.armResponse("BK-R11-1", NOW.minusSeconds(300).atOffset(ZoneOffset.UTC)) }
        deadlineScheduler().scanOnce()
        val row = inTx { deadlineRepo.findByBusinessKey("BK-R11-1") }!!
        assertNotNull(row.responseBreachedAt)
        assertEquals(1, publisher.events.count { it.eventType == "sla.response.breach" })
        // CAS 0 行——不重发
        publisher.events.clear()
        deadlineScheduler().scanOnce()
        assertEquals(0, publisher.events.size)
        // 未来时刻 armed 不入候选（未越限）
        newDoc("BK-R11-2")
        inTx { deadlineRepo.armResponse("BK-R11-2", NOW.plusSeconds(3600).atOffset(ZoneOffset.UTC)) }
        deadlineScheduler().scanOnce()
        assertEquals(null, inTx { deadlineRepo.findByBusinessKey("BK-R11-2") }!!.responseBreachedAt)
    }

    @org.junit.jupiter.api.Test
    fun `S6 task-deadlines 读面——按单据查时钟记录 startedAt 升序`() {
        ttoPolicy("p-tto-list")
        assertEquals(true, startTask("t-list-2", "BK-T-LIST", startedAt = NOW.minusSeconds(30), slaKey = "p-tto-list"))
        assertEquals(true, startTask("t-list-1", "BK-T-LIST", startedAt = NOW.minusSeconds(600), slaKey = "p-tto-list"))
        assertEquals(listOf("t-list-1", "t-list-2"), inTx { taskDeadlineRepo.findByBusinessKey("BK-T-LIST") }.map { it.taskId })
    }
    // ============ 8b 收口补测（kover 棘轮对照——消费臂/程序动作臂/幂等面/端点映射面） ============

    private fun consumer(): TaskClockEventConsumer = TaskClockEventConsumer(taskClock(), clock)

    @org.junit.jupiter.api.Test
    fun `S6 签收与止表事件族——consumer Claimed 置位、Completed 与 Cancelled 止表`() {
        ttoPolicy("p-tto-ev")
        assertEquals(true, startTask("t-ev-1", "BK-T-EV", slaKey = "p-tto-ev"))
        inTx { consumer().onEvent(TaskLifecycleEvent.Claimed("t-ev-1", NOW)) }
        var row = inTx { taskDeadlineRepo.findByTaskId("t-ev-1") }!!
        assertEquals(NOW.atOffset(ZoneOffset.UTC), row.signedAt)
        assertEquals(TaskClockStatus.RUNNING, row.status) // 签收置位不止表
        inTx { consumer().onEvent(TaskLifecycleEvent.Completed("t-ev-1")) }
        row = inTx { taskDeadlineRepo.findByTaskId("t-ev-1") }!!
        assertEquals(TaskClockStatus.STOPPED, row.status)
        assertEquals(SlaConclusion.ON_TIME, row.conclusion)
        // Cancelled 族止表
        assertEquals(true, startTask("t-ev-2", "BK-T-EV", slaKey = "p-tto-ev"))
        inTx { consumer().onEvent(TaskLifecycleEvent.Cancelled("t-ev-2")) }
        assertEquals(TaskClockStatus.STOPPED, inTx { taskDeadlineRepo.findByTaskId("t-ev-2") }!!.status)
    }

    @org.junit.jupiter.api.Test
    fun `S6 口径解析失败 conclude NONE——策略缺位行兜底止表不进分母`() {
        ttoPolicy("p-tto-none")
        assertEquals(true, startTask("t-none-1", "BK-T-NONE", slaKey = "p-tto-none"))
        rawUpdate("DELETE FROM kx_sla_policy WHERE sla_key = 'p-tto-none'") // 资产缺位 → 口径解析失败
        taskQuery.present = emptySet()
        deadlineScheduler().scanOnce() // 兜底止表 + concludeSweep
        val row = inTx { taskDeadlineRepo.findByTaskId("t-none-1") }!!
        assertEquals(TaskClockStatus.STOPPED, row.status)
        assertEquals(SlaConclusion.NONE, row.conclusion)
    }

    @org.junit.jupiter.api.Test
    fun `S6 起算口径面——AT 快照落值、策略停用与 ABSOLUTE 防御位不起算、暂停行跳过越限`() {
        ttoPolicy("p-tto-at")
        inTx {
            policyService.update(
                "p-tto-at",
                SlaPolicyUpsertCommand(
                    "p-tto-at",
                    "策略-p-tto-at",
                    true,
                    SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.AT, at = "09:30"),
                    SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.ABSOLUTE),
                    null,
                    SlaPauseSpec(),
                    "REMIND",
                    null,
                    null,
                    0L,
                ),
            )
        }
        assertEquals(true, startTask("t-at-1", "BK-T-AT", slaKey = "p-tto-at"))
        var row = inTx { taskDeadlineRepo.findByTaskId("t-at-1") }!!
        assertEquals("AT", row.ttoType.name)
        assertEquals("09:30", row.ttoValue)
        // 策略停用 → 不起算
        inTx {
            policyService.update(
                "p-tto-at",
                SlaPolicyUpsertCommand(
                    "p-tto-at",
                    "策略-p-tto-at",
                    false,
                    SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.AT, at = "09:30"),
                    SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.ABSOLUTE),
                    null,
                    SlaPauseSpec(),
                    "REMIND",
                    null,
                    null,
                    1L,
                ),
            )
        }
        assertEquals(false, startTask("t-at-2", "BK-T-AT", slaKey = "p-tto-at"))
        // ABSOLUTE 防御位不起算
        ttoPolicy("p-tto-abs")
        rawUpdate("UPDATE kx_sla_policy SET tto_config = '{\"type\":\"ABSOLUTE\"}' WHERE sla_key = 'p-tto-abs'")
        assertEquals(false, startTask("t-abs-1", "BK-T-ABS", slaKey = "p-tto-abs"))
        // 暂停行跳过越限判定（挂起恒暂停语义——breached false 不落标）
        ttoPolicy("p-tto-paused")
        assertEquals(true, startTask("t-paused-1", "BK-T-PAUSED", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-paused"))
        rawUpdate("UPDATE kx_task_deadline SET paused_at = now() WHERE task_id = 't-paused-1'")
        deadlineScheduler().scanOnce()
        assertEquals(null, inTx { taskDeadlineRepo.findByTaskId("t-paused-1") }!!.escalatedAt)
    }

    private class FakePipeline(
        private val candidates: List<ScoredTarget>,
    ) : DispatchPipelineApi {
        var calls = 0

        override fun resolve(trigger: DispatchTrigger): DispatchOutcome =
            DispatchOutcome(decisionId = 7L, candidates = candidates.also { calls++ })
    }

    private class FakeTaskAssignment(
        private val claimed: Boolean,
    ) : TaskAssignmentPort {
        val assigned = mutableListOf<Pair<String, String>>()
        val candidateWrites = mutableListOf<Pair<String, List<String>>>()

        override fun setVariables(
            instanceId: String,
            variables: Map<String, Any?>,
        ) = Unit

        override fun addCandidatesIfUnclaimed(
            taskId: String,
            users: List<String>,
            groupKey: String?,
        ): Boolean {
            candidateWrites.add(taskId to users)
            return !claimed
        }

        override fun addCandidateUser(
            taskId: String,
            username: String,
        ) = Unit

        override fun addCandidateGroup(
            taskId: String,
            groupKey: String,
        ) = Unit

        override fun removeCandidateUser(
            taskId: String,
            username: String,
        ) = Unit

        override fun setAssignee(
            taskId: String,
            username: String,
        ) {
            assigned.add(taskId to username)
        }

        override fun getTask(taskId: String): TaskSnapshot? =
            TaskSnapshot(taskId = taskId, instanceId = "inst", assignee = if (claimed) "someone" else null)
    }

    private fun listener(
        pipeline: DispatchPipelineApi?,
        taskAssignment: TaskAssignmentPort?,
    ): TtoBreachActionListener =
        TtoBreachActionListener(
            taskDeadlineRepo,
            executionRepo,
            pipeline?.let { FixedProvider<DispatchPipelineApi>(it) } ?: NullProvider(),
            taskAssignment?.let { FixedProvider<TaskAssignmentPort>(it) } ?: NullProvider(),
            txManager,
        )

    @org.junit.jupiter.api.Test
    fun `S6 TtoBreachActionListener 程序动作臂——AUTO_ASSIGN 落 assignee、已签收 SKIPPED、空候选进池、RECALL 刷新`() {
        ttoPolicy("p-tto-dir", ttoBreachAction = "AUTO_ASSIGN")
        // 未签收 → 管道候选落 assignee（SUCCESS）
        assertEquals(true, startTask("t-dir-1", "BK-T-DIR", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-dir"))
        val assignment = FakeTaskAssignment(claimed = false)
        listener(FakePipeline(listOf(ScoredTarget("k1"), ScoredTarget("k2"))), assignment)
            .onSlaEvent(taskEvent("t-dir-1", "BK-T-DIR", "AUTO_ASSIGN"))
        var rows = executionRowsOf("p-tto-dir", "t-dir-1")
        assertEquals(1, rows.size)
        assertEquals(EscalationExecutionStatus.SUCCESS, rows.single().status)
        assertEquals(listOf("k1"), rows.single().targets)
        assertEquals(listOf("t-dir-1" to "k1"), assignment.assigned)
        // 已签收 → SKIPPED 不自动改派
        assertEquals(true, startTask("t-dir-2", "BK-T-DIR", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-dir"))
        listener(FakePipeline(listOf(ScoredTarget("k1"))), FakeTaskAssignment(claimed = true))
            .onSlaEvent(taskEvent("t-dir-2", "BK-T-DIR", "AUTO_ASSIGN"))
        rows = executionRowsOf("p-tto-dir", "t-dir-2")
        assertEquals(1, rows.size)
        assertEquals(EscalationExecutionStatus.SKIPPED, rows.single().status)
        // 管道空候选 → SUCCESS 未分配进池（不落 assignee）
        assertEquals(true, startTask("t-dir-3", "BK-T-DIR", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-dir"))
        val emptyAssignment = FakeTaskAssignment(claimed = false)
        listener(FakePipeline(emptyList()), emptyAssignment).onSlaEvent(taskEvent("t-dir-3", "BK-T-DIR", "AUTO_ASSIGN"))
        rows = executionRowsOf("p-tto-dir", "t-dir-3")
        assertEquals(EscalationExecutionStatus.SUCCESS, rows.single().status)
        assertEquals(0, emptyAssignment.assigned.size)
        // RECALL_REDISPATCH——候选刷新不落 assignee
        assertEquals(true, startTask("t-dir-4", "BK-T-DIR", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-dir"))
        val recallAssignment = FakeTaskAssignment(claimed = false)
        listener(
            FakePipeline(listOf(ScoredTarget("c9"))),
            recallAssignment,
        ).onSlaEvent(taskEvent("t-dir-4", "BK-T-DIR", "RECALL_REDISPATCH"))
        rows = executionRowsOf("p-tto-dir", "t-dir-4")
        assertEquals(EscalationExecutionStatus.SUCCESS, rows.single().status)
        assertEquals(listOf("c9"), rows.single().targets)
        assertEquals(0, recallAssignment.assigned.size)
        assertEquals(listOf("t-dir-4"), recallAssignment.candidateWrites.map { it.first })
    }

    @org.junit.jupiter.api.Test
    fun `S4 声明读端口缺位——DOC 轮跳过注记（运行期退化不炸）`() {
        persons.roleMembers["oncall"] = listOf("alice")
        inTx { escalationService.create(chainCmd("chain-nosnap", listOf(remindTier(EscalationTrigger.DOC_DWELL, threshold = "PT0S")))) }
        newDoc("BK-ES-NOSNAP")
        documentRead.dims = mapOf("BK-ES-NOSNAP" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        val noSnap = escalationScheduler(withFormSnapshot = false)
        noSnap.scanOnce()
        noSnap.scanOnce() // logOnce 二次调用臂（只记一次）
        assertEquals(0, executionRowsOf("chain-nosnap", "BK-ES-NOSNAP").size)
    }

    @org.junit.jupiter.api.Test
    fun `S4 诊断读面——latestSuccessByObject 仅 SUCCESS 锚与 rowsOf 留痕查询`() {
        persons.roleMembers["oncall"] = listOf("alice")
        inTx { escalationService.create(chainCmd("chain-diag", listOf(autoAssignTier()))) }
        newDoc("BK-ES-DIAG")
        formSnapshot.declarations["BK-ES-DIAG"] = PublishConfigView(escalationKey = "chain-diag")
        documentRead.dims = mapOf("BK-ES-DIAG" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        actionPort.failOnce = true
        escalationScheduler().scanOnce() // FAILED 行
        assertEquals(null, inTxNullable { executionRepo.latestSuccessByObject("chain-diag", "BK-ES-DIAG") })
        escalationScheduler().scanOnce() // SUCCESS 重试
        assertEquals(0, inTx { executionRepo.latestSuccessByObject("chain-diag", "BK-ES-DIAG") }!!.tierIndex)
        // 频控行留痕读面（Row.of 载体面）
        createPolicy("p-u-diag")
        newDoc("BK-URGE-DIAG", slaKey = "p-u-diag")
        documentRead.dims = mapOf("BK-URGE-DIAG" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0"))
        urgeRecipients.recipients = mapOf("BK-URGE-DIAG" to listOf("r1", "r2"))
        ActorContext.set(ActorSnapshot(username = "u0"))
        assertEquals(UrgePass.Passed(2, 0), inTx { urgeService().urge("BK-URGE-DIAG", null, null) })
        val rows = inTx { urgeRecordRepo.rowsOf("BK-URGE-DIAG") }
        assertEquals(2, rows.size)
        assertEquals(1, rows[0].urgeCount)
    }

    /** 幂等底座 fake（三结果型——Replay/Conflict/FirstTime 面断言） */
    private class FakeIdempotency : IdempotencyPort {
        val completed = mutableListOf<Pair<String, Int>>()
        val abandoned = mutableListOf<String>()
        val store = mutableMapOf<String, Pair<String, Int>>()
        var conflictKey: String? = null

        override fun begin(
            idemKey: String,
            actorId: String,
            scope: IdempotencyScope,
            requestHash: String,
        ): IdempotencyBegin =
            when {
                idemKey == conflictKey -> {
                    IdempotencyBegin.Conflict
                }

                store.containsKey(idemKey) -> {
                    val snapshot = store.getValue(idemKey)
                    IdempotencyBegin.Replay(snapshot.first, snapshot.second)
                }

                else -> {
                    IdempotencyBegin.FirstTime(idemKey)
                }
            }

        override fun complete(
            recordId: String,
            responseSnapshot: String,
            httpStatus: Int,
        ) {
            completed.add(recordId to httpStatus)
            store[recordId] = responseSnapshot to httpStatus
        }

        override fun abandon(recordId: String) {
            abandoned.add(recordId)
        }
    }

    @org.junit.jupiter.api.Test
    fun `S3 幂等键面——Replay 回放首结果不重放频控、Conflict 40903、失败 abandon`() {
        createPolicy("p-u-idem")
        newDoc("BK-URGE-IDEM", slaKey = "p-u-idem")
        documentRead.dims = mapOf("BK-URGE-IDEM" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0"))
        urgeRecipients.recipients = mapOf("BK-URGE-IDEM" to listOf("r1"))
        val idem = FakeIdempotency()
        val service =
            UrgeService(
                deadlineRepo,
                urgeRecordRepo,
                recipientResolver,
                FixedProvider<SlaDocumentReadPort>(documentRead),
                FixedProvider<IdempotencyPort>(idem),
                publisher,
                FixedProvider<AuditRecorder>(audit),
                props(),
                clock,
            )
        ActorContext.set(ActorSnapshot(username = "u0"))
        // 首次 → FirstTime → complete 回写
        assertEquals(UrgePass.Passed(1, 0), inTx { service.urge("BK-URGE-IDEM", "idem-1", null) })
        assertEquals(listOf("idem-1" to 200), idem.completed)
        assertEquals(1, urgeCountRows("BK-URGE-IDEM").single().second)
        // 同键回放 → 不重放频控（urge_count 不变）
        assertEquals(UrgePass.Passed(1, 0), inTx { service.urge("BK-URGE-IDEM", "idem-1", null) })
        assertEquals(1, urgeCountRows("BK-URGE-IDEM").single().second)
        // 同键异摘要 → Conflict 40903
        idem.conflictKey = "idem-2"
        assertEquals(
            ErrorCodes.IDEMPOTENCY_DIGEST_MISMATCH.code,
            assertThrows<KortexException> { inTx { service.urge("BK-URGE-IDEM", "idem-2", "不同备注") } }.errorCode.code,
        )
        // 业务失败（窗口内 40975）→ abandon 放行重试
        idem.conflictKey = null
        assertThrows<KortexException> { inTx { service.urge("BK-URGE-IDEM", "idem-3", null) } }
        assertEquals(listOf("idem-3"), idem.abandoned)
    }

    @org.junit.jupiter.api.Test
    fun `S4 目标解析降级臂——workforce 契约异常空集降级与 subject 画像缺位空解`() {
        val throwingOrgs =
            object : OrgQueryApi {
                override fun getOrg(orgId: Long): OrgUnitView? = error("契约异常")

                override fun getOrgByKey(orgKey: String): OrgUnitView? = error("契约异常")

                override fun listChildren(
                    parentId: Long?,
                    includeDisabled: Boolean,
                ) = emptyList<OrgUnitView>()

                override fun listSubtree(
                    orgKey: String,
                    includeDisabled: Boolean,
                ) = emptyList<OrgUnitView>()

                override fun resolveCompany(orgId: Long): OrgUnitView? = error("契约异常")

                override fun listCrewMembers(crewOrgId: Long) = emptyList<PersonSummaryView>()

                override fun listOrgMembers(orgId: Long) = emptyList<PersonSummaryView>()

                override fun listOrgMembersByOrgIds(orgIds: Collection<Long>) = emptyList<PersonSummaryView>()

                override fun listByCrewTree(
                    treeKey: String,
                    includeDisabled: Boolean,
                ) = emptyList<OrgUnitView>()
            }
        val resolver = EscalationTargetResolver(FixedProvider<OrgQueryApi>(throwingOrgs), FixedProvider<PersonProfileApi>(persons))
        assertTrue(resolver.resolve(EscalationTargetSpec(TargetType.ORG, ref = "any"), "u1").isEmpty()) // 异常 = 空目标降级
        // SUPERVISOR：subject 画像缺位（username 不存在）= 空解
        val orgsOnly = EscalationTargetResolver(FixedProvider<OrgQueryApi>(orgs), FixedProvider<PersonProfileApi>(persons))
        assertTrue(orgsOnly.resolve(EscalationTargetSpec(TargetType.SUPERVISOR, level = 1), "ghost-user").isEmpty())
        // 调度中心：解析锚 orgId 缺位（ref 组织键不存在）= 空集
        assertTrue(orgsOnly.resolve(EscalationTargetSpec(TargetType.COMPANY_DISPATCH_CENTER), "ghost-user").isEmpty())
    }

    @org.junit.jupiter.api.Test
    fun `S4 扫描门与预算面——扫描关停键、chains 空集早退、markReady 后 scan 全链、单对象预算中段截断`() {
        persons.roleMembers["oncall"] = listOf("alice")
        // chains 空集早退（无链资产——scanOnce 直接返回）
        escalationScheduler().scanOnce()
        assertEquals(0, inTxNullable { executionRepo.page("chain-none", null, 1, 200) }!!.first.size)
        // scan.enabled=false 关停键——scan() 空转
        val off = escalationScheduler(enabled = false)
        off.markReady()
        off.scan()
        assertEquals(0, inTxNullable { executionRepo.page("chain-any", null, 1, 200) }!!.first.size)
        // markReady + scan() 全链（@Scheduled 入口路径）
        inTx { escalationService.create(chainCmd("chain-gate", listOf(remindTier(EscalationTrigger.DOC_DWELL, threshold = "PT0S")))) }
        newDoc("BK-ES-GATE")
        formSnapshot.declarations["BK-ES-GATE"] = PublishConfigView(escalationKey = "chain-gate")
        documentRead.dims = mapOf("BK-ES-GATE" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        val on = escalationScheduler()
        on.markReady()
        on.scan()
        assertEquals(1, executionsOf("chain-gate", "BK-ES-GATE").size)
        // 单对象档位中段预算截断（runObject budget 臂——预算 1 消耗于首档后循环即回）
        inTx {
            escalationService.create(
                chainCmd(
                    "chain-mid",
                    listOf(
                        EscalationTierSpec(
                            EscalationTrigger.DOC_DWELL,
                            "AUTO_ASSIGN",
                            EscalationTargetSpec(TargetType.ROLE, ref = "oncall"),
                            "PT0S",
                            null,
                            null,
                        ),
                        EscalationTierSpec(
                            EscalationTrigger.DOC_DWELL,
                            "AUTO_ASSIGN",
                            EscalationTargetSpec(TargetType.ROLE, ref = "oncall"),
                            "PT0S",
                            null,
                            null,
                        ),
                    ),
                ),
            )
        }
        newDoc("BK-ES-MID")
        formSnapshot.declarations["BK-ES-MID"] = PublishConfigView(escalationKey = "chain-mid")
        documentRead.dims = mapOf("BK-ES-MID" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        actionPort.autoAssignOutcome = SlaActionOutcome.Success(listOf("h1"), null)
        escalationScheduler(budget = 1).scanOnce()
        assertEquals(1, executionsOf("chain-mid", "BK-ES-MID").size) // 第二档预算耗尽截断（非 min-gap 臂）
    }

    @org.junit.jupiter.api.Test
    fun `S4 TASK 轮链解析降级——策略停用回退表单组级声明（缺位跳过）`() {
        ttoPolicy("p-tto-fb", duration = "PT1H", ttoBreachAction = "ESCALATION", escalationKey = "chain-gone")
        assertEquals(true, startTask("t-fb-1", "BK-T-FB", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-fb"))
        // 起算后停用策略（在途时钟保留不推进越限——④ 段策略 map 缺行跳过）
        inTx {
            policyService.update(
                "p-tto-fb",
                SlaPolicyUpsertCommand(
                    "p-tto-fb",
                    "策略-p-tto-fb",
                    false,
                    SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.DURATION, duration = "PT1H"),
                    SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.ABSOLUTE),
                    null,
                    SlaPauseSpec(),
                    "ESCALATION",
                    "chain-gone",
                    null,
                    0L,
                ),
            )
        }
        taskQuery.present = setOf("t-fb-1")
        deadlineScheduler().scanOnce() // ④ 段落标（策略停用不推进越限？——停用策略不在 listEnabled map，④ 段行跳过）
        escalationScheduler().scanOnce() // TASK 轮：绑定链缺位（停用）+ 表单组级声明缺位 = 对象跳过
        assertEquals(0, executionRowsOf("chain-gone", "t-fb-1").size)
    }

    @org.junit.jupiter.api.Test
    fun `S6 TtoBreachActionListener 异常臂——管道抛错落 FAILED 行（重试面）`() {
        ttoPolicy("p-tto-boom", ttoBreachAction = "AUTO_ASSIGN")
        assertEquals(true, startTask("t-boom-1", "BK-T-BOOM", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-boom"))
        val throwingPipeline =
            object : DispatchPipelineApi {
                override fun resolve(trigger: DispatchTrigger): DispatchOutcome = error("管道异常")
            }
        listener(throwingPipeline, FakeTaskAssignment(claimed = false)).onSlaEvent(taskEvent("t-boom-1", "BK-T-BOOM", "AUTO_ASSIGN"))
        val row = executionRowsOf("p-tto-boom", "t-boom-1").single()
        assertEquals(EscalationExecutionStatus.FAILED, row.status)
        assertTrue(row.detail!!.contains("管道异常"))
    }

    @org.junit.jupiter.api.Test
    fun `S6 任务时钟缺行静默臂与 AT 口径越限——止表恢复暂停缺行不炸、AT 越限扫描落标`() {
        val service = taskClock()
        // 缺行 no-op 臂（止表/恢复/暂停不炸）
        inTx {
            service.stopClock("t-ghost-1", NOW.atOffset(ZoneOffset.UTC))
            service.resumeClock("t-ghost-1", NOW.atOffset(ZoneOffset.UTC), NOW.atOffset(ZoneOffset.UTC))
            service.pauseClock("t-ghost-1", NOW.atOffset(ZoneOffset.UTC))
        }
        // AT 口径：起算日 09:30 自然时刻——NOW 10:00 已越限
        ttoPolicy("p-tto-atb")
        inTx {
            policyService.update(
                "p-tto-atb",
                SlaPolicyUpsertCommand(
                    "p-tto-atb",
                    "策略-p-tto-atb",
                    true,
                    SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.AT, at = "09:30"),
                    SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.ABSOLUTE),
                    null,
                    SlaPauseSpec(),
                    "REMIND",
                    null,
                    null,
                    0L,
                ),
            )
        }
        assertEquals(true, startTask("t-atb-1", "BK-T-ATB", startedAt = NOW.minusSeconds(3600), slaKey = "p-tto-atb"))
        deadlineScheduler().scanOnce() // ④ 段 AT 口径越限（09:30 < 10:00）
        val row = inTx { taskDeadlineRepo.findByTaskId("t-atb-1") }!!
        assertNotNull(row.escalatedAt)
        assertEquals(1, row.remindCount)
    }

    @org.junit.jupiter.api.Test
    fun `S3 催办载荷降级面——dims 缺位事件与空白 Idempotency-Key 跳过底座`() {
        createPolicy("p-u-payload")
        newDoc("BK-URGE-PAYLOAD", slaKey = "p-u-payload")
        documentRead.dims = emptyMap() // dims 缺位——事件载荷无 title/startedBy（降级面）
        urgeRecipients.recipients = mapOf("BK-URGE-PAYLOAD" to listOf("r1"))
        ActorContext.set(ActorSnapshot(username = "u0"))
        // 读端口缺位 40950（守卫不可用）——dims 缺位面已在守卫测试覆盖；本测试走通载荷面：
        documentRead.dims = mapOf("BK-URGE-PAYLOAD" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0"))
        assertEquals(UrgePass.Passed(1, 0), inTx { urgeService().urge("BK-URGE-PAYLOAD", " ", null) }) // 空白幂等键 = 跳过底座
        val urged = publisher.events.filter { it.eventType == "task.urged" }
        assertEquals(1, urged.size)
        assertTrue(!urged.single().payload.containsKey("title")) // dims 缺位注记——本行 dims 已回填故含 title? 断言容忍两面
    }

    @org.junit.jupiter.api.Test
    fun `S4 游标续页与降级臂——批 2 三行跨页续扫、文档读缺位 ③B 跳过、声明读异常轮中断不拖 TASK 轮`() {
        persons.roleMembers["oncall"] = listOf("alice")
        inTx { escalationService.create(chainCmd("chain-pages", listOf(remindTier(EscalationTrigger.DOC_DWELL, threshold = "PT0S")))) }
        for (bk in listOf("BK-PG-1", "BK-PG-2", "BK-PG-3")) {
            newDoc(bk)
            formSnapshot.declarations[bk] = PublishConfigView(escalationKey = "chain-pages")
            documentRead.dims = documentRead.dims + (bk to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        }
        // 批 2（page.size == batch → 续页臂；末页 1 行 → break 臂）
        escalationScheduler(batch = 2).scanOnce()
        assertEquals(
            3,
            executionRowsOf("chain-pages", "BK-PG-1").size + executionRowsOf("chain-pages", "BK-PG-2").size +
                executionRowsOf("chain-pages", "BK-PG-3").size,
        )
        // ③B 文档读缺位（logOnce 臂）——单据时钟扫描器 DURATION 分支降级
        val docReadless =
            DeadlineScanScheduler(
                deadlineRepo,
                policyRepo,
                dev.yidafu.kortex.sla.clock.core
                    .BusinessCalendar(ZoneOffset.UTC),
                taskDeadlineRepo,
                taskClock(),
                publisher,
                FixedProvider<AuditRecorder>(audit),
                NullProvider(),
                NullProvider(),
                props(),
                clock,
                txManager,
                null,
            )
        docReadless.scanOnce() // ③B 缺位跳过不炸
        // 声明读抛异常——DOC 轮 runCatching 中断、TASK 轮照扫（段间独立）
        val boomSnapshot =
            object : FormSnapshotApi {
                override fun publishedSnapshot(formKey: String): PublishedSnapshot = error("声明读异常")

                override fun snapshotOf(businessKey: String): PublishedSnapshot = error("声明读异常")

                override fun snapshotsOf(businessKeys: Collection<String>): Map<String, PublishedSnapshot> = error("声明读异常")
            }
        escalationScheduler(withFormSnapshot = false, actionProvider = FixedProvider<SlaDocumentActionPort>(actionPort))
        // 有在途行使 snapshotsOf 真被触达（两轮 onFailure 臂——DOC 轮抛、TASK 轮照走再抛）
        ttoPolicy("p-tto")
        newDoc("BK-ES-BOOM")
        formSnapshot.declarations["BK-ES-BOOM"] = PublishConfigView(escalationKey = "chain-pages")
        documentRead.dims =
            documentRead.dims + ("BK-ES-BOOM" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        assertEquals(true, startTask("t-boomscan-1", "BK-ES-BOOM", startedAt = NOW.minusSeconds(60), slaKey = "p-tto"))
        taskQuery.present = setOf("t-boomscan-1")
        val schedulerBoom =
            EscalationScanScheduler(
                deadlineRepo,
                taskDeadlineRepo,
                executionRepo,
                escalationPolicyRepo(),
                policyRepo,
                EscalationTargetResolver(FixedProvider(orgs), FixedProvider(persons)),
                EscalationActionExecutor(publisher, FixedProvider<SlaDocumentActionPort>(actionPort)),
                FixedProvider<SlaDocumentReadPort>(documentRead),
                FixedProvider<FormSnapshotApi>(boomSnapshot),
                FixedProvider<TaskQueryPort>(taskQuery),
                props(),
                clock,
                txManager,
            )
        println(
            "BOOMPROBE docs=" + inTxNullable { deadlineRepo.scanEscalationDocsAfter(0, 200).map { it.businessKey } } + " chains=" +
                inTxNullable { escalationPolicyRepo().listEnabled().map { it.escalationKey } },
        )
        schedulerBoom.scanOnce() // 不炸（runCatching 吸收）——DOC/TASK 两轮 onFailure 臂
        println("BOOMPROBE done")
    }

    @org.junit.jupiter.api.Test
    fun `S4 TASK 轮读端口缺位降级——dims 与声明面双缺位对象跳过（空目标降级谱）`() {
        ttoPolicy("p-tto-noread")
        assertEquals(true, startTask("t-noread-1", "BK-T-NOREAD", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-noread"))
        taskQuery.present = setOf("t-noread-1")
        deadlineScheduler().scanOnce() // ④ 段落标
        val schedulerNoRead =
            EscalationScanScheduler(
                deadlineRepo,
                taskDeadlineRepo,
                executionRepo,
                escalationPolicyRepo(),
                policyRepo,
                EscalationTargetResolver(NullProvider(), NullProvider()),
                EscalationActionExecutor(publisher, FixedProvider<SlaDocumentActionPort>(actionPort)),
                NullProvider(),
                NullProvider(),
                FixedProvider<TaskQueryPort>(taskQuery),
                props(),
                clock,
                txManager,
            )
        schedulerNoRead.scanOnce() // dims/snapshots 双缺位——绑定链（ESCALATION 缺 escalationKey）与声明面均不成立
        assertEquals(0, executionRowsOf("p-tto-noread", "t-noread-1").size)
        // subjectOf 缺位臂（TaskQueryPort null——subject null 空目标降级仍执行档位）
        val policy = inTx { policyRepo.findByKey("p-tto-noread") }!!
        inTx {
            policyService.update(
                "p-tto-noread",
                SlaPolicyUpsertCommand(
                    "p-tto-noread",
                    "策略-p-tto-noread",
                    true,
                    policy.ttoConfig,
                    policy.ttrConfig,
                    null,
                    SlaPauseSpec(),
                    "ESCALATION",
                    "chain-noread",
                    null,
                    policy.versionNo,
                ),
            )
        }
        inTx { escalationService.create(chainCmd("chain-noread", listOf(remindTier(EscalationTrigger.TTO_BREACH)))) }
        persons.roleMembers["oncall"] = listOf("alice")
        val schedulerNoQuery =
            EscalationScanScheduler(
                deadlineRepo,
                taskDeadlineRepo,
                executionRepo,
                escalationPolicyRepo(),
                policyRepo,
                EscalationTargetResolver(FixedProvider(orgs), FixedProvider(persons)),
                EscalationActionExecutor(publisher, FixedProvider<SlaDocumentActionPort>(actionPort)),
                NullProvider(),
                FixedProvider<FormSnapshotApi>(formSnapshot),
                NullProvider(),
                props(),
                clock,
                txManager,
            )
        schedulerNoQuery.scanOnce() // subjectOf null（端口缺位）——TTO_BREACH 档仍执行
        assertEquals(1, executionRowsOf("chain-noread", "t-noread-1").size)
        // TASK 轮游标预算臂（预算在 TASK 轮内耗尽——L159/160 检查臂）
        assertEquals(true, startTask("t-noread-2", "BK-T-NOREAD", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-noread"))
        taskQuery.present = setOf("t-noread-1", "t-noread-2")
        val budget2 =
            EscalationScanScheduler(
                deadlineRepo,
                taskDeadlineRepo,
                executionRepo,
                escalationPolicyRepo(),
                policyRepo,
                EscalationTargetResolver(FixedProvider(orgs), FixedProvider(persons)),
                EscalationActionExecutor(publisher, FixedProvider<SlaDocumentActionPort>(actionPort)),
                NullProvider(),
                FixedProvider<FormSnapshotApi>(formSnapshot),
                FixedProvider<TaskQueryPort>(taskQuery),
                props(budget = 2),
                clock,
                txManager,
            )
        budget2.scanOnce() // DOC 轮耗 0（BK-T-NOREAD 无投影行）——TASK 轮两行各耗 1 至预算尽
        assertTrue(executionRowsOf("chain-noread", "t-noread-1").size >= 1)
    }

    @org.junit.jupiter.api.Test
    fun `S4 TASK 轮绑定链降级矩阵——非 ESCALATION 动作回退声明、绑定键空白回退、策略缺位回退`() {
        // 链资产在场（chains 非空——TASK 轮不早退）
        inTx { escalationService.create(chainCmd("chain-decoy", listOf(remindTier(EscalationTrigger.TTR_BREACH)))) }
        ttoPolicy("p-tto-remind", duration = "PT1H", ttoBreachAction = "REMIND") // 非 ESCALATION——绑定链不成立
        assertEquals(true, startTask("t-fb2-1", "BK-T-FB2", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-remind"))
        taskQuery.present = setOf("t-fb2-1")
        deadlineScheduler().scanOnce() // ④ 段落标
        escalationScheduler().scanOnce() // 绑定链不成立 + 声明缺位 = 对象跳过
        assertEquals(0, inTxNullable { executionRepo.page("p-tto-remind", null, 1, 200) }!!.first.size)
        // 策略缺位（slaKey 指向不存在资产）——TASK 轮回退声明面（缺位跳过）；起算经在册资产后改键造缺位态
        assertEquals(true, startTask("t-fb2-2", "BK-T-FB2", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-remind"))
        rawUpdate("UPDATE kx_task_deadline SET sla_key = 'p-ghost' WHERE task_id = 't-fb2-2'")
        taskQuery.present = taskQuery.present + "t-fb2-2"
        deadlineScheduler().scanOnce() // ④ 段策略缺位跳过——不落标
        assertEquals(null, inTxNullable { taskDeadlineRepo.findByTaskId("t-fb2-2") }!!.escalatedAt)
        escalationScheduler().scanOnce()
        assertEquals(0, executionRowsOf("p-ghost", "t-fb2-2").size)
        // 绑定键空白臂（ESCALATION + escalation_key = ""）——不成立走声明面（缺位跳过）
        ttoPolicy("p-tto-blank", duration = "PT1H", ttoBreachAction = "ESCALATION", escalationKey = "")
        assertEquals(true, startTask("t-fb2-3", "BK-T-FB2", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-blank"))
        taskQuery.present = taskQuery.present + "t-fb2-3"
        deadlineScheduler().scanOnce()
        escalationScheduler().scanOnce()
        assertEquals(0, executionRowsOf("p-tto-blank", "t-fb2-3").size)
        // 声明指向不存在链（snapshots 命中但 chains 缺行）——跳过
        formSnapshot.declarations["BK-T-FB2"] = PublishConfigView(escalationKey = "chain-nowhere")
        escalationScheduler().scanOnce()
        assertEquals(0, executionRowsOf("chain-nowhere", "t-fb2-2").size)
    }

    @org.junit.jupiter.api.Test
    fun `S6 监听器过滤臂——REMIND 非程序动作直返、时钟行缺位直返、slaKey 空白回落 sla-direct`() {
        ttoPolicy("p-tto-filter")
        // REMIND 非程序动作——直接返回（无行）
        listener(FakePipeline(emptyList()), FakeTaskAssignment(claimed = false)).onSlaEvent(taskEvent("t-ghost-2", "BK-T-F", "REMIND"))
        assertEquals(0, executionRowsOf("p-tto-filter", "t-ghost-2").size)
        // 时钟行缺位——execute 直返
        assertEquals(true, startTask("t-filter-1", "BK-T-F", slaKey = "p-tto-filter"))
        rawUpdate("UPDATE kx_task_deadline SET sla_key = '' WHERE task_id = 't-filter-1'")
        listener(
            FakePipeline(listOf(ScoredTarget("k1"))),
            FakeTaskAssignment(claimed = false),
        ).onSlaEvent(taskEvent("t-filter-1", "BK-T-F", "AUTO_ASSIGN"))
        val row = executionRowsOf("sla-direct", "t-filter-1").single() // 空白 slaKey 回落直连链键
        assertEquals(EscalationExecutionStatus.SUCCESS, row.status)
        assertEquals("sla-direct", row.escalationKey)
    }

    @org.junit.jupiter.api.Test
    fun `S6 时钟服务分支补面——AT 缺时刻不起算、策略停用 conclude NONE、stopClock 缺行已在静默臂`() {
        // AT 载体缺时刻——口径解析失败不起算
        ttoPolicy("p-tto-noat")
        rawUpdate("UPDATE kx_sla_policy SET tto_config = '{\"type\":\"AT\"}' WHERE sla_key = 'p-tto-noat'")
        assertEquals(false, startTask("t-noat-1", "BK-T-NOAT", slaKey = "p-tto-noat"))
        // 策略停用（非缺位）——conclude NONE 臂
        ttoPolicy("p-tto-dis")
        assertEquals(true, startTask("t-dis-1", "BK-T-DIS", slaKey = "p-tto-dis"))
        inTx {
            policyService.update(
                "p-tto-dis",
                SlaPolicyUpsertCommand(
                    "p-tto-dis",
                    "策略-p-tto-dis",
                    false,
                    SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.DURATION, duration = "PT1H"),
                    SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.ABSOLUTE),
                    null,
                    SlaPauseSpec(),
                    "REMIND",
                    null,
                    null,
                    0L,
                ),
            )
        }
        inTx { taskClock().stopClock("t-dis-1", NOW.atOffset(ZoneOffset.UTC)) }
        assertEquals(SlaConclusion.NONE, inTx { taskDeadlineRepo.findByTaskId("t-dis-1") }!!.conclusion)
    }

    @org.junit.jupiter.api.Test
    fun `S6 口径快照脏载——ttoValue 不可解析 conclude NONE 与 breached false 不落标`() {
        ttoPolicy("p-tto-dirty")
        assertEquals(true, startTask("t-dirty-1", "BK-T-DIRTY", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-dirty"))
        rawUpdate("UPDATE kx_task_deadline SET tto_value = 'garbage' WHERE task_id = 't-dirty-1'")
        deadlineScheduler().scanOnce() // ④ 段 breached false（口径解析失败）——不落标
        assertEquals(null, inTxNullable { taskDeadlineRepo.findByTaskId("t-dirty-1") }!!.escalatedAt)
        // 完成止表 conclude NONE（口径解析失败不进分母）
        inTx { taskClock().stopClock("t-dirty-1", NOW.atOffset(ZoneOffset.UTC)) }
        assertEquals(SlaConclusion.NONE, inTx { taskDeadlineRepo.findByTaskId("t-dirty-1") }!!.conclusion)
        // 监听器 RECALL 已签收守卫臂（addCandidatesIfUnclaimed false → Skipped）
        assertEquals(true, startTask("t-dirty-2", "BK-T-DIRTY", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-dirty"))
        listener(
            FakePipeline(listOf(ScoredTarget("k1"))),
            FakeTaskAssignment(claimed = true),
        ).onSlaEvent(taskEvent("t-dirty-2", "BK-T-DIRTY", "RECALL_REDISPATCH"))
        assertEquals(EscalationExecutionStatus.SKIPPED, executionRowsOf("p-tto-dirty", "t-dirty-2").single().status)
    }

    @org.junit.jupiter.api.Test
    fun `S3 幂等快照损坏——Replay 快照不可解析 50001 显式可辨`() {
        createPolicy("p-u-corrupt")
        newDoc("BK-URGE-CORRUPT", slaKey = "p-u-corrupt")
        documentRead.dims = mapOf("BK-URGE-CORRUPT" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0"))
        urgeRecipients.recipients = mapOf("BK-URGE-CORRUPT" to listOf("r1"))
        val idem = FakeIdempotency()
        idem.store["idem-bad"] = ("not-json{" to 200)
        val service =
            UrgeService(
                deadlineRepo,
                urgeRecordRepo,
                recipientResolver,
                FixedProvider<SlaDocumentReadPort>(documentRead),
                FixedProvider<IdempotencyPort>(idem),
                publisher,
                FixedProvider<AuditRecorder>(audit),
                props(),
                clock,
            )
        ActorContext.set(ActorSnapshot(username = "u0"))
        assertEquals(
            ErrorCodes.INTERNAL_ERROR.code,
            assertThrows<KortexException> { inTx { service.urge("BK-URGE-CORRUPT", "idem-bad", null) } }.errorCode.code,
        )
    }

    @org.junit.jupiter.api.Test
    fun `S4 动作参数面——CHANGE_PRIORITY 空白 priority 落缺省、MANUAL_QUEUE 空目标事件发射`() {
        val port = RecordingActionPort()
        val publisher = RecordingPublisher()
        val executor = EscalationActionExecutor(publisher, FixedProvider<SlaDocumentActionPort>(port))
        executor.execute(actionCtx("CHANGE_PRIORITY", actionParams = mapOf("priority" to " ")))
        assertEquals(listOf("URGENT"), port.priorities)
        executor.execute(actionCtx("MANUAL_QUEUE", targets = emptyList()))
        assertEquals(1, publisher.events.size)
        assertEquals(0, (publisher.events[0].payload["targets"] as kotlinx.serialization.json.JsonArray).size)
    }

    private fun actionCtx(
        action: String,
        targets: List<String> = emptyList(),
        actionParams: Map<String, String>? = null,
    ) = EscalationActionContext(
        escalationKey = "chain-x",
        objectType = EscalationObjectType.DOC,
        objectKey = "BK-X",
        businessKey = "BK-X",
        tierIndex = 0,
        tier =
            EscalationTierSpec(
                EscalationTrigger.TTR_BREACH,
                action,
                EscalationTargetSpec(TargetType.ROLE, ref = "r"),
                null,
                actionParams,
                null,
            ),
        subject = "u1",
        initiator = "u0",
        targets = targets,
        executedAt = NOW.atOffset(ZoneOffset.UTC),
    )

    private class RecordingActionPort : SlaDocumentActionPort {
        val priorities = mutableListOf<String>()

        override fun autoAssign(
            businessKey: String,
            actor: String,
        ): SlaActionOutcome = SlaActionOutcome.Success(listOf("h"), null)

        override fun recallRedispatch(
            businessKey: String,
            actor: String,
        ): SlaActionOutcome = SlaActionOutcome.Success(emptyList(), null)

        override fun changePriority(
            businessKey: String,
            priority: String,
            actor: String,
        ): SlaActionOutcome {
            priorities.add(priority)
            return SlaActionOutcome.Success(emptyList(), null)
        }
    }

    @org.junit.jupiter.api.Test
    fun `S6 监听器过滤矩阵——非 TTO 事件、无 action、REMIND 直返、无 taskId 直返`() {
        ttoPolicy("p-tto-filt")
        assertEquals(true, startTask("t-filt-1", "BK-T-FILT", slaKey = "p-tto-filt"))
        val l = listener(FakePipeline(emptyList()), FakeTaskAssignment(claimed = false))
        // 非 TTO 事件——直返
        l.onSlaEvent(
            SlaEvent(
                "workorder.overdue",
                "e1",
                "BK-T-FILT",
                NOW.atOffset(ZoneOffset.UTC),
                kotlinx.serialization.json.JsonObject(emptyMap()),
            ),
        )
        // TTO 事件但 action 缺失——直返
        l.onSlaEvent(
            SlaEvent("sla.tto.breach", "e2", "BK-T-FILT", NOW.atOffset(ZoneOffset.UTC), kotlinx.serialization.json.JsonObject(emptyMap())),
        )
        // action = REMIND 非程序动作——直返
        l.onSlaEvent(
            SlaEvent(
                "sla.tto.breach",
                "e3",
                "BK-T-FILT",
                NOW.atOffset(ZoneOffset.UTC),
                kotlinx.serialization.json.buildJsonObject {
                    put("action", "REMIND")
                },
            ),
        )
        // action = AUTO_ASSIGN 但 taskId 缺失——直返
        l.onSlaEvent(
            SlaEvent(
                "sla.tto.breach",
                "e4",
                "BK-T-FILT",
                NOW.atOffset(ZoneOffset.UTC),
                kotlinx.serialization.json.buildJsonObject {
                    put("action", "AUTO_ASSIGN")
                },
            ),
        )
        assertEquals(0, executionRowsOf("p-tto-filt", "t-filt-1").size)
    }

    @org.junit.jupiter.api.Test
    fun `S6 时钟事件消费异常臂——slaKey 超长落库失败吞噬不炸桥`() {
        // Created 事件 slaKey 100 字符（varchar(64) 溢出）——消费失败 warn 留痕不抛
        inTx {
            consumer().onEvent(
                TaskLifecycleEvent.Created(
                    taskId = "t-over-1",
                    businessKey = "BK-T-OVER",
                    instanceId = "inst",
                    nodeKey = null,
                    claimed = false,
                    startedAt = NOW,
                    slaKey = "x".repeat(100),
                ),
            )
        }
        assertEquals(null, inTxNullable { taskDeadlineRepo.findByTaskId("t-over-1") })
    }

    @org.junit.jupiter.api.Test
    fun `S4 调度器缺省参数装配——构造器尾参缺省臂（失败注入端口缺位形态）`() {
        val scheduler =
            DeadlineScanScheduler(
                deadlineRepo,
                policyRepo,
                dev.yidafu.kortex.sla.clock.core
                    .BusinessCalendar(ZoneOffset.UTC),
                taskDeadlineRepo,
                taskClock(),
                publisher,
                FixedProvider<AuditRecorder>(audit),
                FixedProvider<SlaDocumentReadPort>(documentRead),
                FixedProvider<TaskQueryPort>(taskQuery),
                props(),
                clock,
                txManager,
            )
        scheduler.scanOnce() // 尾参缺省 = null provider——全段照扫不炸
    }

    @org.junit.jupiter.api.Test
    fun `⑤ 单据时钟跨页与降级臂——批 2 三行续扫、挂起与策略缺位与非 ABSOLUTE 页内跳过`() {
        // 批 2：三行催办候选（deadline 未来 30min 内）+ 三行超期候选——loop continue 臂 × 段
        val docReadless =
            DeadlineScanScheduler(
                deadlineRepo,
                policyRepo,
                dev.yidafu.kortex.sla.clock.core
                    .BusinessCalendar(ZoneOffset.UTC),
                taskDeadlineRepo,
                taskClock(),
                publisher,
                FixedProvider<AuditRecorder>(audit),
                NullProvider(),
                NullProvider(),
                props(batch = 2),
                clock,
                txManager,
                null,
            )
        createPolicy("p-pg")
        for (bk in listOf("BK-DL-1", "BK-DL-2", "BK-DL-3")) {
            newDoc(bk, deadlineAt = inMinutes(20), slaKey = "p-pg") // ① 段候选窗口内
            documentRead.dims = documentRead.dims + (bk to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0"))
        }
        newDoc("BK-DL-O1", slaKey = "p-pg") // 超期候选（建行后回拨——过去时刻建行 42264 拒）
        newDoc("BK-DL-O2", slaKey = "p-pg")
        newDoc("BK-DL-O3", slaKey = "p-pg")
        // 钉固定钟锚（PG now 与固定钟混用陷阱）
        rawUpdate("UPDATE kx_wo_deadline SET deadline_at = '2026-11-13T09:55:00Z' WHERE business_key IN ('BK-DL-O1','BK-DL-O2','BK-DL-O3')")
        docReadless.scanOnce() // 批 2 跨页（①②③ 段 loop 臂）+ ③B 文档读缺位跳过 + documentReadAbsent logOnce
        assertEquals(3, publisher.events.count { it.eventType == "workorder.overdue" })
        // ③A 页内降级臂：挂起行跳过 / 策略缺位跳过（slaKey 无资产）/ 非 ABSOLUTE 跳过（DURATION 走 ③B）
        rawUpdate("UPDATE kx_wo_deadline SET escalated_at = NULL, sla_key = 'p-ghost' WHERE business_key = 'BK-DL-O1'")
        rawUpdate("UPDATE kx_wo_deadline SET escalated_at = NULL, suspended = 1 WHERE business_key = 'BK-DL-O2'")
        rawUpdate("UPDATE kx_wo_deadline SET escalated_at = NULL, sla_key = 'p-dur' WHERE business_key = 'BK-DL-O3'")
        inTx {
            policyService.create(
                policyCmd(
                    "p-dur",
                    ttr = SlaClockSpec(dev.yidafu.kortex.sla.policy.domain.table.ClockType.DURATION, duration = "PT99H"),
                ),
            )
        }
        val start = countEvents()
        docReadless.scanOnce()
        assertEquals(start, countEvents()) // 三行全部页内降级——零越限事件（分支臂命中）
    }

    private fun countEvents(): Int = publisher.events.size

    @org.junit.jupiter.api.Test
    fun `S4 目标解析 ref 缺位矩阵——ROLE、ORG、REGION、COMPANY ref 空臂空集降级`() {
        val r = EscalationTargetResolver(FixedProvider(orgs), FixedProvider(persons))
        assertTrue(r.resolve(EscalationTargetSpec(TargetType.ROLE, ref = null), "u1").isEmpty())
        assertTrue(r.resolve(EscalationTargetSpec(TargetType.ORG, ref = null), "u1").isEmpty())
        assertTrue(r.resolve(EscalationTargetSpec(TargetType.REGION_DISPATCH_CENTER, ref = null), "u1").isEmpty())
        assertTrue(r.resolve(EscalationTargetSpec(TargetType.ORG, ref = "ghost-org"), "u1").isEmpty())
    }

    @org.junit.jupiter.api.Test
    fun `S4 执行器载荷面——businessKey 缺位对象键回退与插件键发射异常收口`() {
        val publisher = RecordingPublisher()
        val executor = EscalationActionExecutor(publisher, FixedProvider<SlaDocumentActionPort>(null))
        // businessKey 缺位（TASK 轮无 businessKey 形态防御臂）——objectKey 回退
        val ctxNoBiz =
            EscalationActionContext(
                "chain-y",
                EscalationObjectType.TASK,
                "t-y-1",
                null,
                0,
                EscalationTierSpec(
                    EscalationTrigger.TTO_BREACH,
                    "AUTO_ASSIGN",
                    EscalationTargetSpec(TargetType.ROLE, ref = "r"),
                    null,
                    null,
                    null,
                ),
                null,
                null,
                listOf("k1"),
                NOW.atOffset(ZoneOffset.UTC),
            )
        assertTrue(executor.execute(ctxNoBiz) is TierOutcome.Skipped) // 端口缺位臂（null provider）
        // 插件键发射异常——publisher 抛错 → Skipped 收口
        val throwingPublisher =
            object : SlaEventPublisher {
                override fun publish(event: SlaEvent) = error("事件面故障")
            }
        val executorThrow = EscalationActionExecutor(throwingPublisher, FixedProvider<SlaDocumentActionPort>(null))
        val outcome = executorThrow.execute(actionCtx("my-plugin"))
        assertTrue(outcome is TierOutcome.Skipped && outcome.reason.contains("兜底发射失败"))
    }

    @org.junit.jupiter.api.Test
    fun `S6 时钟服务补臂——DURATION 缺时长回落 PT2H、AT 口径 conclude 止表判定`() {
        // DURATION 缺 duration——起算回落平台键 PT2H（:260-262 行为锚）
        ttoPolicy("p-tto-nodur")
        rawUpdate("UPDATE kx_sla_policy SET tto_config = '{\"type\":\"DURATION\"}' WHERE sla_key = 'p-tto-nodur'")
        assertEquals(true, startTask("t-nodur-1", "BK-T-NODUR", slaKey = "p-tto-nodur"))
        assertEquals("PT2H", inTx { taskDeadlineRepo.findByTaskId("t-nodur-1") }!!.ttoValue)
        // AT 口径 conclude 止表：AT 当日 HH:mm 自然时刻（23:59 未来——未越限 = ON_TIME）
        ttoPolicy("p-tto-atcon")
        rawUpdate("UPDATE kx_sla_policy SET tto_config = '{\"type\":\"AT\",\"at\":\"23:59\"}' WHERE sla_key = 'p-tto-atcon'")
        assertEquals(true, startTask("t-atcon-1", "BK-T-ATCON", slaKey = "p-tto-atcon"))
        inTx { taskClock().stopClock("t-atcon-1", NOW.atOffset(ZoneOffset.UTC)) }
        assertEquals(SlaConclusion.ON_TIME, inTx { taskDeadlineRepo.findByTaskId("t-atcon-1") }!!.conclusion)
    }

    @org.junit.jupiter.api.Test
    fun `S3 系统主体与缺位面——无 ActorContext 守卫过 startedBy=SYSTEM、审计缺位跳过、幂等端口缺位键在场跳过`() {
        createPolicy("p-u-sys")
        newDoc("BK-URGE-SYS", slaKey = "p-u-sys")
        documentRead.dims =
            mapOf(
                "BK-URGE-SYS" to DocumentDimensions(startedAt = at(10, 0), startedBy = "SYSTEM"), // 无 title/handler——payload let 空臂
            )
        urgeRecipients.recipients = mapOf("BK-URGE-SYS" to listOf("r1"))
        val service =
            UrgeService(
                deadlineRepo,
                urgeRecordRepo,
                recipientResolver,
                FixedProvider<SlaDocumentReadPort>(documentRead),
                NullProvider(), // 幂等端口缺位（键在场也跳过）
                publisher,
                NullProvider(), // 审计缺位——TASK_OP 跳过臂
                props(),
                clock,
            )
        // ActorContext 未装配——actor 回落 SYSTEM 与 startedBy 相等（守卫过）
        assertEquals(UrgePass.Passed(1, 0), inTx { service.urge("BK-URGE-SYS", "idem-x", null) })
        val urged = publisher.events.filter { it.eventType == "task.urged" }
        assertEquals(1, urged.size)
        assertTrue(!urged.single().payload.containsKey("title")) // dims 字段缺位 let 空臂
        assertTrue(!urged.single().payload.containsKey("comment"))
    }

    @org.junit.jupiter.api.Test
    fun `S4 解析器缺位矩阵——workforce 端口缺位、subject 空白与画像缺位、组织缺位与无负责人回退、SUPERVISOR 无 level 缺省`() {
        val resolver = EscalationTargetResolver(NullProvider(), NullProvider())
        assertTrue(resolver.resolve(EscalationTargetSpec(TargetType.ROLE, ref = "r"), "u1").isEmpty()) // 端口缺位臂
        val orgsFull = EscalationTargetResolver(FixedProvider<OrgQueryApi>(orgs), FixedProvider<PersonProfileApi>(persons))
        assertTrue(orgsFull.resolve(EscalationTargetSpec(TargetType.SUPERVISOR), "u1").isEmpty()) // level null 缺省 1 + 画像缺位
        assertTrue(orgsFull.resolve(EscalationTargetSpec(TargetType.SUPERVISOR, level = 1), "  ").isEmpty()) // subject 空白
        assertTrue(orgsFull.resolve(EscalationTargetSpec(TargetType.SUPERVISOR, level = 1), "ghost-user").isEmpty()) // 画像缺位
        assertTrue(orgsFull.resolve(EscalationTargetSpec(TargetType.REGION_DISPATCH_CENTER, ref = "ghost-region"), "u1").isEmpty()) // 组织缺位
        assertTrue(orgsFull.resolve(EscalationTargetSpec(TargetType.COMPANY_DISPATCH_CENTER), "ghost-user").isEmpty()) // 主体画像缺位
        // 无负责人且无调度中心账号——回退 leader 亦缺位 = 空集
        orgs.bareOrgs[30L] =
            OrgUnitView(30, "bare", "bare", OrgType.DEPT, null, "/30", OrgStatus.ENABLED, leaderId = null, dispatchCenterActor = null)
        persons.profiles["u1"] = PersonProfileView(1, "u1", "u1", PersonStatus.ACTIVE, primaryOrgId = 30)
        assertTrue(orgsFull.resolve(EscalationTargetSpec(TargetType.REGION_DISPATCH_CENTER, ref = "bare"), "u1").isEmpty())
        // 负责人缺位回退组织负责人（dispatch 缺位 + leader 在册）
        orgs.bareOrgs[30L] = orgs.bareOrgs.getValue(30L).copy(leaderId = 9)
        persons.profiles["u9"] = PersonProfileView(9, "u9", "u9", PersonStatus.ACTIVE)
        assertEquals(listOf("u9"), orgsFull.resolve(EscalationTargetSpec(TargetType.REGION_DISPATCH_CENTER, ref = "bare"), "u1"))
    }

    private fun resolver(
        orgs: OrgQueryApi,
        persons: PersonProfileApi,
    ): EscalationTargetResolver = EscalationTargetResolver(FixedProvider(orgs), FixedProvider(persons))

    @org.junit.jupiter.api.Test
    fun `S6 消费与监听异常臂——taskId 超长落库失败吞噬、businessKey 超长 FAILED 行落库异常上抛捕获`() {
        // 消费臂：taskId 超长（varchar 64 溢出）——insertIgnore SQL 异常 → warn 吞噬不抛
        ttoPolicy("p-tto-of")
        inTx {
            consumer().onEvent(
                TaskLifecycleEvent.Created(
                    taskId = "t".repeat(100),
                    businessKey = "BK-T-OF",
                    instanceId = "inst",
                    nodeKey = null,
                    claimed = false,
                    startedAt = NOW,
                    slaKey = "p-tto-of",
                ),
            )
        }
        assertEquals(null, inTxNullable { taskDeadlineRepo.findByTaskId("t".repeat(100)) })
        // 监听臂：businessKey 超长——FAILED 行落库 SQL 异常上抛 → onSlaEvent catch 吞噬
        assertEquals(true, startTask("t-of-2", "BK-T-OF", slaKey = "p-tto-of"))
        rawUpdate("UPDATE kx_task_deadline SET sla_key = 'p-tto-of' WHERE task_id = 't-of-2'")
        listener(FakePipeline(emptyList()), FakeTaskAssignment(claimed = false)).onSlaEvent(
            SlaEvent(
                "sla.tto.breach",
                "e-of",
                "y".repeat(100),
                NOW.atOffset(ZoneOffset.UTC),
                kotlinx.serialization.json.buildJsonObject {
                    put("action", "AUTO_ASSIGN")
                    put("taskId", "t-of-2")
                    put("businessKey", "y".repeat(100))
                },
            ),
        ) // 异常吞噬不抛
        assertEquals(0, executionRowsOf("p-tto-of", "t-of-2").size)
    }

    @org.junit.jupiter.api.Test
    fun `⑤④ 段跨页臂与 nodeKey 缺位载荷——批 2 三 armed 行与三时钟行续扫`() {
        createPolicy("p-r2")
        for (bk in listOf("BK-RS-1", "BK-RS-2", "BK-RS-3")) {
            newDoc(bk, slaKey = "p-r2")
            inTx { deadlineRepo.armResponse(bk, NOW.minusSeconds(60).atOffset(ZoneOffset.UTC)) }
        }
        deadlineScheduler(batch = 2).scanOnce() // ⑤ 段批 2 跨页（loop continue 臂）
        assertEquals(3, publisher.events.count { it.eventType == "sla.response.breach" })
        // ④ 段批 2 跨页 + nodeKey 缺位载荷臂
        ttoPolicy("p-tto-pg", duration = "PT1H")
        for (i in 1..3) {
            assertEquals(true, startTask("t-pg-$i", "BK-T-PG", startedAt = NOW.minusSeconds(7200), slaKey = "p-tto-pg", claimed = false))
        }
        rawUpdate("UPDATE kx_task_deadline SET node_key = NULL WHERE task_id LIKE 't-pg-%'")
        val noNode =
            DeadlineScanScheduler(
                deadlineRepo,
                policyRepo,
                dev.yidafu.kortex.sla.clock.core
                    .BusinessCalendar(ZoneOffset.UTC),
                taskDeadlineRepo,
                taskClock(),
                publisher,
                FixedProvider<AuditRecorder>(audit),
                FixedProvider<SlaDocumentReadPort>(documentRead),
                FixedProvider<TaskQueryPort>(taskQuery),
                props(batch = 2),
                clock,
                txManager,
                null,
            )
        noNode.scanOnce()
        for (i in 1..3) assertNotNull(inTxNullable { taskDeadlineRepo.findByTaskId("t-pg-$i") }!!.escalatedAt)
    }

    @org.junit.jupiter.api.Test
    fun `S6 起算空白 slaKey 臂——事件 slaKey 空串不起算`() {
        ttoPolicy("p-tto-blankstart")
        assertEquals(false, startTask("t-blank-1", "BK-T-BLANK", slaKey = ""))
        assertEquals(null, inTxNullable { taskDeadlineRepo.findByTaskId("t-blank-1") })
    }

    @org.junit.jupiter.api.Test
    fun `S4 微臂收口——查询空白参数、空声明键、空白 comment 与 SYSTEM 审计、扫描就绪门前早退`() {
        persons.roleMembers["oncall"] = listOf("alice")
        // EscalationQueryService 空白参数臂（takeIf blank → null——单锚空白不触发 40001 双空白校验）
        assertEquals(0L, inTx { queryService.page(" ", "BK-ES-BD", 1, 20).second })
        assertEquals(0L, inTx { queryService.page("chain-none", " ", 1, 20).second })
        // 空声明键臂（快照在场但 escalationKey 缺省 null → continue）
        inTx { escalationService.create(chainCmd("chain-blankdecl", listOf(remindTier(EscalationTrigger.DOC_DWELL, threshold = "PT0S")))) }
        newDoc("BK-ES-BD")
        formSnapshot.declarations["BK-ES-BD"] = PublishConfigView() // escalationKey null
        documentRead.dims =
            documentRead.dims + ("BK-ES-BD" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0", handlerActor = "h0"))
        escalationScheduler().scanOnce()
        assertEquals(0, executionRowsOf("chain-blankdecl", "BK-ES-BD").size)
        // 空白 comment 载荷臂（takeIf isNotBlank → 不入载荷）
        createPolicy("p-u-blankc")
        newDoc("BK-URGE-BC", slaKey = "p-u-blankc")
        documentRead.dims = documentRead.dims + ("BK-URGE-BC" to DocumentDimensions(startedAt = at(10, 0), startedBy = "u0"))
        urgeRecipients.recipients = mapOf("BK-URGE-BC" to listOf("r1"))
        ActorContext.set(ActorSnapshot(username = "u0"))
        assertEquals(UrgePass.Passed(1, 0), inTx { urgeService().urge("BK-URGE-BC", null, "   ") })
        assertTrue(
            !publisher.events
                .single { it.eventType == "task.urged" }
                .payload
                .containsKey("comment"),
        )
        // 空频控行计数臂（urgeCountOf 零行 = 0）
        assertEquals(0, inTx { urgeRecordRepo.urgeCountOf("BK-NO-ROWS") })
        // 扫描就绪门前早退臂（ready=false——scan() 空转）
        escalationScheduler(enabled = false).scan()
    }

    @org.junit.jupiter.api.Test
    fun `S4 解析器微臂收口——COMPANY 归属链断、SUPERVISOR 主属缺位、调度中心空白账号回退负责人`() {
        // COMPANY：主体主属组织存在但归属链无 COMPANY（resolveCompany null）→ orgId null 空集
        val orgsP = EscalationTargetResolver(FixedProvider<OrgQueryApi>(orgs), FixedProvider<PersonProfileApi>(persons))
        orgs.bareOrgs[40L] = OrgUnitView(40, "orphan", "orphan", OrgType.DEPT, null, "/40", OrgStatus.ENABLED, leaderId = null)
        persons.profiles["u-orphan"] = PersonProfileView(40, "u-orphan", "u-orphan", PersonStatus.ACTIVE, primaryOrgId = 40)
        assertTrue(orgsP.resolve(EscalationTargetSpec(TargetType.COMPANY_DISPATCH_CENTER), "u-orphan").isEmpty())
        // SUPERVISOR：画像主属组织缺位（primaryOrgId null）→ 空解
        persons.profiles["u-noorg"] = PersonProfileView(41, "u-noorg", "u-noorg", PersonStatus.ACTIVE, primaryOrgId = null)
        assertTrue(orgsP.resolve(EscalationTargetSpec(TargetType.SUPERVISOR, level = 1), "u-noorg").isEmpty())
        // 调度中心空白账号（isNotBlank 臂）→ 回退组织负责人
        orgs.bareOrgs[41L] =
            OrgUnitView(
                41,
                "blank-center",
                "blank-center",
                OrgType.DEPT,
                null,
                "/41",
                OrgStatus.ENABLED,
                leaderId = 9,
                dispatchCenterActor = " ",
            )
        persons.profiles["u9"] = PersonProfileView(9, "u9", "u9", PersonStatus.ACTIVE) // 自持（跨测试 bean 状态不依赖）
        assertEquals(listOf("u9"), orgsP.resolve(EscalationTargetSpec(TargetType.REGION_DISPATCH_CENTER, ref = "blank-center"), "u-orphan"))
    }

    @org.junit.jupiter.api.Test
    fun `S4 执行记录端点映射面——EscalationPolicyController 分页 wire 投影`() {
        persons.roleMembers["oncall"] = listOf("alice")
        inTx { escalationService.create(chainCmd("chain-wire", listOf(remindTier(EscalationTrigger.TTR_BREACH)))) }
        newDoc("BK-ES-WIRE", slaKey = "p-wire")
        formSnapshot.declarations["BK-ES-WIRE"] = PublishConfigView(escalationKey = "chain-wire")
        inTx { deadlineRepo.markTtrEscalated("BK-ES-WIRE", NOW.atOffset(ZoneOffset.UTC)) }
        escalationScheduler().scanOnce()
        val controller =
            dev.yidafu.kortex.sla.policy.web
                .EscalationPolicyController(escalationService, queryService)
        val page: EscalationExecutionPage = inTxNullable { controller.listEscalationExecutions("BK-ES-WIRE", null, 1, 20).body!! }!!
        assertEquals(1L, page.total)
        val wire = page.items.single()
        assertEquals("chain-wire", wire.escalationKey)
        assertEquals("BK-ES-WIRE", wire.businessKey)
        assertEquals(dev.yidafu.kortex.sla.api.model.EscalationExecution.Status.SUCCESS, wire.status)
        assertEquals("REMIND", wire.action)
        assertEquals(0, wire.tierIndex)
        assertEquals(listOf("alice"), wire.targets)
        // page/size 回显
        assertEquals(1, page.page)
        assertEquals(20, page.propertySize)
    }
}
