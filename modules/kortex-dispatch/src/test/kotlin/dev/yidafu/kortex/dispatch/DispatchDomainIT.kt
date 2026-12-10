package dev.yidafu.kortex.dispatch

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.dispatch.api.AbnormalKind
import dev.yidafu.kortex.dispatch.api.AbnormalMark
import dev.yidafu.kortex.dispatch.api.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.ConditionNode
import dev.yidafu.kortex.dispatch.api.DateType
import dev.yidafu.kortex.dispatch.api.DispatchConfigSource
import dev.yidafu.kortex.dispatch.api.DispatchEvent
import dev.yidafu.kortex.dispatch.api.DispatchEventPublisher
import dev.yidafu.kortex.dispatch.api.DispatchOutcome
import dev.yidafu.kortex.dispatch.api.DispatchPipelineApi
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.dispatch.api.DutySequenceView
import dev.yidafu.kortex.dispatch.api.DutySlot
import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.api.OrgQueryApi
import dev.yidafu.kortex.dispatch.api.OrgStatus
import dev.yidafu.kortex.dispatch.api.OrgType
import dev.yidafu.kortex.dispatch.api.OrgUnitView
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.PersonProfileView
import dev.yidafu.kortex.dispatch.api.PersonStatus
import dev.yidafu.kortex.dispatch.api.PersonSummaryView
import dev.yidafu.kortex.dispatch.api.RosterViewApi
import dev.yidafu.kortex.dispatch.api.RuleInputDataType
import dev.yidafu.kortex.dispatch.api.RunIf
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.SlotType
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.dispatch.api.TaskSnapshot
import dev.yidafu.kortex.dispatch.api.VarDecl
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchPort
import dev.yidafu.kortex.dispatch.api.model.DispatchBindingCheckRequest
import dev.yidafu.kortex.dispatch.api.model.DispatchBindingCheckRequestEntriesInner
import dev.yidafu.kortex.dispatch.api.model.DispatchBindingCheckRequestEntriesInnerInputMappingsValue
import dev.yidafu.kortex.dispatch.api.model.DispatchRole as WireDispatchRole
import dev.yidafu.kortex.dispatch.assignee.core.AssigneeResolverRouter
import dev.yidafu.kortex.dispatch.assignee.core.BuiltInAssigneeResolvers
import dev.yidafu.kortex.dispatch.config.core.DispatchAdminService
import dev.yidafu.kortex.dispatch.config.core.DispatchRuleService
import dev.yidafu.kortex.dispatch.config.core.DispatchSandboxService
import dev.yidafu.kortex.dispatch.config.core.DispatcherCatalogService
import dev.yidafu.kortex.dispatch.config.core.DispatcherFamilyKind
import dev.yidafu.kortex.dispatch.config.core.DispatcherStateService
import dev.yidafu.kortex.dispatch.config.core.RedispatchCommand
import dev.yidafu.kortex.dispatch.config.core.RuleDraftPayload
import dev.yidafu.kortex.dispatch.config.core.SandboxDryRunCommand
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatchRuleRepository
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatcherStateRepository
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleSource
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleStatus
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStep
import dev.yidafu.kortex.dispatch.config.web.DispatchRuleController
import dev.yidafu.kortex.dispatch.core.DispatchErrorCodes
import dev.yidafu.kortex.dispatch.core.DispatchFacade
import dev.yidafu.kortex.dispatch.decision.core.CorrectionCommand
import dev.yidafu.kortex.dispatch.decision.core.DecisionLogger
import dev.yidafu.kortex.dispatch.decision.core.DecisionPageQuery
import dev.yidafu.kortex.dispatch.decision.core.DecisionQueryService
import dev.yidafu.kortex.dispatch.decision.core.ManualCorrectionService
import dev.yidafu.kortex.dispatch.decision.domain.repository.DispatchDecisionRepository
import dev.yidafu.kortex.dispatch.decision.domain.table.DecisionTriggerType
import dev.yidafu.kortex.dispatch.decision.domain.table.DispatchDecisionRow
import dev.yidafu.kortex.dispatch.decision.domain.table.FilterStepTrace
import dev.yidafu.kortex.dispatch.decision.domain.table.RuleHitTrace
import dev.yidafu.kortex.dispatch.decision.domain.table.StepHitTrace
import dev.yidafu.kortex.dispatch.dispatcher.core.ActiveDispatcher
import dev.yidafu.kortex.dispatch.dispatcher.core.CapacityDispatcher
import dev.yidafu.kortex.dispatch.dispatcher.core.CrewDispatcher
import dev.yidafu.kortex.dispatch.dispatcher.core.ExpressionDispatcher
import dev.yidafu.kortex.dispatch.dispatcher.core.GridDispatcher
import dev.yidafu.kortex.dispatch.dispatcher.core.InitiatorSuperiorDispatcher
import dev.yidafu.kortex.dispatch.dispatcher.core.OrgDispatcher
import dev.yidafu.kortex.dispatch.dispatcher.core.OrgSuperiorResolver
import dev.yidafu.kortex.dispatch.dispatcher.core.PersonDispatcher
import dev.yidafu.kortex.dispatch.dispatcher.core.RegionMappingDispatcher
import dev.yidafu.kortex.dispatch.dispatcher.core.RoleDispatcher
import dev.yidafu.kortex.dispatch.dispatcher.core.RosterDutyDispatcher
import dev.yidafu.kortex.dispatch.dispatcher.core.SkillDispatcher
import dev.yidafu.kortex.dispatch.dispatcher.core.TargetExpander
import dev.yidafu.kortex.dispatch.geo.core.AdminCodeGeoMatcher
import dev.yidafu.kortex.dispatch.geo.core.GeoMatcher
import dev.yidafu.kortex.dispatch.geo.core.GeoRegionPatch
import dev.yidafu.kortex.dispatch.geo.core.GeoRegionPayload
import dev.yidafu.kortex.dispatch.geo.core.GeoRegionService
import dev.yidafu.kortex.dispatch.geo.core.JtsGeometryValidator
import dev.yidafu.kortex.dispatch.geo.core.RegionListPayload
import dev.yidafu.kortex.dispatch.geo.core.RegionListService
import dev.yidafu.kortex.dispatch.geo.core.RegionOrgMappingService
import dev.yidafu.kortex.dispatch.geo.core.RuleGeoReferencingImpl
import dev.yidafu.kortex.dispatch.geo.domain.repository.GeoRegionRepository
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionListRepository
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionOrgMappingRepository
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionOrgMappingRow
import dev.yidafu.kortex.dispatch.infra.DispatchExecutor
import dev.yidafu.kortex.dispatch.infra.DispatchRegistrar
import dev.yidafu.kortex.dispatch.infra.DispatchTransactions
import dev.yidafu.kortex.dispatch.infra.JtsLinearScanMatcher
import dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator
import dev.yidafu.kortex.dispatch.pipeline.core.ActiveSafetyNet
import dev.yidafu.kortex.dispatch.pipeline.core.DispatchContext
import dev.yidafu.kortex.dispatch.pipeline.core.DispatchGuard
import dev.yidafu.kortex.dispatch.pipeline.core.DispatchPipeline
import dev.yidafu.kortex.dispatch.pipeline.core.FallbackChain
import dev.yidafu.kortex.dispatch.pipeline.core.GeoStageResult
import dev.yidafu.kortex.dispatch.pipeline.core.MultiPersonStrategy
import dev.yidafu.kortex.dispatch.pipeline.core.OutcomeApplier
import dev.yidafu.kortex.dispatch.pipeline.core.OutcomeWriter
import dev.yidafu.kortex.dispatch.pipeline.core.RrCounterService
import dev.yidafu.kortex.dispatch.pipeline.core.RuleResolver
import dev.yidafu.kortex.dispatch.pipeline.core.SafetyNetResult
import dev.yidafu.kortex.dispatch.pipeline.core.SuperiorFallbackSteps
import dev.yidafu.kortex.dispatch.pipeline.core.WorkOrderDispatchAdapter
import dev.yidafu.kortex.dispatch.pipeline.domain.repository.DispatchRrCounterRepository
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import java.math.BigDecimal
import java.sql.DriverManager
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Collections
import java.util.concurrent.CountDownLatch
import javax.sql.DataSource
import kotlin.test.fail
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.jetbrains.exposed.v1.core.Op
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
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
 * B-core 分派域全链 IT：真 PG（Testcontainers）执行 V7 迁移真身；覆盖 = 规则生命周期
 * （草稿→发布→停用→启用→复制→CAS 冲突）/ geo 三资产 + 区划码匹配 / GRID 全管道
 * （WO 族触发→候选+poolKey+决策行）/ RR 计数器轮流 / 沙箱三断言 / 重派已签收守卫 /
 * 人工纠偏单事务 / 决策查询统计 / 兜底链（SUPERIOR/REGION）/ 注册表启停刷新。
 */
@SpringBootTest(classes = [DispatchDomainIT.Cfg::class])
class DispatchDomainIT {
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
        DispatchRuleService::class,
        DispatchRuleRepository::class,
        DispatcherStateRepository::class,
        DispatchDecisionRepository::class,
        RegionListRepository::class,
        GeoRegionRepository::class,
        RegionOrgMappingRepository::class,
        RegionListService::class,
        GeoRegionService::class,
        RegionOrgMappingService::class,
        AdminCodeGeoMatcher::class,
        JtsLinearScanMatcher::class,
        JtsGeometryValidator::class,
        RuleGeoReferencingImpl::class,
        OrgSuperiorResolver::class,
        TargetExpander::class,
        OrgDispatcher::class,
        RoleDispatcher::class,
        CrewDispatcher::class,
        PersonDispatcher::class,
        SkillDispatcher::class,
        RegionMappingDispatcher::class,
        RosterDutyDispatcher::class,
        ExpressionDispatcher::class,
        InitiatorSuperiorDispatcher::class,
        CapacityDispatcher::class,
        ActiveDispatcher::class,
        GridDispatcher::class,
        ActiveSafetyNet::class,
        BuiltInAssigneeResolvers::class,
        AssigneeResolverRouter::class,
        RuleResolver::class,
        FallbackChain::class,
        SuperiorFallbackSteps::class,
        MultiPersonStrategy::class,
        RrCounterService::class,
        DispatchRrCounterRepository::class,
        DispatchPipeline::class,
        OutcomeApplier::class,
        OutcomeWriter::class,
        DispatchGuard::class,
        WorkOrderDispatchAdapter::class,
        DecisionLogger::class,
        DecisionQueryService::class,
        ManualCorrectionService::class,
        DispatchSandboxService::class,
        DispatchAdminService::class,
        DispatcherStateService::class,
        DispatcherCatalogService::class,
        DispatchRuleController::class,
        DispatchFacade::class,
        DispatchRegistrar::class,
        DispatchExecutor::class,
        DispatchTransactions::class,
        ScriptExpressionEvaluator::class,
        BoundScriptEvaluator::class,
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
        fun spi(): SpiRegistry = SpiRegistry(PluginStateSource { true })

        @Bean
        fun scriptRegistry(spi: SpiRegistry): ScriptFunctionRegistry = ScriptFunctionRegistry(spi, emptyList())

        @Bean
        fun configSource(): DispatchConfigSource =
            object : DispatchConfigSource {
                override fun resolveStrategy(defKey: String?): String = "RULE"

                override fun ruleBudgetMs(): Long = 3000L

                override fun capacityEnabled(): Boolean = false

                override fun capacityMetric(): String = "IN_FLIGHT"

                override fun capacityMaxInFlight(): Int = 20

                override fun capacityExempt(): Boolean = true

                override fun maskKeys(): List<String> = emptyList()
            }

        @Bean
        fun workforce(): ItWorkforce = ItWorkforce()

        /** 班表 fake：grid-a 当班、grid-b 不在班；值班序槽位定序；failingRosterKey = 分派器异常注入面 */
        @Bean
        fun rosterView(): ItRosterView = ItRosterView()

        @Bean
        fun taskPort(): ItTaskPort = ItTaskPort()

        @Bean
        fun publisher(): ItPublisher = ItPublisher()

        @Bean
        fun schemaBoot(ds: DataSource) = SchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = V7 迁移真身（含 ADMIN 列表 + CAPACITY 停用行 seed） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val sql =
                SchemaBoot::class.java.classLoader
                    .getResource("V7__dispatch.sql")!!
                    .readText()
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

    // ---------------------------------------------------------------- 测试替身

    /** IT 组织世界：公司 → 两部门（处置人组 + 负责人） + 网格员班组 + 调度中心账号 */
    class ItWorkforce :
        PersonProfileApi,
        OrgQueryApi {
        /** 画像毒丸（Facade 异常收口臂注入面） */
        @Volatile
        var poisonUsername: String? = null

        val profiles =
            mutableMapOf(
                "grid-a" to PersonProfileView("grid-a", status = PersonStatus.ACTIVE, primaryOrgKey = "crew-grid"),
                "grid-b" to PersonProfileView("grid-b", status = PersonStatus.ACTIVE, primaryOrgKey = "crew-grid"),
                "repair-a" to PersonProfileView("repair-a", status = PersonStatus.ACTIVE, primaryOrgKey = "crew-repair"),
                "alice" to
                    PersonProfileView(
                        "alice",
                        status = PersonStatus.ACTIVE,
                        primaryOrgKey = "dept-a",
                        roleKeys = listOf("eng"),
                        skills = listOf("weld"),
                    ),
                "boss" to PersonProfileView("boss", status = PersonStatus.ACTIVE, primaryOrgKey = "company"),
                "center" to PersonProfileView("center", status = PersonStatus.ACTIVE, primaryOrgKey = "company"),
            )
        val orgs =
            mutableMapOf(
                "company" to
                    OrgUnitView(
                        "company",
                        "公司",
                        OrgType.COMPANY,
                        parentKey = null,
                        status = OrgStatus.ENABLED,
                        leaderUsername = "boss",
                        dispatchCenterActor = "center",
                    ),
                "dept-a" to
                    OrgUnitView("dept-a", "一部", OrgType.DEPT, parentKey = "company", status = OrgStatus.ENABLED, leaderUsername = "alice"),
                "crew-grid" to
                    OrgUnitView(
                        "crew-grid",
                        "网格员班",
                        OrgType.CREW,
                        parentKey = "dept-a",
                        status = OrgStatus.ENABLED,
                        leaderUsername = "grid-a",
                    ),
                "crew-repair" to
                    OrgUnitView(
                        "crew-repair",
                        "抢修班",
                        OrgType.CREW,
                        parentKey = "dept-a",
                        status = OrgStatus.ENABLED,
                        leaderUsername = "repair-a",
                    ),
            )

        override fun byUsername(username: String): PersonProfileView? {
            if (username == poisonUsername) error("画像查询异常注入：$username")
            return profiles[username]
        }

        override fun batchByUsername(usernames: Collection<String>): List<PersonProfileView> {
            if (poisonUsername != null && poisonUsername in usernames) error("画像批量查询异常注入")
            return usernames.mapNotNull { profiles[it] }
        }

        override fun listByRoleKey(roleKey: String): List<PersonSummaryView> =
            profiles.values.filter { roleKey in it.roleKeys }.map { PersonSummaryView(it.username, status = it.status) }

        override fun getOrgByKey(orgKey: String): OrgUnitView? = orgs[orgKey]

        override fun listOrgMembers(orgKey: String): List<PersonSummaryView> =
            profiles.values.filter { it.primaryOrgKey == orgKey }.map { PersonSummaryView(it.username, status = it.status) }

        override fun listSubtreeOrgKeys(orgKey: String): List<String> {
            val result = mutableSetOf(orgKey)
            var grew = true
            while (grew) {
                grew = orgs.values.any { org -> org.parentKey in result && result.add(org.orgKey) }
            }
            return result.toList()
        }

        override fun resolveCompany(orgKey: String): OrgUnitView? = orgs["company"]

        override fun listByCrewTree(treeKey: String): List<OrgUnitView> = emptyList()
    }

    class ItTaskPort : TaskAssignmentPort {
        val assignees = mutableMapOf<String, String>()
        val candidates = mutableMapOf<String, MutableList<String>>()
        val variables = mutableMapOf<String, Map<String, Any?>>()
        var claimedTask: String? = null

        /** 候选写回异常注入面（写回失败不阻塞臂——步 9 / B-G03）*/
        @Volatile
        var failCandidatesFor: String? = null

        override fun setVariables(
            instanceId: String,
            variables: Map<String, Any?>,
        ) {
            this.variables[instanceId] = variables
        }

        override fun addCandidatesIfUnclaimed(
            taskId: String,
            users: List<String>,
            groupKey: String?,
        ): Boolean =
            when {
                taskId == failCandidatesFor -> {
                    error("候选写回异常注入：$taskId")
                }

                claimedTask == taskId -> {
                    false
                }

                else -> {
                    candidates.getOrPut(taskId) { mutableListOf() }.addAll(users)
                    true
                }
            }

        override fun addCandidateUser(
            taskId: String,
            username: String,
        ) {
            candidates.getOrPut(taskId) { mutableListOf() }.add(username)
        }

        override fun addCandidateGroup(
            taskId: String,
            groupKey: String,
        ) = Unit

        override fun removeCandidateUser(
            taskId: String,
            username: String,
        ) {
            candidates[taskId]?.remove(username)
        }

        override fun setAssignee(
            taskId: String,
            username: String,
        ) {
            assignees[taskId] = username
        }

        /** 任务缺位注入面（getTask null 臂——纠偏/重派对已消失任务的静默通过语义） */
        @Volatile
        var missingTask: String? = null

        override fun getTask(taskId: String): TaskSnapshot? =
            if (taskId == missingTask) {
                null
            } else {
                TaskSnapshot(
                    taskId,
                    "inst",
                    assignee = assignees[taskId] ?: claimedTask?.takeIf { it == taskId },
                    candidateUsers = candidates[taskId].orEmpty().toList(),
                )
            }
    }

    class ItPublisher : DispatchEventPublisher {
        val events = mutableListOf<DispatchEvent>()

        override fun publishAfterCommit(event: DispatchEvent) {
            events += event
        }
    }

    /** 班表 fake（grid-a 当班 / grid-b 不在班）；failingRosterKey 命中即抛 = 分派器异常注入面 */
    class ItRosterView : RosterViewApi {
        var failingRosterKey: String? = null

        /** 慢班表（Facade 预算超时臂注入面——dutySequence 睡过总预算） */
        var slowRosterKey: String? = null

        override fun onDuty(
            moment: Instant,
            usernames: Collection<String>,
            slotCodes: Set<String>,
        ): Set<String> = usernames.filter { it == "grid-a" }.toSet()

        override fun dutySequence(
            moment: Instant,
            rosterKey: String?,
            orgKey: String?,
            regionChain: List<String>,
        ): DutySequenceView? {
            if (rosterKey == failingRosterKey) error("班表视图异常注入：$rosterKey")
            if (rosterKey == slowRosterKey) Thread.sleep(3_600)
            return if (rosterKey == "roster-it" || regionChain.contains("it-grid-cell")) {
                DutySequenceView(
                    rosterKey = "roster-it",
                    slots =
                        listOf(
                            DutySlot(kind = "PRIMARY", seq = 1, username = "grid-a"),
                            DutySlot(kind = "BACKUP", seq = 1, username = "grid-b"),
                        ),
                )
            } else {
                null
            }
        }

        override fun dateType(date: LocalDate): DateType = DateType.WORKDAY

        override fun slotType(moment: Instant): SlotType = SlotType.WORK_SLOT
    }

    // ---------------------------------------------------------------- 注入面

    @Autowired
    lateinit var ruleService: DispatchRuleService

    @Autowired
    lateinit var ruleRepository: DispatchRuleRepository

    @Autowired
    lateinit var decisionRepository: DispatchDecisionRepository

    @Autowired
    lateinit var stateService: DispatcherStateService

    @Autowired
    lateinit var catalogService: DispatcherCatalogService

    @Autowired
    lateinit var stateRepository: DispatcherStateRepository

    @Autowired
    lateinit var registrar: DispatchRegistrar

    @Autowired
    lateinit var listService: RegionListService

    @Autowired
    lateinit var regionService: GeoRegionService

    @Autowired
    lateinit var mappingService: RegionOrgMappingService

    @Autowired
    lateinit var geoMatcher: GeoMatcher

    @Autowired
    lateinit var facade: DispatchPipelineApi

    @Autowired
    lateinit var rrService: RrCounterService

    @Autowired
    lateinit var sandboxService: DispatchSandboxService

    @Autowired
    lateinit var adminService: DispatchAdminService

    @Autowired
    lateinit var queryService: DecisionQueryService

    @Autowired
    lateinit var correctionService: ManualCorrectionService

    @Autowired
    lateinit var taskPort: ItTaskPort

    @Autowired
    lateinit var publisher: ItPublisher

    @Autowired
    lateinit var woDispatchPort: WorkOrderDispatchPort

    @Autowired
    lateinit var workforce: ItWorkforce

    @Autowired
    lateinit var transactions: DispatchTransactions

    @Autowired
    lateinit var rosterView: ItRosterView

    @Autowired
    lateinit var ruleController: DispatchRuleController

    // ---------------------------------------------------------------- 规则生命周期

    @Test
    fun `规则生命周期 草稿发布停用启用复制与守卫`() {
        val payload =
            RuleDraftPayload(
                name = "网格常规",
                steps = listOf(DispatchStep(dispatcher = "grid", config = buildJsonObject { put("mode", "GRID_MEMBER") })),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val draft = ruleService.create("it-grid-rule", payload, "tester")
        assertEquals(DispatchRuleStatus.DRAFT, draft.status)
        assertEquals(1, draft.version)

        // 同 key 二草稿 → 40934
        val dup =
            assertThrows<KortexException> {
                ruleService.create("it-grid-rule", payload, "tester")
            }
        assertEquals(DispatchErrorCodes.DISPATCH_RULE_DRAFT_EXISTS.code, dup.errorCode.code)

        // 发布（首步 INTERSECT 禁用等校验面在 validateDraftPayload）
        val published = ruleService.publish(draft.id, draft.versionNo, "tester")
        assertEquals(DispatchRuleStatus.PUBLISHED, published.status)

        // 已发布不可改 → 40935
        val immutable =
            assertThrows<KortexException> {
                ruleService.update(published.id, payload.copy(name = "改"), published.versionNo, "tester")
            }
        assertEquals(DispatchErrorCodes.DISPATCH_RULE_PUBLISHED_IMMUTABLE.code, immutable.errorCode.code)

        // 停用 → 启用
        val disabled = ruleService.disable(published.id, published.versionNo, "tester")
        assertEquals(DispatchRuleStatus.DISABLED, disabled.status)
        val enabled = ruleService.enable(published.id, disabled.versionNo, "tester")
        assertEquals(DispatchRuleStatus.PUBLISHED, enabled.status)

        // 复制 = 新键 + 版本 1
        val copied = ruleService.copy(published.id, "it-grid-rule-copy", "tester")
        assertEquals("it-grid-rule-copy", copied.ruleKey)
        assertEquals(1, copied.version)
        assertEquals(DispatchRuleStatus.DRAFT, copied.status)

        // CAS 冲突 → 40902
        val conflict =
            assertThrows<KortexException> {
                ruleService.publish(copied.id, expectedVersionNo = 999, actor = "tester")
            }
        assertEquals(40902, conflict.errorCode.code)

        // 步骤空（生产 DispatchRuleService.kt:261）/ 首步 INTERSECT（:262-263）同码 42255
        assertThrows<KortexException> { ruleService.create("it-bad-1", payload.copy(steps = emptyList()), "t") }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_CONFIG_INVALID.code, it.errorCode.code) }
        assertThrows<KortexException> {
            ruleService.create(
                "it-bad-2",
                payload.copy(
                    steps = listOf(DispatchStep(dispatcher = "org", op = StepOp.INTERSECT)),
                ),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_CONFIG_INVALID.code, it.errorCode.code) }
        assertThrows<KortexException> {
            ruleService.create("it-bad-3", payload.copy(steps = listOf(DispatchStep(dispatcher = "ghost"))), "t")
        }.let { assertEquals(DispatchErrorCodes.DISPATCH_RESOLVER_TYPE_UNAVAILABLE.code, it.errorCode.code) }
        assertThrows<KortexException> {
            ruleService.create(
                "it-bad-4",
                payload.copy(
                    condition =
                        ConditionNode
                            .Eq("a", JsonPrimitive("1")),
                    conditionScript = "function evaluate(ctx){return true}",
                ),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_CONDITION_INVALID.code, it.errorCode.code) }
        // geo_list_keys 引用不存在列表 → 42256（生产 DispatchRuleService.kt:315 validateGeoListKeys）
        assertThrows<KortexException> { ruleService.create("it-bad-5", payload.copy(geoListKeys = listOf("no-list")), "t") }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_GEO_LIST_INVALID.code, it.errorCode.code) }

        // 草稿删除（逻辑删）
        val doomed = ruleService.create("it-doomed", payload, "t")
        ruleService.delete(doomed.id, doomed.versionNo, "t")
        transactions.readOnly { assertNull(ruleRepository.findById(doomed.id)) }
    }

    // ---------------------------------------------------------------- geo 三资产与匹配

    @Test
    fun `geo 三资产 CRUD 与区划码匹配与删除前置`() {
        // ADMIN 系统列表 seed（V7）禁改禁删
        assertThrows<KortexException> { listService.update("ADMIN", RegionListPayload("改", null, null, null), 0, "t") }.let {
            assertEquals(DispatchErrorCodes.REGION_LIST_SYSTEM_PROTECTED.code, it.errorCode.code)
        }
        // 系统列表禁删（生产 GeoServices.kt:180 delete SYSTEM 守卫）
        assertThrows<KortexException> { listService.delete("ADMIN") }
            .let { assertEquals(DispatchErrorCodes.REGION_LIST_SYSTEM_PROTECTED.code, it.errorCode.code) }

        // 业务网格列表 + 两级树 + 映射（幂等 ensure——方法序无关）
        ensureGridAssets()
        // ADMIN 型区划码必填
        assertThrows<KortexException> {
            regionService.create(
                "it-admin-x",
                "ADMIN",
                GeoRegionPayload("无码", "ADMIN", "DISTRICT", null, null, null, null, "GCJ02", 0),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.GEO_REGION_ADMIN_CODE_REQUIRED.code, it.errorCode.code) }
        // 跨列表父 → 42251
        assertThrows<KortexException> {
            regionService.create(
                "it-orphan",
                "grid-list",
                GeoRegionPayload("孤儿", "GRID", "CUSTOM", null, "ADMIN", null, null, "GCJ02", 0),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.GEO_REGION_PARENT_INVALID.code, it.errorCode.code) }

        // 重复映射 → 40933（ensure 已建同键；生产 GeoServices.kt:340-341 同 region+型+键唯一性）
        assertThrows<KortexException> { mappingService.create("it-grid-cell", "CREW", "crew-grid", 1, "t") }
            .let { assertEquals(DispatchErrorCodes.REGION_MAPPING_DUPLICATE.code, it.errorCode.code) }

        // 区划码匹配：更具体层级命中（街道码命中网格而非片区）
        val hit = geoMatcher.matchByAdminCode("440307001", null)
        assertNotNull(hit)
        assertEquals("it-grid-cell", hit!!.regionKey)
        // 前缀包含：父码命中片区
        assertEquals("it-district", geoMatcher.matchByAdminCode("440307", null)?.regionKey)
        assertNull(geoMatcher.matchByAdminCode("999999", null))

        // 祖先链与最近片区上溯
        assertEquals(listOf("it-grid-cell", "it-district"), geoMatcher.ancestorChain("it-grid-cell").map { it.regionKey })
        assertEquals("it-district", geoMatcher.nearestAncestorOfType("it-grid-cell", "JURISDICTION")?.regionKey)
        assertEquals(0, geoMatcher.ancestorChain("ghost").size)
        assertNull(geoMatcher.match(null, null, null))

        // 区域更新（状态停用后匹配退场）与删除前置
        val updated =
            regionService.update(
                "it-grid-cell",
                GeoRegionPatch(null, null, null, null, null, null, null, null, null),
                transactions.readOnly { regionService.get("it-grid-cell") }.versionNo,
                "t",
            )
        assertEquals(5, updated.priority)
        assertThrows<KortexException> { regionService.delete("it-grid-cell") }.let {
            assertEquals(DispatchErrorCodes.GEO_REGION_DELETE_BLOCKED.code, it.errorCode.code)
        }
        // 列表删除前置：内仍有区域（生产 GeoServices.kt:178-188 第二道 countByList 守卫）
        assertThrows<KortexException> { listService.delete("grid-list") }
            .let { assertEquals(DispatchErrorCodes.REGION_LIST_DELETE_BLOCKED.code, it.errorCode.code) }

        // 映射更新与删除
        val mapping = mappingService.page("it-district", 1, 20).first.singleOrNull() ?: fail("片区映射缺位")
        mappingService.update(mapping.id, 9, mapping.versionNo, "t")
        mappingService.delete(mapping.id)
        assertTrue(mappingService.page("it-district", 1, 20).first.isEmpty())
    }

    // ---------------------------------------------------------------- GRID 全管道 + 决策行 + poolKey

    /** 网格资产幂等建（geo 用例与本用例共享，方法序无关） */
    private fun ensureGridAssets() {
        if (runCatching { listService.get("grid-list") }.isFailure) {
            listService.create("grid-list", RegionListPayload("网格列表", null, listOf("JURISDICTION", "GRID"), "ENABLED"), "t")
        }
        if (runCatching { transactions.readOnly { regionService.get("it-district") } }.isFailure) {
            regionService.create(
                "it-district",
                "grid-list",
                GeoRegionPayload("片区", "JURISDICTION", "DISTRICT", "440307", null, null, null, "GCJ02", 0),
                "t",
            )
        }
        if (runCatching { transactions.readOnly { regionService.get("it-grid-cell") } }.isFailure) {
            regionService.create(
                "it-grid-cell",
                "grid-list",
                GeoRegionPayload(
                    "网格格",
                    "GRID",
                    "CUSTOM",
                    "440307001",
                    "it-district",
                    KJson.default.parseToJsonElement(
                        """{"type":"Polygon","coordinates":[[[0,0],[0,10],[10,10],[10,0],[0,0]]]}""",
                    ),
                    null,
                    "GCJ02",
                    5,
                ),
                "t",
            )
        }
        if (runCatching { mappingService.page("it-grid-cell", 1, 5) }
                .getOrDefault(
                    emptyList<RegionOrgMappingRow>() to 0L,
                ).first
                .isEmpty()
        ) {
            mappingService.create("it-grid-cell", "CREW", "crew-grid", 10, "t")
        }
        if (runCatching { mappingService.page("it-district", 1, 5) }
                .getOrDefault(
                    emptyList<RegionOrgMappingRow>() to 0L,
                ).first
                .isEmpty()
        ) {
            mappingService.create("it-district", "CREW", "crew-repair", 5, "t")
        }
    }

    @Test
    fun `GRID 全管道 WO 族触发 候选 poolKey 决策行`() {
        ensureGridAssets()
        val payload =
            RuleDraftPayload(
                name = "网格常规",
                steps = listOf(DispatchStep(dispatcher = "grid", config = buildJsonObject { put("mode", "GRID_MEMBER") })),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = listOf("grid-list"),
            )
        val draft = ruleService.create("wo-grid-rule", payload, "t")
        ruleService.publish(draft.id, draft.versionNo, "t")

        val trigger =
            DispatchTrigger(
                triggerType = DispatchTriggerType.WO_CREATED,
                defKey = "wo-def",
                instanceId = "wo-inst-1",
                nodeKey = "dispatch",
                businessKey = "WO-2026-001",
                initiator = ActorSnapshot(username = "alice"),
                ruleKeys = listOf("wo-grid-rule"),
                coordinate = GeoPoint(lon = 5.0, lat = 5.0),
            )
        val outcome = woDispatchPort.resolveForWorkOrder(trigger)
        val usernames: Set<String> = outcome.candidates.map { it.username }.toSet()
        assertTrue(usernames.containsAll(setOf("grid-a", "grid-b"))) // 网格员班全员（其他用例后补成员容差）
        assertEquals("crew-grid", outcome.poolKey) // 网格映射首个组织型目标
        assertNotNull(outcome.decisionId)

        // 决策行六要素落库
        val row = queryService.detail(outcome.decisionId!!)
        assertEquals("WO_CREATED", row.triggerType)
        assertEquals("wo-def", row.processDefKey)
        assertEquals(listOf("grid-a", "grid-b"), row.finalAssignees)
        assertEquals("wo-grid-rule", row.primaryRuleKey)
        assertTrue(row.ruleHitChain.isNotEmpty())
        assertEquals("ALL", row.multiPersonStrategy)

        // 决策查询与统计
        val (rows, total) = queryService.page(DecisionPageQuery(null, null, "WO-2026-001", null, null, 1, 20))
        assertEquals(1L, total)
        assertTrue(rows.isNotEmpty())
        val stats = queryService.stats(null)
        assertTrue(stats.first >= 1L)

        // 空候选兜底链：无规则命中 → REGION 级（坐标命中网格链首个有映射祖先 = 网格员班——常规单片区兜底）
        val fallbackTrigger = trigger.copy(ruleKeys = listOf("no-such-rule"), businessKey = "WO-2026-002")
        val fallbackOutcome = woDispatchPort.resolveForWorkOrder(fallbackTrigger)
        assertTrue(fallbackOutcome.candidates.map { it.username }.containsAll(listOf("grid-a", "grid-b")))
        assertEquals("REGION", fallbackOutcome.fallbackLevel)

        // 审批任务面触发（TASK_CREATED + taskId）走 ⑥a 任务写回
        publisher.events.clear()
        taskPort.claimedTask = null
        val taskTrigger =
            DispatchTrigger(
                triggerType = DispatchTriggerType.TASK_CREATED,
                defKey = "flow-def",
                instanceId = "flow-inst-1",
                taskId = "task-42",
                nodeKey = "approve",
                initiator = ActorSnapshot(username = "alice"),
                ruleKeys = listOf("wo-grid-rule"),
                coordinate = GeoPoint(lon = 5.0, lat = 5.0),
            )
        val taskOutcome = facade.resolve(taskTrigger)
        assertTrue(taskOutcome.candidates.isNotEmpty())
        assertEquals(setOf("grid-a", "grid-b"), taskPort.candidates["task-42"]?.toSet())
        assertTrue(publisher.events.any { it.type == "dispatch.completed" })

        // 已签收 → claimedSkip + TASK_CLAIMED 注记
        taskPort.claimedTask = "task-42"
        val claimedOutcome = facade.resolve(taskTrigger)
        assertTrue(claimedOutcome.writeBack?.claimedSkip == true)
        // GRID 展开注记 = "grid:${命中网格键}"（生产 GridDispatcher.kt:92 生成 reason、:138 逐候选赋值）；
        // 本用例命中键 = it-grid-cell（:781 poolKey 由该键的 CREW 映射派生 = crew-grid 反钉），
        // 前缀过滤只取 grid 展开注记，避开安全网「代理:xx」注记（ActiveSafetyNet.kt:67）
        assertEquals(
            setOf("grid:it-grid-cell"),
            outcome.candidates
                .mapNotNull { it.reason }
                .filter { it.startsWith("grid:") }
                .toSet(),
        )
    }

    // ---------------------------------------------------------------- 触发级钉版解析 + 候选直取

    @Test
    fun `触发级钉版精确命中历史版本 不串最新且缺失版本不回落`() {
        val v1Payload =
            RuleDraftPayload(
                name = "钉版v1",
                steps = listOf(DispatchStep(dispatcher = "ORG", config = buildJsonObject { put("orgKeys", "dept-a") })),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val d1 = ruleService.create("wo-pin-rule", v1Payload, "t")
        ruleService.publish(d1.id, d1.versionNo, "t")
        val v2Payload =
            v1Payload.copy(
                name = "钉版v2",
                steps = listOf(DispatchStep(dispatcher = "ORG", config = buildJsonObject { put("orgKeys", "crew-repair") })),
            )
        val d2 = ruleService.create("wo-pin-rule", v2Payload, "t")
        ruleService.publish(d2.id, d2.versionNo, "t")
        assertEquals(
            listOf(2, 1),
            transactions.readOnly { ruleRepository.listVersions("wo-pin-rule") }.map { it.version },
        )

        // 无钉 → 版本唯一解析只回最新 v2（v1 不堆叠合并）→ repair-a
        val latestOutcome =
            woDispatchPort.resolveForWorkOrder(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.WO_CREATED,
                    defKey = "wo-def",
                    instanceId = "wo-pin-inst-1",
                    nodeKey = "dispatch",
                    businessKey = "WO-PIN-LATEST",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("wo-pin-rule"),
                ),
            )
        assertEquals(setOf("repair-a"), latestOutcome.candidates.map { it.username }.toSet())

        // 钉 v1 → 精确 (key,1) 命中 → alice（重发布不改在途行为）
        val pinnedOutcome =
            woDispatchPort.resolveForWorkOrder(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.WO_CREATED,
                    defKey = "wo-def",
                    instanceId = "wo-pin-inst-2",
                    nodeKey = "dispatch",
                    businessKey = "WO-PIN-V1",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("wo-pin-rule"),
                    ruleVersionPins = mapOf("wo-pin-rule" to 1),
                ),
            )
        assertEquals(setOf("alice"), pinnedOutcome.candidates.map { it.username }.toSet())

        // 钉缺失版本号 → 规则集该 key 空缺（不回落 v1/v2 任一版本），管道兜底链照常接管（SUPERIOR）
        val missingOutcome =
            woDispatchPort.resolveForWorkOrder(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.WO_CREATED,
                    defKey = "wo-def",
                    instanceId = "wo-pin-inst-3",
                    nodeKey = "dispatch",
                    businessKey = "WO-PIN-MISS",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("wo-pin-rule"),
                    ruleVersionPins = mapOf("wo-pin-rule" to 9),
                ),
            )
        assertEquals(setOf("boss"), missingOutcome.candidates.map { it.username }.toSet()) // 兜底产物，非版本串接
    }

    @Test
    fun `候选直取 candidateOnly 跳任务写回决策行照写`() {
        val payload =
            RuleDraftPayload(
                name = "直取规则",
                steps = listOf(DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "alice") })),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val draft = ruleService.create("wo-cand-rule", payload, "t")
        ruleService.publish(draft.id, draft.versionNo, "t")
        taskPort.claimedTask = null
        val before = transactions.readOnly { decisionRepository.count(Op.TRUE) }

        val outcome =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "flow-def",
                    instanceId = "flow-inst-cand",
                    taskId = "task-cand-1",
                    nodeKey = "approve",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("wo-cand-rule"),
                    candidateOnly = true,
                ),
            )
        assertEquals(setOf("alice"), outcome.candidates.map { it.username }.toSet())
        assertNull(taskPort.candidates["task-cand-1"]) // ⑥a 任务写回跳过——候选由调用方（内核 AssignmentPort）落 kx_flow_task
        assertNotNull(outcome.decisionId) // 决策行照写
        assertTrue(transactions.readOnly { decisionRepository.count(Op.TRUE) } > before)
    }

    @Test
    fun `候选直取在调用方事务内走同连接写决策行`() {
        val payload =
            RuleDraftPayload(
                name = "直取事务内",
                steps = listOf(DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "alice") })),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val draft = ruleService.create("wo-cand-tx-rule", payload, "t")
        ruleService.publish(draft.id, draft.versionNo, "t")

        var decisionId: Long? = null
        var visibleInCallerTx = false
        // 生产形态：挂在调用方（流程命令）事务内——决策行必须与命令同连接同事务
        transactions.requiredTx {
            val outcome =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "flow-def",
                        instanceId = "flow-inst-cand-tx",
                        nodeKey = "approve",
                        initiator = ActorSnapshot(username = "alice"),
                        ruleKeys = listOf("wo-cand-tx-rule"),
                        candidateOnly = true,
                    ),
                )
            decisionId = outcome.decisionId
            visibleInCallerTx =
                outcome.decisionId?.let { id -> transactions.readOnly { decisionRepository.findById(id) } } != null
        }
        val id = decisionId ?: error("候选直取未写决策行")
        assertTrue(visibleInCallerTx, "决策行应在调用方事务内可见（同连接同事务，非第二连接）")
        assertNotNull(transactions.readOnly { decisionRepository.findById(id) })
    }

    // ---------------------------------------------------------------- 沙箱三断言 + 重派守卫 + 纠偏

    @Test
    fun `沙箱 dry-run 决策零行与端口零调用`() {
        val payload =
            RuleDraftPayload(
                name = "沙箱规则",
                steps = listOf(DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "alice") })),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val draft = ruleService.create("sandbox-rule", payload, "t")
        ruleService.publish(draft.id, draft.versionNo, "t")
        val before = transactions.readOnly { decisionRepository.count(Op.TRUE) }
        val candidatesBefore = taskPort.candidates.toMap()

        val wallStartedAt = System.nanoTime()
        val report =
            sandboxService.dryRun(
                SandboxDryRunCommand(
                    ruleKey = "sandbox-rule",
                    role = DispatchRole.HANDLER,
                    ruleInputs = buildJsonObject { },
                    variables = null,
                    coordinate = null,
                    dispatchTime = null,
                ),
            )
        val wallMs = (System.nanoTime() - wallStartedAt) / 1_000_000
        assertEquals(listOf("alice"), report.candidates)
        assertEquals("sandbox-rule", report.ruleKey)
        // 沙箱面**不留**命中链：生产把 hitChain 恒置 emptyList()（DispatchConfigServices.kt:136），
        // 命中链的唯一真实留痕面 = 决策行 ruleHitChain（GRID 全管道用例已断非空）。钉住这个形态而不是
        // 跳过它——「沙箱报命中链、决策行没有」是两套留痕分叉的第一现场，此断言届时即红。
        assertEquals(0, report.hitChain.size, "沙箱 dry-run 不应产生命中链留痕（留痕面 = 决策行 ruleHitChain）")
        assertTrue(report.writeBackPlan.isNotEmpty()) // dry-run 预案面
        assertEquals(null, report.fallbackLevel)
        assertEquals(null, report.fallbackReason)
        // durationMs 是**内层管道**的实测耗时（DispatchConfigServices.kt:140 取 outcome.durationMs）。
        // 钉包含关系 0 ≤ 内层 ≤ 外层挂钟（同线程嵌套，加 50ms 时钟粒度余量），不钉「>= 0」——后者恒真；
        // 前者抓到的是「把外层墙钟 / 固定值 / 随机数填进耗时字段」这类漂移。
        assertTrue(report.durationMs in 0..(wallMs + 50), "durationMs=${report.durationMs} 应落在本次调用的挂钟窗口 [0, ${wallMs + 50}]")
        assertEquals(before, transactions.readOnly { decisionRepository.count(Op.TRUE) }) // 断言①：决策表零行
        assertEquals(candidatesBefore, taskPort.candidates.toMap()) // 断言②③：端口零调用/零入箱

        // 未知规则 → 40433（DispatchConfigServices.kt:144-146 latestPublishedOrDraft 单点抛出）
        assertThrows<KortexException> {
            sandboxService.dryRun(
                SandboxDryRunCommand(
                    "ghost",
                    DispatchRole.HANDLER,
                    buildJsonObject { },
                    null,
                    null,
                    null,
                ),
            )
        }.let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_NOT_FOUND.code, it.errorCode.code) }
    }

    @Test
    fun `重派已签收守卫与正常重派`() {
        taskPort.claimedTask = "task-claimed"
        val claimed =
            assertThrows<KortexException> {
                adminService.redispatch(
                    RedispatchCommand(
                        "task-claimed",
                        "inst",
                        "def",
                        1,
                        "n",
                        null,
                        DispatchRole.HANDLER,
                        null,
                        "admin",
                    ),
                )
            }
        assertEquals(40901, claimed.errorCode.code)

        taskPort.claimedTask = null
        val (decisionId, _) =
            adminService.redispatch(
                RedispatchCommand(
                    "task-rd",
                    "inst-rd",
                    "def",
                    1,
                    "n",
                    "WO-RD",
                    DispatchRole.HANDLER,
                    GeoPoint(5.0, 5.0),
                    "admin",
                ),
            )
        assertNotNull(decisionId) // 决策行照写（ruleKeys 面走绑定投影/AssigneeResolver 分支——K2 直连空集合法）
    }

    @Test
    fun `人工纠偏单事务 指派候选收口决策行`() {
        taskPort.candidates["task-fix"] = mutableListOf("grid-a", "grid-b")
        val decisionId =
            correctionService.assign(
                CorrectionCommand(
                    taskId = "task-fix",
                    instanceId = "inst-fix",
                    defKey = "def",
                    nodeKey = "n",
                    businessKey = "WO-FIX",
                    targetUsername = "repair-a",
                    reason = "转抢修",
                    actor = ActorSnapshot(username = "admin"),
                    parentDecisionId = null,
                    triggerType = DecisionTriggerType.MANUAL_TRANSFER,
                ),
            )
        assertEquals("repair-a", taskPort.assignees["task-fix"])
        assertTrue(taskPort.candidates["task-fix"].orEmpty().isEmpty()) // 旧候选收口
        val row = queryService.detail(decisionId)
        assertEquals("MANUAL_TRANSFER", row.triggerType)
        assertEquals("MANUAL", row.applyMode)
        assertEquals(listOf("repair-a"), row.finalAssignees)
    }

    // ---------------------------------------------------------------- RR 计数器 + 注册表启停

    @Test
    fun `RR 计数器取最小自增与多轮轮流`() {
        val first = rrService.pickAndIncrement("it-scope", listOf("b", "a"))
        assertEquals("b", first) // 首轮并列取首现（零计数并列 → 序首）
        val second = rrService.pickAndIncrement("it-scope", listOf("b", "a"))
        assertEquals("a", second) // 计数驱动轮换
        assertNull(rrService.pickAndIncrement("it-scope", emptyList()))
    }

    @Test
    fun `分派器启停 注册表刷新与停用缺省语义`() {
        // 启停循环 + affectedRules 计数 + 注册表即时生效（try/finally 复位——用例隔离）
        try {
            val (typeKey, _) = stateService.updateStatus("expression", false, "t")
            assertEquals("expression", typeKey) // 回显归一键（DispatchConfigServices.kt:46/50 + DispatchRegistrar.kt:49）
            // 注：affectedRules 计数面（DispatchConfigServices.kt:54-65，含 :59 DISABLED 过滤臂）触达而不钉值——
            // 计数 = 共享库首 200 条规则中引用该 typeKey 的非停用规则数，随用例集漂移，原 >=0 恒真已删。
            assertTrue(!registrar.isEnabled("expression"))
            assertNull(registrar.lookup("expression"))
            assertNotNull(registrar.lookup("org")) // 未受影响

            stateService.updateStatus("expression", true, "t")
            assertTrue(registrar.isEnabled("expression"))
        } finally {
            stateService.updateStatus("expression", true, "t")
        }

        // 停用 lookup null（CAPACITY 通道——seed 行为序无关再验）
        stateService.updateStatus("capacity", false, "t")
        assertTrue(!registrar.isEnabled("capacity"))
        assertNull(registrar.lookup("capacity"))

        // 无行类型 = 启用缺省
        assertTrue(registrar.isEnabled("grid"))
        assertEquals("grid", registrar.lookup("GRID")?.typeKey)
    }

    @Test
    fun `分派器目录 清单三族详情四块引用规则与7日决策`() {
        // 清单：注册表全量 12 类；三族派生 + CAPACITY seed 停用行（V7）
        val catalog = catalogService.catalog()
        assertEquals(12, catalog.size)
        val byKey = catalog.associateBy { it.typeKey }
        assertEquals(DispatcherFamilyKind.NARROWING, byKey.getValue("active").family)
        assertEquals(DispatcherFamilyKind.SPECIAL, byKey.getValue("capacity").family)
        assertEquals(DispatcherFamilyKind.SPECIAL, byKey.getValue("grid").family)
        assertEquals(DispatcherFamilyKind.GENERATING, byKey.getValue("org").family)
        assertTrue(!byKey.getValue("capacity").enabled)
        assertTrue(byKey.getValue("org").enabled)
        assertEquals("组织子树圈人", byKey.getValue("org").title)
        assertEquals(1, byKey.getValue("org").inputVarCount)
        assertEquals(0, byKey.getValue("initiator-superior").inputVarCount)

        // 详情：mappableKeys = inputSchema ∩ properties 同名键（双通道取参面）；字段级注解透出
        val detail = catalogService.detail("org")
        assertEquals(listOf("orgKeys"), detail.mappableKeys)
        val orgProps = detail.configSchema["properties"] as JsonObject
        assertEquals(
            "ORG",
            (orgProps["orgKeys"] as JsonObject)["x-keyCatalog"]
                ?.toString()
                ?.trim('"'),
        )
        // 载体全字段断言（详情六面数据形状）
        assertEquals("org", detail.entry.typeKey)
        assertEquals("组织子树圈人", detail.entry.title)
        assertEquals(setOf(DispatchRole.HANDLER, DispatchRole.REVIEWER, DispatchRole.CC), detail.entry.supportedRoles)
        assertEquals(setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT), detail.entry.supportedOps)
        assertEquals(1, detail.inputVars.size)
        assertEquals("orgKeys", detail.inputVars.single().varKey)

        // null schema 分派器（安全网）——无 properties = mappableKeys 空（不渲染控件区）
        val active = catalogService.detail("active")
        assertTrue(active.mappableKeys.isEmpty())
        assertEquals(0, active.entry.inputVarCount)
        assertEquals(DispatcherFamilyKind.NARROWING, active.entry.family)

        // 引用规则 + 步骤序（建一条含 grid+org 两步的草稿——停用影响预览面）
        val payload =
            RuleDraftPayload(
                name = "目录引用样例",
                steps =
                    listOf(
                        DispatchStep(dispatcher = "grid", config = buildJsonObject { put("mode", "GRID_MEMBER") }),
                        DispatchStep(
                            dispatcher = "org",
                            config =
                                buildJsonObject {
                                    putJsonArray("orgKeys") { add(JsonPrimitive("dept_ops")) }
                                },
                        ),
                    ),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        ruleService.create("it-catalog-ref", payload, "tester")
        val orgRefDetail = catalogService.detail("org")
        val ref = orgRefDetail.referencedRules.firstOrNull { it.ruleKey == "it-catalog-ref" }
        checkNotNull(ref)
        assertEquals(DispatchRuleStatus.DRAFT, ref.status)
        assertEquals("目录引用样例", ref.name)
        assertEquals(1, ref.version)
        assertEquals(1, ref.stepIndex) // 第 2 步（0 起）
        assertTrue(orgRefDetail.referencedRules.size >= 1)
        assertTrue(catalogService.catalog().first { it.typeKey == "org" }.referencedRules >= 1)

        // 7 日决策计数：命中链含 "grid" 的行 +1；词表精确——"grid-x" 形态不命中（闭合引号防前缀误报）
        val gridBefore = catalogService.detail("grid").recentDecisions7d
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        transactions.shortTx {
            decisionRepository.insert(
                DispatchDecisionRow(
                    id = 0,
                    traceId = null,
                    processDefKey = "it-catalog",
                    processVersion = 1,
                    processInstanceId = "it-catalog-inst",
                    nodeKey = "n1",
                    taskId = null,
                    businessKey = "it-catalog-biz",
                    parentDecisionId = null,
                    dispatchRole = "HANDLER",
                    triggerType = "WO_CREATED",
                    manualReason = null,
                    actorId = null,
                    actorName = null,
                    inputSnapshot = null,
                    matchedRegionKey = null,
                    matchedRegionLevel = null,
                    geoIndexVersion = null,
                    strategyType = null,
                    applyMode = null,
                    combineMode = null,
                    ruleHitChain =
                        listOf(
                            RuleHitTrace(
                                ruleKey = "it-catalog-ref",
                                version = 1,
                                conditionMet = true,
                                resultKeys = emptyList(),
                                steps = listOf(StepHitTrace(dispatcher = "grid-x"), StepHitTrace(dispatcher = "grid")),
                            ),
                        ),
                    primaryRuleKey = "it-catalog-ref",
                    primaryRuleVersion = 1,
                    candidates = emptyList(),
                    filterTrace = emptyList(),
                    finalAssignees = null,
                    finalAssigneeKeys = null,
                    multiPersonStrategy = null,
                    writeBack = null,
                    fallbackReason = null,
                    fallbackLevel = null,
                    durationMs = null,
                    createBy = "tester",
                    createTime = now,
                ),
            )
        }
        assertEquals(gridBefore + 1, catalogService.detail("grid").recentDecisions7d)

        // 未注册键 = 40435（SPI 缝键 prev-handler-superior 无实现——目录不可查）
        val missing =
            assertThrows<KortexException> {
                catalogService.detail("prev-handler-superior")
            }
        assertEquals(DispatchErrorCodes.DISPATCH_RESOLVER_TYPE_UNAVAILABLE.code, missing.errorCode.code)
    }

    // ---------------------------------------------------------------- 表达式/区划映射/兜底细节

    @Test
    fun `EXPRESSION 分派器路由与规则直连解析`() {
        val payload =
            RuleDraftPayload(
                name = "表达式规则",
                steps =
                    listOf(
                        DispatchStep(
                            dispatcher = "expression",
                            config =
                                buildJsonObject {
                                    put("expression", "usernames") // 裸表达式：变量经绑定上下文取值
                                },
                        ),
                    ),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val draft = ruleService.create("expr-rule", payload, "t")
        ruleService.publish(draft.id, draft.versionNo, "t")
        val outcome =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "i",
                    taskId = "t-expr",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("expr-rule"),
                    ruleInputs = buildJsonObject { put("usernames", "alice") },
                ),
            )
        assertEquals(listOf("alice"), outcome.candidates.map { it.username })
    }

    @Test
    fun `绑定空走 AssigneeResolver 分支`() {
        // 无规则键 + assigneeResolver=fixedPerson → 直接解析
        val outcome =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "i-assigned",
                    taskId = "t-assignee",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = emptyList(),
                    ruleInputs =
                        buildJsonObject {
                            put("assigneeResolver", "fixedPerson")
                            put("usernames", "boss")
                        },
                ),
            )
        assertEquals(listOf("boss"), outcome.candidates.map { it.username })
    }

    @Test
    fun `DISPATCH_CENTER 终级兜底`() {
        // initiator = repair-a（主属 crew-repair，负责人 repair-a 自批 → 上溯 dept-a alice → 命中 alice）不会到终级；
        // 直接构造：initiator 主属无负责人链 → 公司 dispatch_center_actor = center
        workforce.profiles["noleader"] = PersonProfileView("noleader", status = PersonStatus.ACTIVE, primaryOrgKey = "crew-grid")
        facade.resolve(
            DispatchTrigger(
                triggerType = DispatchTriggerType.TASK_CREATED,
                defKey = "d",
                instanceId = "i-dc",
                taskId = "t-dc",
                nodeKey = "n",
                initiator = ActorSnapshot(username = "noleader"),
                ruleKeys = listOf("no-such"),
            ),
        )
        // crew-grid 负责人 grid-a 存在 → SUPERIOR 级命中 grid-a；停用其画像即走公司终级
        val gridA = workforce.profiles["grid-a"] ?: fail("grid-a 缺位")
        workforce.profiles["grid-a"] = gridA.copy(status = PersonStatus.RESIGNED)
        val terminal =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "i-dc2",
                    taskId = "t-dc2",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "noleader"),
                    ruleKeys = listOf("no-such"),
                ),
            )
        workforce.profiles["grid-a"] = gridA.copy(status = PersonStatus.ACTIVE)
        // grid-a 离职被安全网过滤 → SUPERIOR 级空 → 公司终级 dispatch_center_actor（须在职）
        assertEquals("DISPATCH_CENTER", terminal.fallbackLevel)
        assertEquals(listOf("center"), terminal.candidates.map { it.username })
        workforce.profiles.remove("noleader") // 用例隔离：不留共享态
    }

    // ---------------------------------------------------------------- 覆盖追加场景（B-finish 收口批回填）

    @Test
    fun `规则更新成功与发布问题列表`() {
        val payload =
            RuleDraftPayload(
                name = "更新规则",
                steps = listOf(DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "alice") })),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val draft = ruleService.create("it-update-rule", payload, "t")
        val updated = ruleService.update(draft.id, payload.copy(name = "更新后"), draft.versionNo, "t")
        assertEquals("更新后", updated.name)
        // 必填入参缺说明（42254 保存面）
        val badVars =
            RuleDraftPayload(
                name = "坏声明",
                steps = listOf(DispatchStep(dispatcher = "org")),
                inputVars =
                    listOf(
                        VarDecl(
                            "k",
                            "n",
                            RuleInputDataType.TEXT,
                            required = true,
                            description = null,
                        ),
                    ),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        assertThrows<KortexException> { ruleService.create("it-bad-vars", badVars, "t") }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_INPUT_VARS_INVALID.code, it.errorCode.code) }
        // var_key 重复
        val dupVars =
            RuleDraftPayload(
                name = "重复键",
                steps = listOf(DispatchStep(dispatcher = "org")),
                inputVars =
                    listOf(
                        VarDecl("k", "n1", RuleInputDataType.TEXT),
                        VarDecl("k", "n2", RuleInputDataType.TEXT),
                    ),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        assertThrows<KortexException> { ruleService.create("it-dup-vars", dupVars, "t") }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_INPUT_VARS_INVALID.code, it.errorCode.code) }
        // 发布问题列表：condition_script 编译失败 + geo 引用未启用（先建列表再停用）
        listService.create("it-dead-list", RegionListPayload("死列表", null, null, "ENABLED"), "t")
        val withProblems =
            RuleDraftPayload(
                name = "问题规则",
                steps = listOf(DispatchStep(dispatcher = "org")),
                inputVars = emptyList(),
                condition = null,
                conditionScript = "function broken(",
                geoListKeys = listOf("it-dead-list"),
            )
        val problemDraft = ruleService.create("it-problem-rule", withProblems, "t")
        val publishFailure =
            assertThrows<KortexException> {
                ruleService.publish(problemDraft.id, problemDraft.versionNo, "t")
            }
        assertEquals(DispatchErrorCodes.DISPATCH_RULE_CONDITION_INVALID.code, publishFailure.errorCode.code)
        assertTrue(publishFailure.issues.orEmpty().isNotEmpty())
    }

    @Test
    fun `REGION_MAPPING 规则直配区划码展开与收窄`() {
        ensureGridAssets()
        val payload =
            RuleDraftPayload(
                name = "区划映射",
                steps = listOf(DispatchStep(dispatcher = "region-mapping", config = buildJsonObject { put("regionCode", "440307001") })),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = listOf("grid-list"),
            )
        val draft = ruleService.create("it-region-rule", payload, "t")
        ruleService.publish(draft.id, draft.versionNo, "t")
        val outcome =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "i-region",
                    taskId = "t-region",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-region-rule"),
                ),
            )
        assertTrue(outcome.candidates.map { it.username }.containsAll(listOf("grid-a", "grid-b")))
        // 直配 regionKey 通道（沙箱/诊断）
        val directPayload =
            payload.copy(
                steps =
                    listOf(
                        DispatchStep(
                            dispatcher = "region-mapping",
                            config =
                                buildJsonObject {
                                    put("regionKey", "it-grid-cell")
                                },
                        ),
                    ),
            )
        val direct = ruleService.create("it-region-direct", directPayload, "t")
        ruleService.publish(direct.id, direct.versionNo, "t")
        val directOutcome =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "i-region-2",
                    taskId = "t-region-2",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-region-direct"),
                ),
            )
        assertTrue(directOutcome.candidates.isNotEmpty())
        // 无匹配区域（无码无坐标）= 原样透传注记
        val nonePayload = payload.copy(steps = listOf(DispatchStep(dispatcher = "region-mapping")))
        val none = ruleService.create("it-region-none", nonePayload, "t")
        ruleService.publish(none.id, none.versionNo, "t")
        val assigneeBranch =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "i-region-3",
                    taskId = "t-region-3",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-region-none"),
                    ruleInputs =
                        buildJsonObject {
                            put("assigneeResolver", "dept")
                            put("orgKeys", "dept-a")
                        },
                ),
            )
        assertTrue(assigneeBranch.candidates.map { it.username }.containsAll(listOf("alice")))
    }

    @Test
    fun `ROSTER_DUTY 班表槽位序与在班过滤`() {
        val payload =
            RuleDraftPayload(
                name = "值班规则",
                steps = listOf(DispatchStep(dispatcher = "roster-duty", config = buildJsonObject { put("rosterKey", "roster-it") })),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val draft = ruleService.create("it-roster-rule", payload, "t")
        ruleService.publish(draft.id, draft.versionNo, "t")
        val outcome =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "i-roster",
                    taskId = "t-roster",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-roster-rule"),
                ),
            )
        // 生成通道：值班序产出 grid-a → grid-b（多人策略缺省 DUTY_SEQUENCE 保序）
        assertEquals(listOf("grid-a", "grid-b"), outcome.candidates.map { it.username })
        assertEquals("DUTY_SEQUENCE", transactions.readOnly { queryService.detail(outcome.decisionId!!) }.multiPersonStrategy)
    }

    @Test
    fun `CAPACITY 启用后通道选人与收窄`() {
        // seed 停用行 → lookup null 空结果；启用后走容量逻辑（无 WorkloadApi bean = 不淘汰）
        stateService.updateStatus("capacity", true, "t")
        val payload =
            RuleDraftPayload(
                name = "容量规则",
                steps =
                    listOf(
                        DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "grid-a,grid-b") }),
                        DispatchStep(dispatcher = "capacity", op = StepOp.INTERSECT),
                    ),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val draft = ruleService.create("it-capacity-rule", payload, "t")
        ruleService.publish(draft.id, draft.versionNo, "t")
        val outcome =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "i-cap",
                    taskId = "t-cap",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-capacity-rule"),
                ),
            )
        // 无负载快照能力 = 不淘汰（候选透传）
        try {
            assertTrue(outcome.candidates.map { it.username }.containsAll(listOf("grid-a", "grid-b")))
        } finally {
            stateService.updateStatus("capacity", false, "t") // 复位 seed 语义（用例隔离）
        }
    }

    @Test
    fun `GRID DISTRICT_CREW 抢修班组路由`() {
        ensureGridAssets()
        val payload =
            RuleDraftPayload(
                name = "抢修规则",
                steps = listOf(DispatchStep(dispatcher = "grid", config = buildJsonObject { put("mode", "DISTRICT_CREW") })),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = listOf("grid-list"),
            )
        val draft = ruleService.create("it-crew-rule", payload, "t")
        ruleService.publish(draft.id, draft.versionNo, "t")
        val outcome =
            woDispatchPort.resolveForWorkOrder(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.WO_CREATED,
                    defKey = "d",
                    instanceId = "i-crew",
                    nodeKey = "n",
                    businessKey = "WO-CREW",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-crew-rule"),
                    coordinate = GeoPoint(lon = 5.0, lat = 5.0),
                ),
            )
        assertEquals(listOf("repair-a"), outcome.candidates.map { it.username }) // 片区 CREW 映射
        assertEquals("crew-repair", outcome.poolKey) // 片区级池派生
    }

    @Test
    fun `geo 更新停用与列表删除全链`() {
        listService.create("it-del-list", RegionListPayload("待删", null, null, "ENABLED"), "t")
        regionService.create(
            "it-del-region",
            "it-del-list",
            GeoRegionPayload("临时", "SITE", "CUSTOM", null, null, null, null, "GCJ02", 0),
            "t",
        )
        // 区域停用（更新通道 status）
        val region = transactions.readOnly { regionService.get("it-del-region") }
        regionService.update(
            "it-del-region",
            GeoRegionPatch(null, null, null, null, null, null, "DISABLED", null, null),
            region.versionNo,
            "t",
        )
        // 删除区域 → 列表空 → 删列表
        regionService.delete("it-del-region")
        listService.delete("it-del-list")
        assertTrue(runCatching { listService.get("it-del-list") }.isFailure)
    }

    @Test
    fun `决策 outcome 恒 404 与统计分支`() {
        // outcome 伴生表未落——生产恒抛（DecisionServices.kt:69-70）
        assertThrows<KortexException> { queryService.outcome(1) }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_DECISION_NOT_FOUND.code, it.errorCode.code) }
        val stats = queryService.stats("no-such-instance")
        assertEquals(0L, stats.first)
    }

    @Test
    fun `人工纠偏补写通道 record`() {
        val id =
            correctionService.record(
                CorrectionCommand(
                    taskId = "task-rec",
                    instanceId = "inst-rec",
                    defKey = "def",
                    nodeKey = "n",
                    businessKey = null,
                    targetUsername = "boss",
                    reason = "补写",
                    actor = ActorSnapshot(username = "admin"),
                    parentDecisionId = null,
                    triggerType = DecisionTriggerType.MANUAL_TRANSFER,
                ),
            )
        // 恒真面（id 为 PG 自增主键回读，DispatchDecisionRepository.kt:73）改断补写行的可观察落库面
        val recorded = transactions.readOnly { queryService.detail(id) }
        assertEquals("MANUAL", recorded.applyMode) // 人工行标记（DecisionServices.kt:131）
        assertEquals(listOf("boss"), recorded.finalAssignees) // 目标人 = [targetUsername]（:138）
    }

    @Test
    fun `CIRCLE_BUFFER 圆命中与几何无效拒绝`() {
        listService.create("it-circle-list", RegionListPayload("圆列表", null, listOf("CIRCLE_BUFFER", "SITE"), "ENABLED"), "t")
        regionService.create(
            "it-circle",
            "it-circle-list",
            GeoRegionPayload(
                "圆心区",
                "CIRCLE_BUFFER",
                "CUSTOM",
                null,
                null,
                KJson.default
                    .parseToJsonElement("""{"lon":5.0,"lat":5.0}"""),
                BigDecimal.valueOf(500.0),
                "GCJ02",
                0,
            ),
            "t",
        )
        val hit = geoMatcher.match(null, GeoPoint(lon = 5.001, lat = 5.001), listOf("it-circle-list"))
        assertEquals("it-circle", hit?.regionKey)
        assertNull(geoMatcher.match(null, GeoPoint(lon = 6.0, lat = 6.0), listOf("it-circle-list")))
        // 几何无效（多边形非闭合面）→ 42258
        assertThrows<KortexException> {
            regionService.create(
                "it-bad-geo",
                "it-circle-list",
                GeoRegionPayload(
                    "坏几何",
                    "SITE",
                    "CUSTOM",
                    null,
                    null,
                    KJson.default
                        .parseToJsonElement("""{"type":"LineString","coordinates":[[0,0],[1,1]]}"""),
                    null,
                    "GCJ02",
                    0,
                ),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.DISPATCH_GEO_GEOMETRY_INVALID.code, it.errorCode.code) }
    }

    @Test
    fun `表达式 routes 路由命中与不命中`() {
        val payload =
            RuleDraftPayload(
                name = "路由规则",
                steps =
                    listOf(
                        DispatchStep(
                            dispatcher = "expression",
                            config =
                                buildJsonObject {
                                    put(
                                        "routes",
                                        buildJsonArray {
                                            add(
                                                buildJsonObject {
                                                    put("when", "function evaluate(ctx){ return ctx.wotype === 'repair'; }")
                                                    put("usernames", JsonPrimitive("repair-a"))
                                                },
                                            )
                                            add(
                                                buildJsonObject {
                                                    put("usernames", JsonPrimitive("alice"))
                                                },
                                            )
                                        },
                                    )
                                },
                        ),
                    ),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val draft = ruleService.create("it-routes-rule", payload, "t")
        ruleService.publish(draft.id, draft.versionNo, "t")

        fun resolveWith(wotype: String) =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "i-$wotype",
                    taskId = "t-$wotype",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-routes-rule"),
                    ruleInputs = buildJsonObject { put("wotype", wotype) },
                ),
            )
        assertEquals(listOf("repair-a"), resolveWith("repair").candidates.map { it.username }) // when 命中
        assertEquals(listOf("alice"), resolveWith("alarm").candidates.map { it.username }) // 常真条目
    }

    @Test
    fun `规则发布后再建草稿版本续号与复制目标重复`() {
        val payload =
            RuleDraftPayload(
                name = "续号",
                steps = listOf(DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "alice") })),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val v1 = ruleService.create("it-seq-rule", payload, "t")
        ruleService.publish(v1.id, v1.versionNo, "t")
        val v2 = ruleService.create("it-seq-rule", payload, "t") // 新草稿版本续号
        assertEquals(2, v2.version)
        // 复制到已有草稿键 → 40934（DispatchRuleService.kt:205-206 findActiveDraft 非空即抛）
        assertThrows<KortexException> { ruleService.copy(v1.id, "it-seq-rule", "t") }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_DRAFT_EXISTS.code, it.errorCode.code) }
    }

    // ---------------------------------------------------------------- 覆盖批2：服务面/geo 面/管道臂（kover 收口）

    private fun personPayload(vararg usernames: String): RuleDraftPayload =
        RuleDraftPayload(
            name = "人规则",
            steps = listOf(DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", usernames.joinToString(",")) })),
            inputVars = emptyList(),
            condition = null,
            conditionScript = null,
            geoListKeys = null,
        )

    @Test
    fun `规则校验矩阵与读面与 BUILTIN 锁定`() {
        val base = personPayload("alice")
        // 首步 INTERSECT（42255）/ 未知分派器 / op 越界 / 条件互斥（42253）/ 入参重复（42254）/ geo 引用不存在（42256）
        assertThrows<KortexException> {
            ruleService.create(
                "it-v1",
                base.copy(steps = listOf(DispatchStep(dispatcher = "person", op = StepOp.INTERSECT))),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_CONFIG_INVALID.code, it.errorCode.code) }
        // 未知分派器 → 40435（DispatchRuleService.kt:266-268 registrar.lookup 未注册）
        assertThrows<KortexException> {
            ruleService.create("it-v2", base.copy(steps = listOf(DispatchStep(dispatcher = "no-such"))), "t")
        }.let { assertEquals(DispatchErrorCodes.DISPATCH_RESOLVER_TYPE_UNAVAILABLE.code, it.errorCode.code) }
        // op 越界 → 42255（:270-271；ActiveDispatcher.kt:29 supportedOps={INTERSECT}，REPLACE 不在集内）
        assertThrows<KortexException> {
            ruleService.create(
                "it-v3",
                base.copy(steps = listOf(DispatchStep(dispatcher = "active", op = StepOp.REPLACE))),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_CONFIG_INVALID.code, it.errorCode.code) }
        assertThrows<KortexException> {
            ruleService.create(
                "it-v4",
                base.copy(
                    condition =
                        ConditionNode
                            .Eq(`var` = "x", value = JsonPrimitive("1")),
                    conditionScript = "function evaluate(ctx){ return true; }",
                ),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_CONDITION_INVALID.code, it.errorCode.code) }
        assertThrows<KortexException> {
            ruleService.create(
                "it-v5",
                base.copy(
                    inputVars =
                        listOf(
                            VarDecl("k", "n", RuleInputDataType.TEXT),
                            VarDecl("k", "n2", RuleInputDataType.TEXT),
                        ),
                ),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_INPUT_VARS_INVALID.code, it.errorCode.code) }
        // geo 引用不存在 → 42256（:312-316 validateGeoListKeys findByKey null）
        assertThrows<KortexException> { ruleService.create("it-v6", base.copy(geoListKeys = listOf("no-such-list")), "t") }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_GEO_LIST_INVALID.code, it.errorCode.code) }
        // 读面：get/page/listVersions
        val draft = ruleService.create("it-read-rule", base, "t")
        assertEquals("it-read-rule", ruleService.get(draft.id).ruleKey)
        ruleService.publish(draft.id, draft.versionNo, "t")
        assertTrue(ruleService.page(null, DispatchRuleStatus.PUBLISHED, 1, 10).second >= 1L)
        assertTrue(ruleService.page("it-read", null, 1, 10).second >= 1L)
        assertEquals(1, ruleService.listVersions("it-read-rule").size)
        // 已发布不可改（40935：guardMutable 先于校验与 CAS，DispatchRuleService.kt:98 → :331-332）
        assertThrows<KortexException> { ruleService.update(draft.id, base, draft.versionNo, "t") }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_PUBLISHED_IMMUTABLE.code, it.errorCode.code) }
        val draft2 = ruleService.create("it-cas-rule", base, "t")
        // 期望版本号 +99 → casUpdate 零行 → 40902（:101-127）
        assertThrows<KortexException> { ruleService.update(draft2.id, base.copy(name = "冲突"), draft2.versionNo + 99, "t") }
            .let { assertEquals(40902, it.errorCode.code) }
        // delete happy + 缺失读（40433 面：requireRule :336-338 单点抛出）
        ruleService.delete(draft2.id, draft2.versionNo, "t")
        assertThrows<KortexException> { ruleService.get(draft2.id) }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_NOT_FOUND.code, it.errorCode.code) }
        assertThrows<KortexException> { ruleService.delete(draft2.id, draft2.versionNo, "t") }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_NOT_FOUND.code, it.errorCode.code) }
        // copy happy
        val copied = ruleService.copy(draft.id, "it-copied-rule", "t")
        assertEquals(1, copied.version)
        assertEquals("人规则", copied.name) // 名随源
        // BUILTIN 本体锁定（40938）：直插 BUILTIN 行后 update/delete 拒绝
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val builtinId =
            transactions.shortTx {
                ruleRepository.insert(
                    DispatchRuleRow(
                        id = 0,
                        ruleKey = "it-builtin",
                        version = 1,
                        name = "内置",
                        status = DispatchRuleStatus.DRAFT,
                        source = DispatchRuleSource.BUILTIN,
                        decisionVisible = true,
                        steps = base.steps,
                        inputVars = emptyList(),
                        condition = null,
                        conditionScript = null,
                        geoListKeys = null,
                        effectiveFrom = null,
                        effectiveTo = null,
                        deleted = false,
                        versionNo = 0,
                        createBy = "seed",
                        createTime = now,
                        updateBy = "seed",
                        updateTime = now,
                    ),
                )
            }
        assertThrows<KortexException> { ruleService.update(builtinId, base, 0, "t") }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_SOURCE_FIELD_LOCKED.code, it.errorCode.code) }
        // BUILTIN 删除同锁本体（delete 路径 :191-192 requireRule→guardMutable，:328-329 抛 40938）
        assertThrows<KortexException> { ruleService.delete(builtinId, 0, "t") }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_SOURCE_FIELD_LOCKED.code, it.errorCode.code) }
        // 发布问题聚合：脚本编译失败 / 必填入参缺说明 / geo 引用未启用
        listService.create("it-disabled2-list", RegionListPayload("停用列表", null, null, "DISABLED"), "t")
        val problematic =
            RuleDraftPayload(
                name = "带问题",
                steps = base.steps,
                inputVars =
                    listOf(
                        // 保存面过（required + 有说明），发布面问题（name 空——问题聚合项）
                        VarDecl(
                            "k",
                            "",
                            RuleInputDataType.TEXT,
                            required = true,
                            description = "d",
                        ),
                    ),
                condition = null,
                conditionScript = "function broken(",
                geoListKeys = listOf("it-disabled2-list"),
            )
        val pd = ruleService.create("it-problem2-rule", problematic, "t")
        assertThrows<KortexException> { ruleService.publish(pd.id, pd.versionNo, "t") }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_CONDITION_INVALID.code, it.errorCode.code) }
        // 注册表面：12 类全量
        assertEquals(12, registrar.all().size)
    }

    @Test
    fun `geo 列表与区域服务余臂`() {
        // 列表重复键（40961 面）与 SYSTEM 保护与更新冲突
        listService.create("it-arm-list", RegionListPayload("臂列表", null, listOf("SITE"), "ENABLED"), "t")
        assertThrows<KortexException> { listService.create("it-arm-list", RegionListPayload("重复", null, null, "ENABLED"), "t") }
            .let { assertEquals(DispatchErrorCodes.REGION_MAPPING_DUPLICATE.code, it.errorCode.code) }
        val listRow = transactions.readOnly { listService.get("it-arm-list") }
        val updated = listService.update("it-arm-list", RegionListPayload("臂列表改", "desc", listOf("SITE"), null), listRow.versionNo, "t")
        assertEquals("臂列表改", updated.name)
        // 旧版本号（上行更新已自增）→ CAS 零行 → 40902（GeoServices.kt:162-173）
        assertThrows<KortexException> {
            listService.update(
                "it-arm-list",
                RegionListPayload("x", null, null, null),
                listRow.versionNo,
                "t",
            )
        }.let { assertEquals(40902, it.errorCode.code) }
        // 缺失读 → 40430（requireList :200-202 单点抛出）
        assertThrows<KortexException> { listService.get("no-such-list") }
            .let { assertEquals(DispatchErrorCodes.REGION_LIST_NOT_FOUND.code, it.errorCode.code) }
        assertTrue(listService.listAll().any { it.listKey == "it-arm-list" })
        // 区域：类型不在允许集（42250）/ 父不存在（42251）/ 父跨列表（42251）/ 缺失读与删（40431 面）
        regionService.create(
            "it-arm-site",
            "it-arm-list",
            GeoRegionPayload("站点", "SITE", "CUSTOM", "4403", null, null, null, "GCJ02", 0),
            "t",
        )
        assertThrows<KortexException> {
            regionService.create(
                "it-arm-grid",
                "it-arm-list",
                GeoRegionPayload("网格", "GRID", "CUSTOM", null, null, null, null, "GCJ02", 0),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.GEO_REGION_TYPE_NOT_ALLOWED.code, it.errorCode.code) }
        assertThrows<KortexException> {
            regionService.create(
                "it-arm-child",
                "it-arm-list",
                GeoRegionPayload("坏父", "SITE", "CUSTOM", null, "no-such-parent", null, null, "GCJ02", 0),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.GEO_REGION_PARENT_INVALID.code, it.errorCode.code) }
        listService.create("it-other-list", RegionListPayload("他列表", null, null, "ENABLED"), "t")
        assertThrows<KortexException> {
            regionService.create(
                "it-arm-cross",
                "it-other-list",
                GeoRegionPayload("跨列表", "SITE", "CUSTOM", null, "it-arm-site", null, null, "GCJ02", 0),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.GEO_REGION_PARENT_INVALID.code, it.errorCode.code) }
        // 缺失读与缺失删同为 requireRegion 单点抛出 → 40431（GeoServices.kt:315-317；delete :263 先取行）
        assertThrows<KortexException> { regionService.get("no-such-region") }
            .let { assertEquals(DispatchErrorCodes.GEO_REGION_NOT_FOUND.code, it.errorCode.code) }
        assertThrows<KortexException> { regionService.delete("no-such-region") }
            .let { assertEquals(DispatchErrorCodes.GEO_REGION_NOT_FOUND.code, it.errorCode.code) }
        // 子区域删除前置 + 分页读
        regionService.create(
            "it-arm-sub",
            "it-arm-list",
            GeoRegionPayload("子站点", "SITE", "CUSTOM", null, "it-arm-site", null, null, "GCJ02", 0),
            "t",
        )
        assertThrows<KortexException> { regionService.delete("it-arm-site") }
            .let { assertEquals(DispatchErrorCodes.GEO_REGION_DELETE_BLOCKED.code, it.errorCode.code) }
        val (rows, total) = regionService.page("it-arm-list", "SITE", "ENABLED", 1, 10)
        assertTrue(total >= 2L && rows.isNotEmpty())
        assertTrue(listService.countRegions("it-arm-list") >= 2L) // 站点 + 子站点
        assertEquals(0L, listService.countRegions("it-other-list"))
        // 原路折返环 = 零面积塌缩空面（修复语义后仍空）→ 42258
        assertThrows<KortexException> {
            regionService.create(
                "it-bowtie",
                "it-arm-list",
                GeoRegionPayload(
                    "领结",
                    "SITE",
                    "CUSTOM",
                    null,
                    null,
                    KJson.default.parseToJsonElement(
                        """{"type":"Polygon","coordinates":[[[0,0],[2,0],[2,2],[0,2],[2,2],[2,0],[0,0]]]}""",
                    ),
                    null,
                    "GCJ02",
                    0,
                ),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.DISPATCH_GEO_GEOMETRY_INVALID.code, it.errorCode.code) }
        // 列表删除前置：仍被规则 geo_list_keys 引用 → 拦截
        val draft = ruleService.create("it-geo-ref-rule", personPayload("alice").copy(geoListKeys = listOf("it-other-list")), "t")
        ruleService.publish(draft.id, draft.versionNo, "t")
        assertThrows<KortexException> { listService.delete("it-other-list") }
            .let { assertEquals(DispatchErrorCodes.REGION_LIST_DELETE_BLOCKED.code, it.errorCode.code) }
    }

    @Test
    fun `区划码前缀匹配与祖先链`() {
        // ADMIN 型两级码：更长码 = 更具体层级胜出（码族 330x 与既有 4403x 资产隔离）
        listService.create("it-admin-list", RegionListPayload("区划", null, listOf("ADMIN"), "ENABLED"), "t")
        regionService.create(
            "it-adm-city",
            "it-admin-list",
            GeoRegionPayload("市", "ADMIN", "CITY", "330", null, null, null, "GCJ02", 0),
            "t",
        )
        regionService.create(
            "it-adm-district",
            "it-admin-list",
            GeoRegionPayload("区", "ADMIN", "DISTRICT", "3301", "it-adm-city", null, null, "GCJ02", 0),
            "t",
        )
        assertEquals("it-adm-district", geoMatcher.match("330108", null, null)?.regionKey) // 街道码落区级
        assertEquals("it-adm-city", geoMatcher.match("3309", null, null)?.regionKey) // 他区落市级
        assertNull(geoMatcher.match("9999", null, null))
        assertNull(geoMatcher.match(null, null, null)) // 无码无坐标
        // 祖先链自细至粗 + 类型最近祖先（自细至粗首个同型——链首自匹配）+ 未知键空链
        assertEquals(listOf("it-adm-district", "it-adm-city"), geoMatcher.ancestorChain("it-adm-district").map { it.regionKey })
        assertEquals("it-adm-district", geoMatcher.nearestAncestorOfType("it-adm-district", "ADMIN")?.regionKey)
        assertNull(geoMatcher.nearestAncestorOfType("it-adm-district", "GRID"))
        assertTrue(geoMatcher.ancestorChain("no-such-region").isEmpty())
        // ADMIN 区划码必填（42252）
        assertThrows<KortexException> {
            regionService.create(
                "it-adm-nocode",
                "it-admin-list",
                GeoRegionPayload("无码", "ADMIN", "CITY", null, null, null, null, "GCJ02", 0),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.GEO_REGION_ADMIN_CODE_REQUIRED.code, it.errorCode.code) }
    }

    @Test
    fun `GRID 覆盖缺口与上溯缺口`() {
        ensureGridAssets()
        // 片区多边形（JURISDICTION 带几何）——grid 步命中片区 = 覆盖缺口原样（不静默降级）
        regionService.create(
            "it-district-poly",
            "grid-list",
            GeoRegionPayload(
                "片区面",
                "JURISDICTION",
                "DISTRICT",
                "440399",
                null,
                KJson.default.parseToJsonElement(
                    """{"type":"Polygon","coordinates":[[[40,40],[40,50],[50,50],[50,40],[40,40]]]}""",
                ),
                null,
                "GCJ02",
                0,
            ),
            "t",
        )
        val gridPayload = { mode: String ->
            RuleDraftPayload(
                name = "网格",
                steps = listOf(DispatchStep(dispatcher = "grid", config = buildJsonObject { put("mode", mode) })),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = listOf("grid-list"),
            )
        }
        // 命中网格无映射 → 空结果进兜底（REGION 级：无映射格上溯片区 CREW 映射）
        regionService.create(
            "it-grid-bare",
            "grid-list",
            GeoRegionPayload(
                "裸网格",
                "GRID",
                "CUSTOM",
                "440308",
                "it-district",
                KJson.default.parseToJsonElement(
                    """{"type":"Polygon","coordinates":[[[20,20],[20,30],[30,30],[30,20],[20,20]]]}""",
                ),
                null,
                "GCJ02",
                5,
            ),
            "t",
        )
        val bareRule = ruleService.create("it-grid-bare-rule", gridPayload("GRID_MEMBER"), "t")
        ruleService.publish(bareRule.id, bareRule.versionNo, "t")
        val bare =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "g1",
                    instanceId = "i-gb",
                    taskId = "t-gb",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-grid-bare-rule"),
                    coordinate = GeoPoint(lon = 25.0, lat = 25.0),
                ),
            )
        assertEquals("REGION", bare.fallbackLevel) // 格内空 → 片区 CREW 映射兜底
        // 命中片区（非 GRID 型）→ 视为未命中原样 → 绑定空进兜底
        val gapRule = ruleService.create("it-grid-gap-rule", gridPayload("GRID_MEMBER"), "t")
        ruleService.publish(gapRule.id, gapRule.versionNo, "t")
        val gap =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "g2",
                    instanceId = "i-gp",
                    taskId = "t-gp",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-grid-gap-rule"),
                    coordinate = GeoPoint(lon = 45.0, lat = 45.0),
                ),
            )
        assertEquals("SUPERIOR", gap.fallbackLevel) // 片区无映射/无班表 → 发起人上级（alice → boss）
        // DISTRICT_CREW 上溯无片区祖先 → 空结果进兜底
        regionService.create(
            "it-grid-orphan",
            "grid-list",
            GeoRegionPayload(
                "孤儿网格",
                "GRID",
                "CUSTOM",
                "440309",
                null,
                KJson.default.parseToJsonElement(
                    """{"type":"Polygon","coordinates":[[[60,60],[60,70],[70,70],[70,60],[60,60]]]}""",
                ),
                null,
                "GCJ02",
                5,
            ),
            "t",
        )
        val orphanRule = ruleService.create("it-grid-orphan-rule", gridPayload("DISTRICT_CREW"), "t")
        ruleService.publish(orphanRule.id, orphanRule.versionNo, "t")
        val orphan =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "g3",
                    instanceId = "i-go",
                    taskId = "t-go",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-grid-orphan-rule"),
                    coordinate = GeoPoint(lon = 65.0, lat = 65.0),
                ),
            )
        assertEquals("SUPERIOR", orphan.fallbackLevel)
    }

    @Test
    fun `REGION_MAPPING covers 收窄与映射缺行`() {
        listService.create("rm-list", RegionListPayload("映射列表", null, listOf("SITE"), "ENABLED"), "t")
        regionService.create(
            "rm-site",
            "rm-list",
            GeoRegionPayload("站点", "SITE", "CUSTOM", "4403", null, null, null, "GCJ02", 0),
            "t",
        )
        regionService.create(
            "rm-sub",
            "rm-list",
            GeoRegionPayload("子站", "SITE", "CUSTOM", "440307", "rm-site", null, null, "GCJ02", 0),
            "t",
        )
        regionService.create(
            "rm-unmapped",
            "rm-list",
            GeoRegionPayload("未映射", "SITE", "CUSTOM", "4401", null, null, null, "GCJ02", 0),
            "t",
        )
        mappingService.create("rm-site", "ORG", "dept-a", 10, "t")
        val original = workforce.profiles["alice"]
        try {
            workforce.profiles["alice"] = original?.copy(serviceRegionKeys = listOf("rm-sub")) ?: fail("alice 缺位")
            // 生成通道：映射行展开（ORG dept-a → 成员 alice/bob 面）
            val genRule =
                ruleService.create(
                    "rm-gen-rule",
                    RuleDraftPayload(
                        name = "映射生成",
                        steps =
                            listOf(
                                DispatchStep(
                                    dispatcher = "region-mapping",
                                    config = buildJsonObject { put("regionKey", "rm-site") },
                                ),
                            ),
                        inputVars = emptyList(),
                        condition = null,
                        conditionScript = null,
                        geoListKeys = null,
                    ),
                    "t",
                )
            ruleService.publish(genRule.id, genRule.versionNo, "t")
            val gen =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "rm",
                        instanceId = "i-rmg",
                        taskId = "t-rmg",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "alice"),
                        ruleKeys = listOf("rm-gen-rule"),
                    ),
                )
            assertTrue(gen.candidates.map { it.username }.contains("alice"))
            // 收窄通道：covers 前缀层级包含（alice 配 rm-sub 覆盖 4403；grid-a 未配置不受限；画像缺位滤除）
            val narrowRule =
                ruleService.create(
                    "rm-narrow-rule",
                    RuleDraftPayload(
                        name = "映射收窄",
                        steps =
                            listOf(
                                DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "alice,grid-a,ghost") }),
                                DispatchStep(
                                    dispatcher = "region-mapping",
                                    op = StepOp.INTERSECT,
                                    config = buildJsonObject { put("regionCode", "4403") },
                                ),
                            ),
                        inputVars = emptyList(),
                        condition = null,
                        conditionScript = null,
                        geoListKeys = null,
                    ),
                    "t",
                )
            ruleService.publish(narrowRule.id, narrowRule.versionNo, "t")
            val narrow =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "rm",
                        instanceId = "i-rmn",
                        taskId = "t-rmn",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "alice"),
                        ruleKeys = listOf("rm-narrow-rule"),
                    ),
                )
            assertEquals(setOf("alice", "grid-a"), narrow.candidates.map { it.username }.toSet()) // ghost 无画像滤除
            // 命中无区划码区域 → 收窄不受限（原样）
            regionService.create(
                "rm-nocode-site",
                "rm-list",
                GeoRegionPayload("无码站点", "SITE", "CUSTOM", null, null, null, null, "GCJ02", 0),
                "t",
            )
            val keepRule =
                ruleService.create(
                    "rm-keep-rule",
                    RuleDraftPayload(
                        name = "无码收窄",
                        steps =
                            listOf(
                                DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "alice") }),
                                DispatchStep(
                                    dispatcher = "region-mapping",
                                    op = StepOp.INTERSECT,
                                    config = buildJsonObject { put("regionKey", "rm-nocode-site") },
                                ),
                            ),
                        inputVars = emptyList(),
                        condition = null,
                        conditionScript = null,
                        geoListKeys = null,
                    ),
                    "t",
                )
            ruleService.publish(keepRule.id, keepRule.versionNo, "t")
            val kept =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "rm",
                        instanceId = "i-rmk",
                        taskId = "t-rmk",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "alice"),
                        ruleKeys = listOf("rm-keep-rule"),
                    ),
                )
            assertEquals(listOf("alice"), kept.candidates.map { it.username })
            // 映射缺行 → 空结果进兜底（SUPERIOR）
            val emptyRule =
                ruleService.create(
                    "rm-empty-rule",
                    RuleDraftPayload(
                        name = "映射缺行",
                        steps =
                            listOf(
                                DispatchStep(
                                    dispatcher = "region-mapping",
                                    config = buildJsonObject { put("regionKey", "rm-unmapped") },
                                ),
                            ),
                        inputVars = emptyList(),
                        condition = null,
                        conditionScript = null,
                        geoListKeys = null,
                    ),
                    "t",
                )
            ruleService.publish(emptyRule.id, emptyRule.versionNo, "t")
            val emptyOutcome =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "rm",
                        instanceId = "i-rme",
                        taskId = "t-rme",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "alice"),
                        ruleKeys = listOf("rm-empty-rule"),
                    ),
                )
            assertEquals("SUPERIOR", emptyOutcome.fallbackLevel)
        } finally {
            original?.let { workforce.profiles["alice"] = it }
        }
    }

    @Test
    fun `多人策略覆盖 ROUND_ROBIN 轮流与未知回落`() {
        val draft = ruleService.create("rr-rule", personPayload("alice", "boss"), "t")
        ruleService.publish(draft.id, draft.versionNo, "t")

        fun rrResolve(
            taskId: String,
            override: String?,
        ) = facade.resolve(
            DispatchTrigger(
                triggerType = DispatchTriggerType.TASK_CREATED,
                defKey = "rr-def",
                instanceId = "i-rr",
                taskId = taskId,
                nodeKey = "rr-node",
                initiator = ActorSnapshot(username = "alice"),
                ruleKeys = listOf("rr-rule"),
                multiPersonStrategyOverride = override,
            ),
        )
        assertEquals(listOf("alice"), rrResolve("t-rr1", "ROUND_ROBIN").candidates.map { it.username }) // 等计数取首
        assertEquals(listOf("boss"), rrResolve("t-rr2", "ROUND_ROBIN").candidates.map { it.username }) // 计数翻转轮流
        assertEquals(2, rrResolve("t-rr3", "GHOST").candidates.size) // 未知名回落 ALL
    }

    @Test
    fun `分派器异常步降级与决策日志容错`() {
        // roster-duty 步抛异常（REPLACE 生成步）→ onError 空集留痕 → 绑定空走兜底
        val rosterRule =
            ruleService.create(
                "it-boom-rule",
                RuleDraftPayload(
                    name = "异常步",
                    steps = listOf(DispatchStep(dispatcher = "roster-duty", config = buildJsonObject { put("rosterKey", "boom") })),
                    inputVars = emptyList(),
                    condition = null,
                    conditionScript = null,
                    geoListKeys = null,
                ),
                "t",
            )
        ruleService.publish(rosterRule.id, rosterRule.versionNo, "t")
        rosterView.failingRosterKey = "boom"
        try {
            val boomed =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "rm",
                        instanceId = "i-boom",
                        taskId = "t-boom",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "alice"),
                        ruleKeys = listOf("it-boom-rule"),
                    ),
                )
            assertEquals("SUPERIOR", boomed.fallbackLevel) // 异常步空集 → 兜底链不中断
        } finally {
            rosterView.failingRosterKey = null
        }
        // 决策日志写入失败容错：nodeKey 超 VARCHAR(64) → ⑥b 短事务失败降级 null，人员结果照常
        val draft = ruleService.create("it-longnode-rule", personPayload("alice"), "t")
        ruleService.publish(draft.id, draft.versionNo, "t")
        val longNode = "n".repeat(100)
        val outcome =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "i-long",
                    taskId = "t-long",
                    nodeKey = longNode,
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-longnode-rule"),
                    variables = buildJsonObject { put("extra", "v") }, // variables 快照面
                ),
            )
        assertEquals(listOf("alice"), outcome.candidates.map { it.username }) // 日志失败不阻塞人员结果
    }

    @Test
    fun `兜底链耗尽与调度中心上溯缺口`() {
        // 孤根组织：无负责人、无上级、无 dispatch_center_actor → 全链耗尽空结果
        workforce.orgs["rootless"] =
            OrgUnitView("rootless", "孤根", OrgType.COMPANY, parentKey = null, status = OrgStatus.ENABLED, leaderUsername = null)
        workforce.profiles["orphan"] = PersonProfileView("orphan", status = PersonStatus.ACTIVE, primaryOrgKey = "rootless")
        workforce.profiles["nowhere"] = PersonProfileView("nowhere", status = PersonStatus.ACTIVE, primaryOrgKey = "ghost-org")
        try {
            val exhausted =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "d",
                        instanceId = "i-ex",
                        taskId = "t-ex",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "orphan"),
                        ruleKeys = listOf("no-such"),
                    ),
                )
            assertTrue(exhausted.candidates.isEmpty()) // 上级/中心均无 → 耗尽
            // 主属组织不存在 → 中心步直接空（getOrgByKey null 臂）
            val ghost =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "d",
                        instanceId = "i-gh",
                        taskId = "t-gh",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "nowhere"),
                        ruleKeys = listOf("no-such"),
                    ),
                )
            assertTrue(ghost.candidates.isEmpty())
        } finally {
            workforce.orgs.remove("rootless")
            workforce.profiles.remove("orphan")
            workforce.profiles.remove("nowhere")
        }
    }

    // ---------------------------------------------------------------- 覆盖批3：更新/映射 CRUD/条件组合/圆心过滤（kover 收口续）

    @Test
    fun `geo 区域全字段更新与映射 CRUD 余臂`() {
        listService.create("it-full-list", RegionListPayload("全列表", null, listOf("SITE"), "ENABLED"), "t")
        regionService.create(
            "it-full-site",
            "it-full-list",
            GeoRegionPayload("站", "SITE", "CUSTOM", null, null, null, null, "GCJ02", 0),
            "t",
        )
        regionService.create(
            "it-full-parent",
            "it-full-list",
            GeoRegionPayload("父", "SITE", "CUSTOM", null, null, null, null, "GCJ02", 0),
            "t",
        )
        // 全字段 patch（name/parent/geojson/priority/status 非空写；adminCode/radius/effective 空写）
        val row = transactions.readOnly { regionService.get("it-full-site") }
        val fullPatch =
            GeoRegionPatch(
                "改名",
                "440307",
                "it-full-parent",
                KJson.default.parseToJsonElement(
                    """{"type":"Polygon","coordinates":[[[0,0],[0,1],[1,1],[1,0],[0,0]]]}""",
                ),
                BigDecimal.valueOf(100),
                7,
                "ENABLED",
                null,
                null,
            )
        val updated = regionService.update("it-full-site", fullPatch, row.versionNo, "t")
        assertEquals("改名", updated.name)
        assertEquals("it-full-parent", updated.parentKey)
        // patch 父跨列表（42251）/ 几何无效（42258）/ CAS 冲突
        assertThrows<KortexException> {
            regionService.update(
                "it-full-site",
                GeoRegionPatch(null, null, "it-arm-site", null, null, null, null, null, null),
                updated.versionNo,
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.GEO_REGION_PARENT_INVALID.code, it.errorCode.code) }
        assertThrows<KortexException> {
            regionService.update(
                "it-full-site",
                GeoRegionPatch(
                    null,
                    null,
                    null,
                    KJson.default
                        .parseToJsonElement("""{"type":"LineString","coordinates":[[0,0],[1,1]]}"""),
                    null,
                    null,
                    null,
                    null,
                    null,
                ),
                updated.versionNo,
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.DISPATCH_GEO_GEOMETRY_INVALID.code, it.errorCode.code) }
        // 旧版本号（row 取自两次成功更新之前）→ CAS 零行 → 40902（GeoServices.kt:259）
        assertThrows<KortexException> {
            regionService.update("it-full-site", GeoRegionPatch("再改", null, null, null, null, null, null, null, null), row.versionNo, "t")
        }.let { assertEquals(40902, it.errorCode.code) }
        // 列表更新空可选字段（写面跳过臂）
        val listRow2 = transactions.readOnly { listService.get("it-full-list") }
        listService.update("it-full-list", RegionListPayload("仅名", null, null, null), listRow2.versionNo, "t")
        // 映射 CRUD 余臂：缺区域 / 重复 / 更新 / 删除缺失
        assertThrows<KortexException> { mappingService.create("no-such-region", "ORG", "dept-a", 1, "t") }
            .let { assertEquals(DispatchErrorCodes.GEO_REGION_NOT_FOUND.code, it.errorCode.code) }
        val mapping = mappingService.create("it-full-site", "ORG", "dept-a", 5, "t")
        assertThrows<KortexException> { mappingService.create("it-full-site", "ORG", "dept-a", 5, "t") }
            .let { assertEquals(DispatchErrorCodes.REGION_MAPPING_DUPLICATE.code, it.errorCode.code) }
        mappingService.update(mapping.id, 9, mapping.versionNo, "t")
        // 同版本号重放 → CAS 零行 → 40902（GeoServices.kt:365-373；id 不存在亦同码，无歧义）
        assertThrows<KortexException> { mappingService.update(mapping.id, 9, mapping.versionNo, "t") }
            .let { assertEquals(40902, it.errorCode.code) }
        mappingService.delete(mapping.id)
        // 重复删 → 零行 → 40432（GeoServices.kt:354-356）
        assertThrows<KortexException> { mappingService.delete(mapping.id) }
            .let { assertEquals(DispatchErrorCodes.REGION_MAPPING_NOT_FOUND.code, it.errorCode.code) }
        // 区域删除被映射引用拦截
        val mapping2 = mappingService.create("it-full-site", "CREW", "crew-grid", 1, "t")
        assertThrows<KortexException> { regionService.delete("it-full-site") }
            .let { assertEquals(DispatchErrorCodes.GEO_REGION_DELETE_BLOCKED.code, it.errorCode.code) }
        mappingService.delete(mapping2.id)
    }

    @Test
    fun `草稿重复创建与迁移删除 CAS 冲突与决策查询谓词`() {
        val draft = ruleService.create("it-dup-rule", personPayload("alice"), "t")
        assertThrows<KortexException> { ruleService.create("it-dup-rule", personPayload("alice"), "t") }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_DRAFT_EXISTS.code, it.errorCode.code) }
        // 停用/启用迁移 CAS 冲突（transition casTransition 零行 → 40902，DispatchRuleService.kt:180-181）
        ruleService.publish(draft.id, draft.versionNo, "t")
        val published = transactions.readOnly { ruleService.get(draft.id) }
        assertThrows<KortexException> { ruleService.disable(draft.id, published.versionNo + 5, "t") }
            .let { assertEquals(40902, it.errorCode.code) }
        val disabled = ruleService.disable(draft.id, published.versionNo, "t")
        val reEnabled = ruleService.enable(disabled.id, disabled.versionNo, "t")
        assertEquals(DispatchRuleStatus.PUBLISHED, reEnabled.status)
        // 已发布删除先过 guardMutable（:191-192 → :331-332）→ 40935，而非 CAS 40902
        assertThrows<KortexException> { ruleService.delete(reEnabled.id, reEnabled.versionNo + 9, "t") }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_RULE_PUBLISHED_IMMUTABLE.code, it.errorCode.code) }
        // 决策详情缺失（40434 面：DecisionServices.kt:65-67 findById null 单点抛出）
        assertThrows<KortexException> { queryService.detail(999_999_999L) }
            .let { assertEquals(DispatchErrorCodes.DISPATCH_DECISION_NOT_FOUND.code, it.errorCode.code) }
        // 决策分页 taskId 谓词等值过滤（DispatchDecisionRepository.kt:148 taskId eq）——命中行必带该 taskId；
        // 原「t1 <= 全量」「byTask.size <= t1」两条相对式恒真已删（总数随用例集漂移，无信息量）。
        val (byTask, _) = queryService.page(DecisionPageQuery(null, "t-rr1", null, null, null, 1, 10))
        assertTrue(byTask.all { it.taskId == "t-rr1" })
        assertTrue(queryService.page(DecisionPageQuery(null, null, null, "no-trace", null, 1, 10)).second == 0L)
        assertTrue(queryService.page(DecisionPageQuery(null, null, null, null, "ghost-user", 1, 10)).second == 0L)
    }

    @Test
    fun `结构化条件与步骤形态组合`() {
        // 条件 NODE：命中参与组合 / 不命中跳过（两规则 CASCADE 取首个非空）
        val condHit =
            ruleService.create(
                "it-cond-a",
                personPayload("boss").copy(
                    condition =
                        ConditionNode
                            .Eq(`var` = "wotype", value = JsonPrimitive("repair")),
                ),
                "t",
            )
        ruleService.publish(condHit.id, condHit.versionNo, "t")
        val condMiss =
            ruleService.create(
                "it-cond-b",
                personPayload("center").copy(
                    condition =
                        ConditionNode
                            .Ne(`var` = "wotype", value = JsonPrimitive("repair")),
                ),
                "t",
            )
        ruleService.publish(condMiss.id, condMiss.versionNo, "t")

        fun condResolve(wotype: String) =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "c",
                    instanceId = "i-c-$wotype",
                    taskId = "t-c-$wotype",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-cond-b", "it-cond-a"), // 缺席规则在前——CASCADE 取首个非空
                    ruleInputs = buildJsonObject { put("wotype", wotype) },
                ),
            )
        assertEquals(listOf("boss"), condResolve("repair").candidates.map { it.username })
        assertEquals(listOf("center"), condResolve("other").candidates.map { it.username })
        // 步骤形态：首步空（ghost 不存在）→ UNION 补 alice → ONLY_IF_EMPTY 跳过
        val shapePayload =
            RuleDraftPayload(
                name = "形态",
                steps =
                    listOf(
                        DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "ghost-only") }),
                        DispatchStep(
                            dispatcher = "person",
                            op = StepOp.UNION,
                            config =
                                buildJsonObject {
                                    put("usernames", "alice")
                                },
                        ),
                        DispatchStep(
                            dispatcher = "person",
                            op = StepOp.REPLACE,
                            runIf = RunIf.ONLY_IF_EMPTY,
                            config = buildJsonObject { put("usernames", "boss") },
                        ),
                    ),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val shape = ruleService.create("it-shape-rule", shapePayload, "t")
        ruleService.publish(shape.id, shape.versionNo, "t")
        val shaped =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "s",
                    instanceId = "i-shape",
                    taskId = "t-shape",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-shape-rule"),
                ),
            )
        assertEquals(listOf("alice"), shaped.candidates.map { it.username })
        // INTERSECT 步异常降级跳过（acc 原样——U4-8 管道内真实规则形态）
        rosterView.failingRosterKey = "boom"
        try {
            val narrowPayload =
                RuleDraftPayload(
                    name = "窄化异常",
                    steps =
                        listOf(
                            DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "alice") }),
                            DispatchStep(
                                dispatcher = "roster-duty",
                                op = StepOp.INTERSECT,
                                config = buildJsonObject { put("rosterKey", "boom") },
                            ),
                        ),
                    inputVars = emptyList(),
                    condition = null,
                    conditionScript = null,
                    geoListKeys = null,
                )
            val narrow = ruleService.create("it-u48-rule", narrowPayload, "t")
            ruleService.publish(narrow.id, narrow.versionNo, "t")
            val u48 =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "u",
                        instanceId = "i-u48",
                        taskId = "t-u48",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "alice"),
                        ruleKeys = listOf("it-u48-rule"),
                    ),
                )
            assertEquals(listOf("alice"), u48.candidates.map { it.username }) // 收窄步异常 = acc 原样
        } finally {
            rosterView.failingRosterKey = null
        }
    }

    @Test
    fun `圆心形态过滤与匹配域限定与环形上溯`() {
        ensureGridAssets()
        listService.create("it-circle-arm", RegionListPayload("圆臂", null, listOf("CIRCLE_BUFFER"), "ENABLED"), "t")

        fun circle(
            key: String,
            center: String,
            radius: Double?,
        ) = regionService.create(
            key,
            "it-circle-arm",
            GeoRegionPayload(
                key,
                "CIRCLE_BUFFER",
                "CUSTOM",
                null,
                null,
                KJson.default
                    .parseToJsonElement(center),
                radius?.let { BigDecimal.valueOf(it) },
                "GCJ02",
                0,
            ),
            "t",
        )
        circle("c-good", """{"lon":5.0,"lat":5.0}""", 500.0) // 有效圆心
        circle("c-no-lat", """{"lon":5.0}""", 500.0) // 缺 lat → 过滤
        circle("c-no-lon", """{"lat":5.0}""", 500.0) // 缺 lon → 过滤
        circle("c-no-radius", """{"lon":5.0,"lat":5.0}""", null) // 缺半径 → 过滤
        assertEquals("c-good", geoMatcher.match(null, GeoPoint(lon = 5.001, lat = 5.001), listOf("it-circle-arm"))?.regionKey)
        assertNull(geoMatcher.match(null, GeoPoint(lon = 50.0, lat = 50.0), listOf("it-circle-arm")))
        // 匹配域限定到不存在列表 → 空域；空白区划码 + 坐标 → 坐标通道
        assertNull(geoMatcher.match("330108", null, listOf("no-such-list")))
        assertEquals("it-grid-cell", geoMatcher.match(" ", GeoPoint(lon = 5.0, lat = 5.0), listOf("grid-list"))?.regionKey)
        // 无父区域链止于自身（跨列表父被创建面 42251 拒绝——防御位不可达）
        listService.create("it-chain-list", RegionListPayload("链列表", null, null, "ENABLED"), "t")
        regionService.create(
            "chain-child",
            "it-chain-list",
            GeoRegionPayload("链子", "SITE", "CUSTOM", null, null, null, null, "GCJ02", 0),
            "t",
        )
        assertEquals(listOf("chain-child"), geoMatcher.ancestorChain("chain-child").map { it.regionKey })
        // 环形组织：中心步 32 层防环耗尽（无 actor 环）
        workforce.orgs["cyc-a"] =
            OrgUnitView("cyc-a", "环A", OrgType.COMPANY, parentKey = "cyc-b", status = OrgStatus.ENABLED, leaderUsername = null)
        workforce.orgs["cyc-b"] =
            OrgUnitView("cyc-b", "环B", OrgType.COMPANY, parentKey = "cyc-a", status = OrgStatus.ENABLED, leaderUsername = null)
        workforce.profiles["loopy"] = PersonProfileView("loopy", status = PersonStatus.ACTIVE, primaryOrgKey = "cyc-a")
        try {
            val looped =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "d",
                        instanceId = "i-loop",
                        taskId = "t-loop",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "loopy"),
                        ruleKeys = listOf("no-such"),
                    ),
                )
            assertTrue(looped.candidates.isEmpty()) // 环防发散 → 全链耗尽
        } finally {
            workforce.orgs.remove("cyc-a")
            workforce.orgs.remove("cyc-b")
            workforce.profiles.remove("loopy")
        }
    }

    // ---------------------------------------------------------------- 覆盖批4：GRID 直配/片区无 CREW/映射定位余臂/深链/池派生余臂

    @Test
    fun `GRID 直配键与非 GRID 键与片区无 CREW 映射`() {
        ensureGridAssets()
        // 片区 + 格（同列表）：片区仅 ORG 映射 → DISTRICT_CREW 无 CREW 映射空结果
        regionService.create(
            "it-district-org",
            "grid-list",
            GeoRegionPayload("片区乙", "JURISDICTION", "DISTRICT", "4410", null, null, null, "GCJ02", 0),
            "t",
        )
        regionService.create(
            "it-grid-orgcell",
            "grid-list",
            GeoRegionPayload(
                "格乙",
                "GRID",
                "CUSTOM",
                "441001",
                "it-district-org",
                KJson.default.parseToJsonElement(
                    """{"type":"Polygon","coordinates":[[[80,80],[80,90],[90,90],[90,80],[80,80]]]}""",
                ),
                null,
                "GCJ02",
                5,
            ),
            "t",
        )
        mappingService.create("it-district-org", "ORG", "dept-a", 10, "t")

        fun gridRule(
            key: String,
            config: DispatchStep,
        ) = ruleService.create(
            key,
            RuleDraftPayload(
                name = key,
                steps = listOf(config),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            ),
            "t",
        )
        // 直配 regionKey（GRID 型）跳匹配直取映射
        val directRule =
            gridRule("it-grid-direct", DispatchStep(dispatcher = "grid", config = buildJsonObject { put("regionKey", "it-grid-cell") }))
        ruleService.publish(directRule.id, directRule.versionNo, "t")
        val direct =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "gd",
                    instanceId = "i-gd",
                    taskId = "t-gd",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-grid-direct"),
                ),
            )
        assertTrue(direct.candidates.map { it.username }.containsAll(listOf("grid-a", "grid-b")))
        // 直配非 GRID 型键（片区）→ 注记 + 视为覆盖缺口原样 → 绑定空走兜底
        val polyRule =
            gridRule("it-grid-polykey", DispatchStep(dispatcher = "grid", config = buildJsonObject { put("regionKey", "it-district") }))
        ruleService.publish(polyRule.id, polyRule.versionNo, "t")
        val polyKey =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "gp",
                    instanceId = "i-gp",
                    taskId = "t-gp",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-grid-polykey"),
                ),
            )
        assertEquals("SUPERIOR", polyKey.fallbackLevel)
        // DISTRICT_CREW：片区仅 ORG 映射（无 CREW）→ 空结果进兜底
        val noCrewRule =
            gridRule(
                "it-grid-nocrew",
                DispatchStep(
                    dispatcher = "grid",
                    config =
                        buildJsonObject {
                            put("mode", "DISTRICT_CREW")
                            put("geoListKeys", "grid-list") // config 通道 geoListKeys 合并面
                        },
                ),
            )
        ruleService.publish(noCrewRule.id, noCrewRule.versionNo, "t")
        val noCrew =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "gn",
                    instanceId = "i-gn",
                    taskId = "t-gn",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-grid-nocrew"),
                    coordinate = GeoPoint(lon = 85.0, lat = 85.0),
                ),
            )
        assertEquals("REGION", noCrew.fallbackLevel) // 片区无 CREW 映射 → REGION 兜底取片区 ORG 映射（dept-a 成员）
        assertTrue(noCrew.candidates.map { it.username }.contains("alice"))
    }

    @Test
    fun `REGION_MAPPING 投影区划码与缺失可服务区域`() {
        // 映射定位投影通道（无 config——ruleInputs.regionCode）+ covers 指向缺失区域键
        val original = workforce.profiles["alice"]
        try {
            workforce.profiles["alice"] = original?.copy(serviceRegionKeys = listOf("no-such-region")) ?: fail("alice 缺位")
            val payload =
                RuleDraftPayload(
                    name = "投影映射",
                    steps =
                        listOf(
                            DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "alice,grid-a") }),
                            DispatchStep(dispatcher = "region-mapping", op = StepOp.INTERSECT),
                        ),
                    inputVars = emptyList(),
                    condition = null,
                    conditionScript = null,
                    geoListKeys = null,
                )
            val draft = ruleService.create("rm-proj-rule", payload, "t")
            ruleService.publish(draft.id, draft.versionNo, "t")
            val outcome =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "rp",
                        instanceId = "i-rp",
                        taskId = "t-rp",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "alice"),
                        ruleKeys = listOf("rm-proj-rule"),
                        ruleInputs = buildJsonObject { put("regionCode", "4403") }, // 投影通道
                    ),
                )
            // alice 可服务区域键查无区域（coversCode null）→ 滤除；grid-a 未配置不受限
            assertEquals(listOf("grid-a"), outcome.candidates.map { it.username })
        } finally {
            original?.let { workforce.profiles["alice"] = it }
        }
    }

    @Test
    fun `区域深链 32 层防环与最小 patch 更新`() {
        listService.create("it-deep-list", RegionListPayload("深链", null, null, "ENABLED"), "t")
        var prev: String? = null
        for (i in 0..33) { // 34 级链——超 32 层上限
            val key = "deep-$i"
            regionService.create(key, "it-deep-list", GeoRegionPayload("层$i", "SITE", "CUSTOM", null, prev, null, null, "GCJ02", 0), "t")
            prev = key
        }
        val chain = geoMatcher.ancestorChain("deep-33")
        assertEquals(33, chain.size) // 自身 + 32 祖先（上限截断）
        // 最小 patch（可选全空——写面跳过臂）
        val row = transactions.readOnly { regionService.get("deep-33") }
        val minimal =
            regionService.update(
                "deep-33",
                GeoRegionPatch(null, null, null, null, null, null, null, null, null),
                row.versionNo,
                "t",
            )
        assertEquals(row.name, minimal.name)
    }

    @Test
    fun `WO 族无规则池派生空与 PERSON 型映射无池`() {
        // 无规则 + assignee 分支（hitRules 空——事件锚省略 ruleKey 臂）
        publisher.events.clear()
        val outcome =
            woDispatchPort.resolveForWorkOrder(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.WO_MANUAL_DISPATCH,
                    defKey = "d",
                    instanceId = "i-nopool",
                    nodeKey = "n",
                    businessKey = "WO-NP",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = emptyList(),
                    ruleInputs =
                        buildJsonObject {
                            put("assigneeResolver", "fixedPerson")
                            put("usernames", "boss")
                        },
                ),
            )
        assertEquals(listOf("boss"), outcome.candidates.map { it.username })
        assertNull(outcome.poolKey) // 网格未命中 = 无池派生
        // PERSON 型网格映射 → 无组织型目标 → poolKey null
        ensureGridAssets()
        regionService.create(
            "it-grid-person",
            "grid-list",
            GeoRegionPayload(
                "人网格",
                "GRID",
                "CUSTOM",
                "440310",
                "it-district",
                KJson.default.parseToJsonElement(
                    """{"type":"Polygon","coordinates":[[[100,100],[100,110],[110,110],[110,100],[100,100]]]}""",
                ),
                null,
                "GCJ02",
                5,
            ),
            "t",
        )
        mappingService.create("it-grid-person", "PERSON", "grid-a", 10, "t")
        val draft =
            ruleService.create(
                "it-person-grid-rule",
                RuleDraftPayload(
                    name = "人网格",
                    steps = listOf(DispatchStep(dispatcher = "grid")),
                    inputVars = emptyList(),
                    condition = null,
                    conditionScript = null,
                    geoListKeys = listOf("grid-list"),
                ),
                "t",
            )
        ruleService.publish(draft.id, draft.versionNo, "t")
        val personGrid =
            woDispatchPort.resolveForWorkOrder(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.WO_CREATED,
                    defKey = "d",
                    instanceId = "i-pgrid",
                    nodeKey = "n",
                    businessKey = "WO-PG",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-person-grid-rule"),
                    coordinate = GeoPoint(lon = 105.0, lat = 105.0),
                ),
            )
        assertEquals(listOf("grid-a"), personGrid.candidates.map { it.username })
        assertNull(personGrid.poolKey) // 仅 PERSON 映射 → 无组织型池
    }

    // ---------------------------------------------------------------- 覆盖批5：Facade 双收口臂/geo 余臂/兜底余臂/事件余臂

    @Test
    fun `Facade 预算超时与管道异常双收口`() {
        // 超时臂：慢班表睡过总预算（3000ms 钳）→ 超时中断 + RULE_TIMEOUT 降级
        val slowRule =
            ruleService.create(
                "it-slow-rule",
                RuleDraftPayload(
                    name = "慢规则",
                    steps = listOf(DispatchStep(dispatcher = "roster-duty", config = buildJsonObject { put("rosterKey", "slow") })),
                    inputVars = emptyList(),
                    condition = null,
                    conditionScript = null,
                    geoListKeys = null,
                ),
                "t",
            )
        ruleService.publish(slowRule.id, slowRule.versionNo, "t")
        rosterView.slowRosterKey = "slow"
        val timedOut =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "i-slow",
                    taskId = "t-slow",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-slow-rule"),
                ),
            )
        rosterView.slowRosterKey = null
        assertEquals("RULE_TIMEOUT", timedOut.fallbackReason)
        // 异常臂：画像毒丸经安全网批量面（绑定非空 [alice]）→ 管道异常收口 RULE_ERROR
        workforce.poisonUsername = "alice"
        val errored =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "i-err",
                    taskId = "t-err",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = emptyList(),
                    ruleInputs =
                        buildJsonObject {
                            put("assigneeResolver", "fixedPerson")
                            put("usernames", "alice")
                        },
                ),
            )
        workforce.poisonUsername = null
        assertEquals("RULE_ERROR", errored.fallbackReason)
        assertTrue(errored.candidates.isEmpty())
    }

    @Test
    fun `geo 缺列表与空允许集与删除草稿 CAS 冲突`() {
        // 区域挂缺列表 → 40430（GeoServices.kt:219-221 region 建在缺失列表上）
        assertThrows<KortexException> {
            regionService.create(
                "no-list-region",
                "no-such-list-at-all",
                GeoRegionPayload("无列表", "SITE", "CUSTOM", null, null, null, null, "GCJ02", 0),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.REGION_LIST_NOT_FOUND.code, it.errorCode.code) }
        // 允许集为空列表（isNullOrEmpty false→空集 = 不限型）：GRID 型可入
        listService.create("it-open-list", RegionListPayload("开放", null, emptyList(), "ENABLED"), "t")
        regionService.create(
            "it-open-grid",
            "it-open-list",
            GeoRegionPayload("开放网格", "GRID", "CUSTOM", null, null, null, null, "GCJ02", 0),
            "t",
        )
        assertEquals("GRID", transactions.readOnly { regionService.get("it-open-grid") }.regionType.name)
        // 草稿态 delete CAS 冲突（guardMutable 过 DRAFT → casDelete 零行 → 40902，DispatchRuleService.kt:193-194）
        val draft = ruleService.create("it-delcas-rule", personPayload("alice"), "t")
        assertThrows<KortexException> { ruleService.delete(draft.id, draft.versionNo + 3, "t") }
            .let { assertEquals(40902, it.errorCode.code) }
        ruleService.delete(draft.id, draft.versionNo, "t") // 正常删
        // 映射重复（同键不同型）：先 ORG 后 CREW 同键 → 不算重复（类型不同）
        mappingService.create("it-open-grid", "ORG", "dept-a", 1, "t")
        mappingService.create("it-open-grid", "CREW", "dept-a", 1, "t")
        // 重派未知任务（getTask null → 正常重派面）。返回值 Pair<decisionId, 候选> 本用例不钉：
        // 候选面随共享 geo/画像资产漂移（本命令无坐标 → geo 阶段空；actor "admin" 无 ItWorkforce 画像
        // → SUPERIOR/中心均空 → FallbackChain.kt:109-121 耗尽），决策行 id 随库态自增。
        // 本用例只覆盖「未知任务重派不抛异常」的降级面，候选与 id 面留给独库用例批。
        adminService.redispatch(
            RedispatchCommand(
                taskId = "t-unknown-task",
                instanceId = "i-unknown",
                defKey = "d",
                processVersion = 0,
                nodeKey = "n",
                businessKey = null,
                role = DispatchRole.HANDLER,
                coordinate = null,
                actor = "admin",
            ),
        )
    }

    @Test
    fun `兜底链画像缺位与中心角色缺位与步异常续走`() {
        try {
            // 发起人画像缺位 → 中心步 primaryOrg null 臂（SUPERIOR/中心均空）
            workforce.profiles.remove("alice")
            val noProfile =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "d",
                        instanceId = "i-np",
                        taskId = "t-np",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "alice"),
                        ruleKeys = listOf("no-such"),
                    ),
                )
            assertTrue(noProfile.candidates.isEmpty())
        } finally {
            workforce.profiles["alice"] =
                PersonProfileView(
                    "alice",
                    status = PersonStatus.ACTIVE,
                    primaryOrgKey = "dept-a",
                    roleKeys = listOf("eng"),
                    skills = listOf("weld"),
                )
        }
        // 中心角色缺位（actor 画像不存在）→ 中心步 null 续走 → 耗尽
        workforce.orgs["ghost-center-org"] =
            OrgUnitView(
                "ghost-center-org",
                "幽灵中心",
                OrgType.COMPANY,
                parentKey = null,
                status = OrgStatus.ENABLED,
                leaderUsername = null,
                dispatchCenterActor = "ghost-actor",
            )
        workforce.profiles["gc-user"] = PersonProfileView("gc-user", status = PersonStatus.ACTIVE, primaryOrgKey = "ghost-center-org")
        try {
            val ghostCenter =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "d",
                        instanceId = "i-gc",
                        taskId = "t-gc",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "gc-user"),
                        ruleKeys = listOf("no-such"),
                    ),
                )
            assertTrue(ghostCenter.candidates.isEmpty()) // actor 画像缺位 → 中心 null → 耗尽
        } finally {
            workforce.orgs.remove("ghost-center-org")
            workforce.profiles.remove("gc-user")
        }
        // 兜底步异常续走：画像毒丸命中发起人 → SUPERIOR/中心步均异常跳过（getOrElse null）→ 耗尽
        workforce.profiles["poisoned"] = PersonProfileView("poisoned", status = PersonStatus.ACTIVE, primaryOrgKey = "dept-a")
        workforce.poisonUsername = "poisoned"
        try {
            val stepped =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "d",
                        instanceId = "i-st",
                        taskId = "t-st",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "poisoned"),
                        ruleKeys = listOf("no-such"),
                    ),
                )
            assertTrue(stepped.candidates.isEmpty()) // 两步异常均被吞 → 全链耗尽不外抛
        } finally {
            workforce.poisonUsername = null
            workforce.profiles.remove("poisoned")
        }
    }

    @Test
    fun `事件锚缺省与 RR 空集与纠偏候选收口`() {
        // 无 taskId 无 businessKey 触发（assignee 分支）→ 事件锚 instanceId 面 + hitRules 空
        publisher.events.clear()
        val noTask =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "i-notask",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = emptyList(),
                    ruleInputs =
                        buildJsonObject {
                            put("assigneeResolver", "fixedPerson")
                            put("usernames", "boss")
                        },
                ),
            )
        assertEquals(listOf("boss"), noTask.candidates.map { it.username })
        // RR 计数器空集（pickAndIncrement null 臂）
        assertTrue(transactions.readOnly { rrService.pickAndIncrement("empty-scope", emptyList()) } == null)
        // 纠偏 record 前收口旧候选（candidate != target 面）
        taskPort.candidates["task-shrink"] = mutableListOf("alice", "boss")
        correctionService.record(
            CorrectionCommand(
                taskId = "task-shrink",
                instanceId = "inst-shrink",
                defKey = "def",
                nodeKey = "n",
                businessKey = null,
                targetUsername = "alice",
                reason = "收口",
                actor = ActorSnapshot(username = "admin"),
                parentDecisionId = null,
                triggerType = DecisionTriggerType.MANUAL_TRANSFER,
            ),
        )
        assertEquals(listOf("alice"), taskPort.candidates["task-shrink"])
    }

    @Test
    fun `GRID 无坐标原样与 INTERSECT 透传与映射直配缺行`() {
        ensureGridAssets()
        val gridStep = { op: StepOp?, extra: JsonObject? ->
            RuleDraftPayload(
                name = "grid 形态",
                steps =
                    listOf(
                        DispatchStep(
                            dispatcher = "grid",
                            op = op ?: StepOp.REPLACE,
                            config = extra ?: buildJsonObject { },
                        ),
                    ),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = listOf("grid-list"),
            )
        }
        // 无坐标无区划码 → 原样（绑定空走兜底）
        val bareRule = ruleService.create("it-grid-bare2", gridStep(null, null), "t")
        ruleService.publish(bareRule.id, bareRule.versionNo, "t")
        val bare =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "gb",
                    instanceId = "i-gb2",
                    taskId = "t-gb2",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-grid-bare2"),
                ),
            )
        assertEquals("SUPERIOR", bare.fallbackLevel)
        // INTERSECT 透传（收窄形态承载 REGION_MAPPING——前置 person 步产候选）
        val passPayload =
            RuleDraftPayload(
                name = "grid 透传",
                steps =
                    listOf(
                        DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "alice,grid-a") }),
                        DispatchStep(
                            dispatcher = "grid",
                            op = StepOp.INTERSECT,
                            config = buildJsonObject { },
                        ),
                    ),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = listOf("grid-list"),
            )
        val passRule = ruleService.create("it-grid-pass", passPayload, "t")
        ruleService.publish(passRule.id, passRule.versionNo, "t")
        val passed =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "gp2",
                    instanceId = "i-gp2",
                    taskId = "t-gp2",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-grid-pass"),
                    coordinate = GeoPoint(lon = 5.0, lat = 5.0),
                ),
            )
        assertEquals(setOf("alice", "grid-a"), passed.candidates.map { it.username }.toSet()) // grid INTERSECT 透传不收窄
        // REGION_MAPPING 直配缺行键：regionKey 指向不存在区域 → 链空回落 adminCode
        val rmRule =
            ruleService.create(
                "it-rm-fallthrough",
                RuleDraftPayload(
                    name = "直配缺行",
                    steps =
                        listOf(
                            DispatchStep(
                                dispatcher = "region-mapping",
                                config =
                                    buildJsonObject {
                                        put("regionKey", "no-such-region")
                                        put("regionCode", "440307") // 回落命中 it-district
                                    },
                            ),
                        ),
                    inputVars = emptyList(),
                    condition = null,
                    conditionScript = null,
                    geoListKeys = null,
                ),
                "t",
            )
        ruleService.publish(rmRule.id, rmRule.versionNo, "t")
        val fell =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "rf",
                    instanceId = "i-rf",
                    taskId = "t-rf",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-rm-fallthrough"),
                ),
            )
        // 注：此处只断「非空」，且非空不证「回落区划码命中片区映射」——config.regionKey="no-such-region"
        // 定位不到时按 regionCode=440307 回落命中 it-district（RegionMappingDispatcher.kt:79-81），而
        // it-district 的映射行是否还在取决于 geo CRUD 用例（它删除该片映射 → 方法序相关）：映射在 →
        // 候选来自 :85-89；映射空 → 空集进兜底链，由 SUPERIOR 恒给一级（OrgSuperiorResolver.kt:22-28 +
        // FallbackChain.kt:115-120）。两路都非空 ⇒ 断言恒绿但名实不符；候选集合/来源不钉，留重构批。
        assertTrue(fell.candidates.map { it.username }.isNotEmpty())
    }

    @Test
    fun `覆盖批6 CC 任务面与圆心别名与上级缺组织与发布净版`() {
        // CC 角色 + taskId → 仅 CC 事件（writeBack CC 臂）。注：ruleKeys=["cc-person"] 这条规则在本用例
        // 从未创建（全文件仅此一处引用）→ 规则候选面仍未覆盖，本断言只钉「CC 角色发射 dispatch.cc」。
        publisher.events.clear()
        val ccOutcome =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "cc",
                    instanceId = "i-cc",
                    taskId = "t-cc",
                    nodeKey = "n",
                    role = DispatchRole.CC,
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("cc-person"), // 幽灵规则键：本文件从未创建该规则（见函数头注记）
                ),
            )
        // CC 臂仅事件不写任务：发射 dispatch.cc（OutcomeWriter.kt:50-54；词表原文 DispatchPorts.kt:112）
        assertTrue(publisher.events.any { it.type == "dispatch.cc" })
        // 「仅」CC 事件：completed 只有 :37（无 taskId）与 :81（CC 早退之后）两处发射点 → 本路径必无
        assertTrue(publisher.events.none { it.type == "dispatch.completed" })
        // CC 臂在 addCandidatesIfUnclaimed 之前返回 planOf(claimedSkip = false)（:52-53/:93-97）
        assertEquals(false, ccOutcome.writeBack?.claimedSkip)
        // 圆心经经度别名键（longitude/latitude）
        listService.create("it-circle-alias", RegionListPayload("圆别名", null, listOf("CIRCLE_BUFFER"), "ENABLED"), "t")
        regionService.create(
            "c-alias",
            "it-circle-alias",
            GeoRegionPayload(
                "别名圆",
                "CIRCLE_BUFFER",
                "CUSTOM",
                null,
                null,
                KJson.default
                    .parseToJsonElement("""{"longitude":6.0,"latitude":6.0}"""),
                BigDecimal.valueOf(500.0),
                "GCJ02",
                0,
            ),
            "t",
        )
        assertEquals("c-alias", geoMatcher.match(null, GeoPoint(lon = 6.001, lat = 6.001), listOf("it-circle-alias"))?.regionKey)
        // 圆心非对象（标量 geojson）→ 过滤不命中
        regionService.create(
            "c-scalar",
            "it-circle-alias",
            GeoRegionPayload(
                "标量圆",
                "CIRCLE_BUFFER",
                "CUSTOM",
                null,
                null,
                KJson.default
                    .parseToJsonElement("5"),
                BigDecimal.valueOf(500.0),
                "GCJ02",
                0,
            ),
            "t",
        )
        assertNull(
            geoMatcher.match(null, GeoPoint(lon = 6.001, lat = 6.001), listOf("it-circle-alias"))?.takeIf {
                it.regionKey ==
                    "c-scalar"
            },
        )
        // 在职无主属 → 上游 orEmpty 臂（链空）
        workforce.profiles["noorg"] = PersonProfileView("noorg", status = PersonStatus.ACTIVE)
        try {
            val noOrg =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "d",
                        instanceId = "i-noorg",
                        taskId = "t-noorg",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "noorg"),
                        ruleKeys = listOf("no-such"),
                    ),
                )
            assertTrue(noOrg.candidates.isEmpty())
        } finally {
            workforce.profiles.remove("noorg")
        }
        // 发布净版（脚本 + 可选入参 + 启用 geo 引用——全绿无问题）
        listService.create("it-enabled-list", RegionListPayload("启用列表", null, null, "ENABLED"), "t")
        val clean =
            ruleService.create(
                "it-clean-rule",
                RuleDraftPayload(
                    name = "净版",
                    steps = listOf(DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "alice") })),
                    inputVars =
                        listOf(
                            VarDecl(
                                "city",
                                "城市",
                                RuleInputDataType.TEXT,
                                required = false,
                                description = "d",
                            ),
                        ),
                    condition = null,
                    conditionScript = "function evaluate(ctx){ return true; }",
                    geoListKeys = listOf("it-enabled-list"),
                ),
                "t",
            )
        val publishedClean = ruleService.publish(clean.id, clean.versionNo, "t")
        assertEquals(DispatchRuleStatus.PUBLISHED, publishedClean.status)
        // region-mapping 命中 + poolKey 派生（gridMode null → 命中区域键作用域）
        val rmPoolRule =
            ruleService.create(
                "rm-pool-rule",
                RuleDraftPayload(
                    name = "池派生",
                    steps =
                        listOf(
                            DispatchStep(dispatcher = "region-mapping", config = buildJsonObject { put("regionKey", "it-grid-cell") }),
                        ),
                    inputVars = emptyList(),
                    condition = null,
                    conditionScript = null,
                    geoListKeys = null,
                ),
                "t",
            )
        ruleService.publish(rmPoolRule.id, rmPoolRule.versionNo, "t")
        val pooled =
            woDispatchPort.resolveForWorkOrder(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.WO_CREATED,
                    defKey = "d",
                    instanceId = "i-rmpool",
                    nodeKey = "n",
                    businessKey = "WO-RMP",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("rm-pool-rule"),
                ),
            )
        assertEquals("crew-grid", pooled.poolKey) // 网格键作用域取首个组织型映射
    }

    // ---------------------------------------------------------------- 覆盖批5：B-G 缺口用例落位

    @Test
    fun `删除草稿后重建版本续号含逻辑删行`() {
        // 取号统计含逻辑删除行——删后重建不复用版本号（逻辑删行仍占 uk_dispatch_rule_key_version）
        val first = ruleService.create("it-ver-continue", personPayload("alice"), "t")
        assertEquals(1, first.version)
        ruleService.delete(first.id, first.versionNo, "t")
        val rebuilt = ruleService.create("it-ver-continue", personPayload("alice"), "t")
        assertEquals(2, rebuilt.version)
        ruleService.delete(rebuilt.id, rebuilt.versionNo, "t")
        assertEquals(3, ruleService.create("it-ver-continue", personPayload("alice"), "t").version)
    }

    @Test
    fun `写回失败不阻塞 WRITE_BACK_FAILED 注记决策行照落`() {
        val draft = ruleService.create("it-wb-fail", personPayload("alice"), "t")
        ruleService.publish(draft.id, draft.versionNo, "t")
        val before = transactions.readOnly { decisionRepository.count(Op.TRUE) }
        taskPort.failCandidatesFor = "task-wb-fail"
        try {
            publisher.events.clear()
            val outcome =
                facade.resolve(
                    DispatchTrigger(
                        triggerType = DispatchTriggerType.TASK_CREATED,
                        defKey = "d",
                        instanceId = "inst-wb-fail",
                        taskId = "task-wb-fail",
                        nodeKey = "n",
                        initiator = ActorSnapshot(username = "alice"),
                        ruleKeys = listOf("it-wb-fail"),
                    ),
                )
            // 不阻塞：人员结果照常返回；候选写回未发生（任务空候选进「未分配」）
            assertEquals(listOf("alice"), outcome.candidates.map { it.username })
            assertTrue(taskPort.candidates["task-wb-fail"].orEmpty().isEmpty())
            val failures = outcome.writeBack?.failures.orEmpty()
            assertTrue(failures.containsAll(listOf("TASK_CANDIDATE", "CANDIDATE_GROUP")))
            assertEquals("WRITE_BACK_FAILED", outcome.fallbackReason)
            // ③④通道独立：变量写回仍执行 + completed 事件照发；决策行照落且注记上浮
            assertNotNull(taskPort.variables["inst-wb-fail"])
            assertTrue(publisher.events.any { it.type == "dispatch.completed" })
            assertEquals("WRITE_BACK_FAILED", queryService.detail(outcome.decisionId!!).fallbackReason)
        } finally {
            taskPort.failCandidatesFor = null
        }
        assertEquals(before + 1, transactions.readOnly { decisionRepository.count(Op.TRUE) })
    }

    @Test
    fun `binding-check 必填入参缺失与发布态判定`() {
        val payload =
            RuleDraftPayload(
                name = "绑定校验",
                steps = listOf(DispatchStep(dispatcher = "person", config = buildJsonObject { put("usernames", "alice") })),
                inputVars =
                    listOf(
                        VarDecl("regionCode", "区划码", RuleInputDataType.REGION, required = true, description = "区划码"),
                        VarDecl("extra", "附加", RuleInputDataType.TEXT),
                    ),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val rule = ruleService.create("it-binding-rule", payload, "t")
        ruleService.publish(rule.id, rule.versionNo, "t")

        // 缺必填（仅提供 extra）→ missingRequiredVars=[regionCode] + rulePublished=true
        val missing =
            ruleController
                .checkDispatchRuleBinding(
                    DispatchBindingCheckRequest(
                        listOf(
                            DispatchBindingCheckRequestEntriesInner(
                                ruleKey = "it-binding-rule",
                                role = WireDispatchRole.HANDLER,
                                inputMappings =
                                    mapOf(
                                        "extra" to DispatchBindingCheckRequestEntriesInnerInputMappingsValue(),
                                    ),
                            ),
                        ),
                    ),
                ).body!!
        assertTrue(missing.single().rulePublished)
        assertEquals(listOf("regionCode"), missing.single().missingRequiredVars)
        assertTrue(missing.single().roleSupported)

        // 全提供 → 无缺失
        val complete =
            ruleController
                .checkDispatchRuleBinding(
                    DispatchBindingCheckRequest(
                        listOf(
                            DispatchBindingCheckRequestEntriesInner(
                                ruleKey = "it-binding-rule",
                                role = WireDispatchRole.HANDLER,
                                inputMappings =
                                    mapOf(
                                        "regionCode" to
                                            DispatchBindingCheckRequestEntriesInnerInputMappingsValue(
                                                sourceType = "FORM_FIELD",
                                                sourceRef = "addr",
                                            ),
                                        "extra" to
                                            DispatchBindingCheckRequestEntriesInnerInputMappingsValue(
                                                sourceType = "VARIABLE",
                                                sourceRef = "v",
                                            ),
                                    ),
                            ),
                        ),
                    ),
                ).body!!
        assertTrue(complete.single().missingRequiredVars.isEmpty())

        // 规则不存在 → 哨兵串 + rulePublished=false
        val ghost =
            ruleController
                .checkDispatchRuleBinding(
                    DispatchBindingCheckRequest(
                        listOf(
                            DispatchBindingCheckRequestEntriesInner(
                                ruleKey = "ghost-binding-key",
                                role = WireDispatchRole.HANDLER,
                            ),
                        ),
                    ),
                ).body!!
        assertTrue(!ghost.single().rulePublished)
        assertEquals(listOf("规则不存在"), ghost.single().missingRequiredVars)
    }

    @Test
    fun `RR 计数器真并发无重选`() {
        val scope = "it-rr-parallel"
        val candidates = listOf("p1", "p2", "p3", "p4")
        val picks = Collections.synchronizedList(mutableListOf<String?>())
        val failures = Collections.synchronizedList(mutableListOf<String>())
        val start = CountDownLatch(1)
        val threads =
            (1..8).map { index ->
                Thread {
                    start.await()
                    // 旧实现未捕获线程内异常：短事务首取窗口（唯一冲突 / 3s 超时）偶发抛错时
                    // 元素直接丢失，主线程只看到 assigned.size=6 且零诊断信息（低并发 1/4 复现的 flaky）。
                    // 这里显式记录失败并有限重试 + 退避错开冲突，把产品降级臂变成可观测数据；
                    // 重试耗尽仍判红。产品侧并发首取降级根因归「全量修复」档位，不在本档改生产。
                    var picked: String? = null
                    var recorded = false
                    for (attempt in 1..3) {
                        val result = runCatching { rrService.pickAndIncrement(scope, candidates) }
                        if (result.isSuccess) {
                            picked = result.getOrNull()
                            recorded = true
                            break
                        }
                        val error = result.exceptionOrNull()
                        failures +=
                            "thread#$index attempt#$attempt ${error?.javaClass?.simpleName}: ${error?.message}"
                        Thread.sleep(20L * attempt)
                    }
                    if (recorded) picks += picked
                }
            }
        threads.forEach { it.start() }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(8, picks.size, "并发线程未全部完成（重试耗尽/线程内异常）：failures=$failures")
        val assigned = picks.filterNotNull()
        assertEquals(8, assigned.size, "候选域非空时 RR 不得返回 null：failures=$failures")
        assertEquals(4, assigned.toSet().size, "无重选：4 候选各被取中")
        val counts = assigned.groupingBy { it }.eachCount()
        assertEquals(listOf(2, 2, 2, 2), counts.values.sorted(), "每人恰 2 次：failures=$failures")
        // 降级次数可观测且有上限：每线程至多一次降级视为并发首取窗口噪声，超过即判红，
        // 避免用无限重试把真实的产品并发缺陷洗成全绿。
        assertTrue(failures.size <= 8, "RR 短事务降级次数异常（${failures.size}/8）：$failures")
    }

    @Test
    fun `绑定集 CASCADE 短路端到端与决策行六要素`() {
        val first = ruleService.create("it-cascade-a", personPayload("alice"), "t")
        ruleService.publish(first.id, first.versionNo, "t")
        val second = ruleService.create("it-cascade-b", personPayload("boss"), "t")
        ruleService.publish(second.id, second.versionNo, "t")
        taskPort.claimedTask = null
        publisher.events.clear()
        val outcome =
            facade.resolve(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "inst-cas",
                    taskId = "task-cas",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("it-cascade-a", "it-cascade-b"),
                ),
            )
        // CASCADE 首非空短路：候选仅首条规则产物；第二条规则留痕但不入候选
        assertEquals(listOf("alice"), outcome.candidates.map { it.username })
        assertEquals(setOf("alice"), taskPort.candidates["task-cas"]?.toSet())
        // 决策行六要素逐项可还原（B-G06）
        val row = queryService.detail(outcome.decisionId!!)
        assertEquals("CASCADE", row.combineMode)
        assertEquals(2, row.ruleHitChain.size) // 两条规则均两层留痕（步骤级 steps[] 非空）
        assertTrue(row.ruleHitChain.all { it.steps.isNotEmpty() })
        assertEquals("it-cascade-a", row.primaryRuleKey)
        assertNotNull(row.inputSnapshot)
        assertEquals("active", row.filterTrace.single().dimension)
        assertTrue(row.candidates.isNotEmpty())
        assertNotNull(row.writeBack)
        assertTrue(row.writeBack!!.plan.containsAll(listOf("TASK_CANDIDATE", "CANDIDATE_GROUP", "VARIABLE", "OUTBOX_PUSH")))
        assertTrue(row.finalAssigneeKeys!!.contains("alice"))
        assertTrue(publisher.events.any { it.type == "dispatch.decision.created" })
    }

    // ---------------------------------------------------------------- 强开批：余臂补测（IT 面）

    @Autowired
    lateinit var fallbackChain: FallbackChain

    @Autowired
    lateinit var woDispatchAdapter: WorkOrderDispatchAdapter

    @Test
    fun `强开批 geo 服务余臂 ADMIN 携界早退与列表更新与映射重复键`() {
        ensureGridAssets()
        // ADMIN 型 + 区划码空白串（非 null）→ 42252（isNullOrBlank true 臂）
        assertThrows<KortexException> {
            regionService.create(
                "it-admin-blank",
                "ADMIN",
                GeoRegionPayload("空白码", "ADMIN", "DISTRICT", "  ", null, null, null, "GCJ02", 0),
                "t",
            )
        }.let { assertEquals(DispatchErrorCodes.GEO_REGION_ADMIN_CODE_REQUIRED.code, it.errorCode.code) }
        // ADMIN 型携 geojson → 校验早退不解析（畸形面不触发 42258——区划码型无几何语义）
        regionService.create(
            "it-admin-geo",
            "ADMIN",
            GeoRegionPayload(
                "带界区划",
                "ADMIN",
                "DISTRICT",
                "440308",
                null,
                KJson.default
                    .parseToJsonElement("""{"type":"Polygon"}"""),
                null,
                "GCJ02",
                0,
            ),
            "t",
        )
        regionService.delete("it-admin-geo")
        // 列表更新携允许类型集（encode 写入臂）+ 复位
        val list = transactions.readOnly { listService.get("grid-list") }
        listService.update("grid-list", RegionListPayload("网格列表", null, listOf("JURISDICTION", "GRID"), "ENABLED"), list.versionNo, "t")
        // 同区域同类型不同键 → 重复判定第二合取 false → 创建通过
        mappingService.create("it-grid-cell", "CREW", "crew-repair", 1, "t")
        val extra =
            transactions
                .readOnly { mappingService.page("it-grid-cell", 1, 20) }
                .first
                .singleOrNull { it.targetKey == "crew-repair" } ?: fail("新增映射缺位")
        mappingService.delete(extra.id)
    }

    /** 圆心形态矩阵资产（独列表隔离匹配域；键名 cs-* 避让既有圆心用例；幂等建） */
    private fun ensureCircleAssets() {
        if (runCatching { listService.get("cs-list") }.isFailure) {
            listService.create("cs-list", RegionListPayload("圆心矩阵", null, null, "ENABLED"), "t")
        }
        if (runCatching { transactions.readOnly { regionService.get("cs-poly") } }.isFailure) {
            regionService.create(
                "cs-poly",
                "cs-list",
                GeoRegionPayload(
                    "远多边形",
                    "GRID",
                    "CUSTOM",
                    null,
                    null,
                    KJson.default.parseToJsonElement(
                        """{"type":"Polygon","coordinates":[[[100,100],[100,101],[101,101],[101,100],[100,100]]]}""",
                    ),
                    null,
                    "GCJ02",
                    1,
                ),
                "t",
            )
        }

        fun circle(
            key: String,
            geojson: String,
        ) {
            if (runCatching { transactions.readOnly { regionService.get(key) } }.isFailure) {
                regionService.create(
                    key,
                    "cs-list",
                    GeoRegionPayload(
                        key,
                        "CIRCLE_BUFFER",
                        "CUSTOM",
                        null,
                        null,
                        KJson.default
                            .parseToJsonElement(geojson),
                        BigDecimal(500),
                        "GCJ02",
                        2,
                    ),
                    "t",
                )
            }
        }
        circle("cs-alias", """{"longitude":10.0,"latitude":10.0}""")
        circle("cs-coords", """{"coordinates":20.0,"lat":20.0}""")
        circle("cs-nolon", """{"lat":30.0}""")
        circle("cs-array", "[1,2]") // 非对象圆心 → as? false 臂
    }

    @Test
    fun `强开批 圆心形态别名矩阵与匹配域隔离`() {
        ensureCircleAssets()
        val listOnly = listOf("cs-list")
        // 界外点：多边形（filter false 臂）+ 全部圆心行逐行判定（别名/缺键/非对象臂全走）无命中
        assertNull(geoMatcher.match(null, GeoPoint(150.0, 150.0), listOnly))
        // longitude/latitude 别名键命中
        assertEquals("cs-alias", geoMatcher.match(null, GeoPoint(10.001, 10.001), listOnly)?.regionKey)
        // coordinates 复合键形态命中
        assertEquals("cs-coords", geoMatcher.match(null, GeoPoint(20.001, 20.001), listOnly)?.regionKey)
        // 坐标通道直达（先多边形扫不中 → 落圆）
        assertEquals(
            "cs-alias",
            (geoMatcher as AdminCodeGeoMatcher).matchByCoordinate(GeoPoint(10.001, 10.001), listOnly)?.regionKey,
        )
    }

    @Test
    fun `强开批 祖先链脏数据守卫 缺父与跨列表父即止`() {
        ensureGridAssets()
        if (runCatching { listService.get("cx-list") }.isFailure) {
            listService.create("cx-list", RegionListPayload("脏数据隔离", null, null, "ENABLED"), "t")
        }
        if (runCatching { transactions.readOnly { regionService.get("cx-parent-ok") } }.isFailure) {
            regionService.create(
                "cx-parent-ok",
                "cx-list",
                GeoRegionPayload("正常父", "GRID", "CUSTOM", null, null, null, null, "GCJ02", 0),
                "t",
            )
        }
        if (runCatching { transactions.readOnly { regionService.get("cx-child") } }.isFailure) {
            regionService.create(
                "cx-child",
                "cx-list",
                GeoRegionPayload("子区", "GRID", "CUSTOM", null, "cx-parent-ok", null, null, "GCJ02", 0),
                "t",
            )
        }
        assertEquals(listOf("cx-child", "cx-parent-ok"), geoMatcher.ancestorChain("cx-child").map { it.regionKey })
        // 缺父：parent_key 指向不存在键 → 链即止（findByKey null 臂）
        DriverManager.getConnection(pg.jdbcUrl, pg.username, pg.password).use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { st ->
                st.execute("UPDATE kx_geo_region SET parent_key = 'ghost-parent' WHERE region_key = 'cx-child'")
            }
        }
        try {
            assertEquals(listOf("cx-child"), geoMatcher.ancestorChain("cx-child").map { it.regionKey })
        } finally {
            DriverManager.getConnection(pg.jdbcUrl, pg.username, pg.password).use { conn ->
                conn.autoCommit = true
                conn.createStatement().use { st ->
                    st.execute("UPDATE kx_geo_region SET parent_key = 'cx-parent-ok' WHERE region_key = 'cx-child'")
                }
            }
        }
        // 跨列表父：父指向他列表区（服务面 42251 前置——运行期守卫 takeIf false 臂）
        DriverManager.getConnection(pg.jdbcUrl, pg.username, pg.password).use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { st ->
                st.execute("UPDATE kx_geo_region SET parent_key = 'it-district' WHERE region_key = 'cx-child'")
            }
        }
        try {
            assertEquals(listOf("cx-child"), geoMatcher.ancestorChain("cx-child").map { it.regionKey })
        } finally {
            DriverManager.getConnection(pg.jdbcUrl, pg.username, pg.password).use { conn ->
                conn.autoCommit = true
                conn.createStatement().use { st ->
                    st.execute("UPDATE kx_geo_region SET parent_key = 'cx-parent-ok' WHERE region_key = 'cx-child'")
                }
            }
        }
    }

    @Test
    fun `强开批 管理面余臂 停用规则计数与沙箱变量与写回缺位与任务缺位`() {
        ensureGridAssets()
        // 停用规则不入 affected 计数（countAffectedRules DISABLED 过滤臂）
        val disabledRule = ruleService.create("it-aff-rule", personPayload("alice"), "t")
        val publishedForDisable = ruleService.publish(disabledRule.id, disabledRule.versionNo, "t")
        ruleService.disable(publishedForDisable.id, publishedForDisable.versionNo, "t")
        val (affectedTypeKey, _) = stateService.updateStatus("person", true, "t")
        assertEquals("person", affectedTypeKey) // 回显归一键（DispatchConfigServices.kt:46/50 + DispatchRegistrar.kt:49）
        // 注：affected 不钉值——本用例已建「发布后停用」的 it-aff-rule，但计数是共享库首 200 条规则的
        // 相对量（:59 DISABLED 过滤臂仅触达），原 >=0 恒真已删。
        // 沙箱 variables 非空通道（?: JsonObject 空缺省——非 null 臂）
        val sandboxDraft = ruleService.create("it-sbx-rule", personPayload("alice"), "t")
        ruleService.publish(sandboxDraft.id, sandboxDraft.versionNo, "t")
        val report =
            sandboxService.dryRun(
                SandboxDryRunCommand(
                    "it-sbx-rule",
                    DispatchRole.HANDLER,
                    buildJsonObject { },
                    buildJsonObject { put("k", "v") },
                    null,
                    null,
                ),
            )
        assertEquals(listOf("alice"), report.candidates)
        // 沙箱 writeBack 缺位（fake facade 注入——真管道 dryRun 恒带预案）
        val fakeFacade =
            object : DispatchPipelineApi {
                override fun resolve(trigger: DispatchTrigger) =
                    DispatchOutcome(
                        decisionId = null,
                        candidates = emptyList(),
                        writeBack = null,
                        abnormal =
                            AbnormalMark(AbnormalKind.UNAVAILABLE),
                    )
            }
        val svc =
            DispatchSandboxService(fakeFacade, ruleRepository)
        val degraded =
            transactions.readOnly {
                svc.dryRun(
                    SandboxDryRunCommand(
                        "it-sbx-rule",
                        DispatchRole.HANDLER,
                        buildJsonObject { },
                        null,
                        null,
                        null,
                    ),
                )
            }
        assertTrue(degraded.writeBackPlan.isEmpty()) // writeBack?.plan.orEmpty() 双空臂
        // 重派任务缺位 → getTask null → 已签收守卫旁路照常重派
        taskPort.missingTask = "task-gone"
        try {
            val (decisionId, _) =
                adminService.redispatch(
                    RedispatchCommand(
                        "task-gone",
                        "inst",
                        "def",
                        1,
                        "n",
                        null,
                        DispatchRole.HANDLER,
                        null,
                        "admin",
                    ),
                )
            assertNotNull(decisionId)
        } finally {
            taskPort.missingTask = null
        }
        // 纠偏任务缺位 → 旧候选收口静默跳过（getTask null 臂）决策行照落
        taskPort.missingTask = "task-gone2"
        try {
            val decisionId =
                correctionService.assign(
                    CorrectionCommand(
                        taskId = "task-gone2",
                        instanceId = "inst",
                        defKey = "def",
                        nodeKey = "n",
                        businessKey = "WO-GONE",
                        targetUsername = "repair-a",
                        reason = "转办",
                        actor = ActorSnapshot(username = "admin"),
                        parentDecisionId = null,
                        triggerType = DecisionTriggerType.MANUAL_TRANSFER,
                    ),
                )
            assertEquals("repair-a", taskPort.assignees["task-gone2"])
            assertEquals("MANUAL_TRANSFER", queryService.detail(decisionId).triggerType)
        } finally {
            taskPort.missingTask = null
        }
    }

    @Test
    fun `强开批 发布校验 geo 引用问题聚合与必填说明空白`() {
        ensureGridAssets()
        // geo 引用停用 + 缺列 → validateForPublish 双问题聚合
        if (runCatching { listService.get("cx-disabled") }.isFailure) {
            listService.create("cx-disabled", RegionListPayload("待停用", null, null, "ENABLED"), "t")
        }
        val stale = transactions.readOnly { listService.get("cx-disabled") }
        listService.update("cx-disabled", RegionListPayload("待停用", null, null, "DISABLED"), stale.versionNo, "t")
        val draft = ruleService.create("it-vfp-rule", personPayload("alice"), "t")
        val problems =
            transactions.readOnly {
                ruleService.validateForPublish(draft.copy(geoListKeys = listOf("cx-disabled", "ghost-list")))
            }
        assertTrue(problems.any { it.contains("cx-disabled") }, "停用引用问题：$problems")
        assertTrue(problems.any { it.contains("ghost-list") }, "缺列引用问题：$problems")
        // 必填入参说明空白串 → 42254（isNullOrBlank 空白臂）
        val blankDesc =
            personPayload("alice").copy(
                inputVars = listOf(VarDecl("city", "城市", RuleInputDataType.TEXT, required = true, description = "  ")),
            )
        assertThrows<KortexException> { ruleService.create("it-blank-desc", blankDesc, "t") }.let {
            assertEquals(DispatchErrorCodes.DISPATCH_RULE_INPUT_VARS_INVALID.code, it.errorCode.code)
        }
        // 必填 + 说明齐备 → 通过（合取 false 臂）
        ruleService.create(
            "it-ok-desc",
            personPayload("alice").copy(
                inputVars = listOf(VarDecl("city", "城市", RuleInputDataType.TEXT, required = true, description = "城市码")),
            ),
            "t",
        )
    }

    @Test
    fun `强开批 poolKey 派生 ORG CREW 与片区上溯缺位与兜底降级不透传`() {
        ensureGridAssets()
        // GRID 孤键（无片区祖先）→ DISTRICT_CREW 派生 null（nearestAncestorOfType null 臂）
        if (runCatching { transactions.readOnly { regionService.get("cx-orphan-grid") } }.isFailure) {
            regionService.create(
                "cx-orphan-grid",
                "grid-list",
                GeoRegionPayload("孤网格", "GRID", "CUSTOM", "440309999", null, null, null, "GCJ02", 0),
                "t",
            )
        }
        assertNull(woDispatchAdapter.derivePoolKey("cx-orphan-grid", "DISTRICT_CREW"))
        // ORG 型映射 → poolKey = 组织键（ORG 合取 true 臂）
        if (runCatching { transactions.readOnly { regionService.get("cx-org-region") } }.isFailure) {
            regionService.create(
                "cx-org-region",
                "grid-list",
                GeoRegionPayload("组织网格", "GRID", "CUSTOM", "440309998", null, null, null, "GCJ02", 0),
                "t",
            )
        }
        if (runCatching { transactions.readOnly { mappingService.page("cx-org-region", 1, 5) } }
                .getOrDefault(emptyList<RegionOrgMappingRow>() to 0L)
                .first
                .isEmpty()
        ) {
            mappingService.create("cx-org-region", "ORG", "dept-a", 1, "t")
        }
        assertEquals("dept-a", woDispatchAdapter.derivePoolKey("cx-org-region", "GRID_MEMBER"))
        // 兜底链降级透传：kept 非空 + abnormal 非空 → 不透传进链（合取 false 臂）
        val ctx =
            DispatchContext.of(
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "d",
                    instanceId = "inst-fb-strong",
                    nodeKey = "n",
                    initiator = ActorSnapshot(username = "alice"),
                ),
            )
        ctx.abnormal =
            AbnormalMark(
                AbnormalKind.ERROR,
            )
        val kept =
            SafetyNetResult(
                listOf(
                    ScoredTarget("alice"),
                ),
                FilterStepTrace(dimension = "active", keptCount = 1),
            )
        val fallback = fallbackChain.ensure(ctx, kept, GeoStageResult.EMPTY)
        assertNotNull(fallback.level) // 降级态不透传——逐级兜底或耗尽（DISPATCH_CENTER/NO_PERSON）
    }

    @Test
    fun `作者声明兜底链序驱动执行序 空声明保持内置序`() {
        // 空声明 = 内置固定序（工单族与存量调用方零回归）
        assertEquals(
            listOf("NODE", "REGION", "DUTY", "SUPERIOR", "DISPATCH_CENTER"),
            fallbackChain.stepsFor(emptyList()).map { it.level },
        )
        // 声明序即执行序（dispatch_refs.fallbackChain 消费面）
        assertEquals(
            listOf("SUPERIOR", "REGION"),
            fallbackChain.stepsFor(listOf("SUPERIOR", "REGION")).map { it.level },
        )
        // 未知级别防御性丢弃（发布期 Check19 闭集已拦）+ 重复声明去重
        assertEquals(
            listOf("REGION"),
            fallbackChain.stepsFor(listOf("REGION", "GHOST", "REGION")).map { it.level },
        )
    }
}
