package dev.yidafu.kortex.dispatch

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.dispatch.api.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.DispatchConfigSource
import dev.yidafu.kortex.dispatch.api.DispatchEvent
import dev.yidafu.kortex.dispatch.api.DispatchEventPublisher
import dev.yidafu.kortex.dispatch.api.DispatchPipelineApi
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.dispatch.api.OrgQueryApi
import dev.yidafu.kortex.dispatch.api.OrgStatus
import dev.yidafu.kortex.dispatch.api.OrgType
import dev.yidafu.kortex.dispatch.api.OrgUnitView
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.PersonProfileView
import dev.yidafu.kortex.dispatch.api.PersonStatus
import dev.yidafu.kortex.dispatch.api.PersonSummaryView
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.dispatch.assignee.core.AssigneeResolverRouter
import dev.yidafu.kortex.dispatch.assignee.core.BuiltInAssigneeResolvers
import dev.yidafu.kortex.dispatch.config.core.DispatchRuleService
import dev.yidafu.kortex.dispatch.config.core.RuleDraftPayload
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatchRuleRepository
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatcherStateRepository
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStep
import dev.yidafu.kortex.dispatch.core.DispatchFacade
import dev.yidafu.kortex.dispatch.decision.core.CorrectionCommand
import dev.yidafu.kortex.dispatch.decision.core.DecisionLogger
import dev.yidafu.kortex.dispatch.decision.core.DecisionQueryService
import dev.yidafu.kortex.dispatch.decision.core.ManualCorrectionService
import dev.yidafu.kortex.dispatch.decision.domain.repository.DispatchDecisionRepository
import dev.yidafu.kortex.dispatch.decision.domain.table.DecisionTriggerType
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
import dev.yidafu.kortex.dispatch.geo.core.GeoRegionService
import dev.yidafu.kortex.dispatch.geo.core.JtsGeometryValidator
import dev.yidafu.kortex.dispatch.geo.core.RegionListService
import dev.yidafu.kortex.dispatch.geo.core.RegionOrgMappingService
import dev.yidafu.kortex.dispatch.geo.core.RuleGeoReferencingImpl
import dev.yidafu.kortex.dispatch.geo.domain.repository.GeoRegionRepository
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionListRepository
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionOrgMappingRepository
import dev.yidafu.kortex.dispatch.infra.DispatchExecutor
import dev.yidafu.kortex.dispatch.infra.DispatchRegistrar
import dev.yidafu.kortex.dispatch.infra.DispatchTransactions
import dev.yidafu.kortex.dispatch.infra.JtsLinearScanMatcher
import dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator
import dev.yidafu.kortex.dispatch.pipeline.core.ActiveSafetyNet
import dev.yidafu.kortex.dispatch.pipeline.core.DispatchGuard
import dev.yidafu.kortex.dispatch.pipeline.core.DispatchPipeline
import dev.yidafu.kortex.dispatch.pipeline.core.FallbackChain
import dev.yidafu.kortex.dispatch.pipeline.core.MultiPersonStrategy
import dev.yidafu.kortex.dispatch.pipeline.core.OutcomeApplier
import dev.yidafu.kortex.dispatch.pipeline.core.OutcomeWriter
import dev.yidafu.kortex.dispatch.pipeline.core.RrCounterService
import dev.yidafu.kortex.dispatch.pipeline.core.RuleResolver
import dev.yidafu.kortex.dispatch.pipeline.core.SuperiorFallbackSteps
import dev.yidafu.kortex.dispatch.pipeline.core.WorkOrderDispatchAdapter
import dev.yidafu.kortex.dispatch.pipeline.domain.repository.DispatchRrCounterRepository
import dev.yidafu.kortex.flow.infra.FlowTaskAssignmentAdapter
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import java.sql.PreparedStatement
import java.sql.Types
import javax.sql.DataSource
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.postgresql.util.PGobject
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
 * D2 写回真实化 IT（写回四通道 × kx_flow_task 真表——裁定适配器
 * FlowTaskAssignmentAdapter 真身入链，替身 DispatchDomainIT.ItTaskPort 的真实链收口）：
 * ①流程变量 kx_flow_variable ②候选 kx_flow_task.candidate_users/groups ③④出箱 = 端口面捕获
 * （dispatch.completed / dispatch.cc——真库出箱行由 kortex-app DispatchOutboxBridge IT 断言）+
 * TASK_CLAIMED 守卫（claimedSkip 注记）+ 写回失败不阻塞（WRITE_BACK_FAILED 注记）+
 * 人工指派真实链（候选收口幂等静默 + setAssignee + MANUAL_REASSIGN 决策行）。
 */
@SpringBootTest(classes = [DispatchFlowTaskWriteBackIT.Cfg::class])
class DispatchFlowTaskWriteBackIT {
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
        DispatchFacade::class,
        DispatchRegistrar::class,
        DispatchExecutor::class,
        DispatchTransactions::class,
        ScriptExpressionEvaluator::class,
        BoundScriptEvaluator::class,
        // D2 真实链：TaskAssignmentPort 生产适配器真身（本 IT 无 DispatchPortDefaults——显式 Import 单一供给）
        FlowTaskAssignmentAdapter::class,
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

        @Bean
        fun publisher(): ItPublisher = ItPublisher()

        @Bean
        fun schemaBoot(ds: DataSource) = SchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = V7（分派）+ V17/V21（流程任务面 + 变量面）迁移 SQL 真身 */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            listOf("V7__dispatch.sql", "V17__flow_core_tables.sql", "V21__flow_variable.sql").forEach { resource ->
                val sql =
                    SchemaBoot::class.java.classLoader
                        .getResource(resource)!!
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
                    statements.forEach { stmt -> conn.createStatement().use { it.execute(stmt) } }
                }
            }
        }
    }

    // ---------------------------------------------------------------- 测试替身（最小面——管道仅 person 分派器路径）

    class ItWorkforce :
        PersonProfileApi,
        OrgQueryApi {
        val profiles =
            mutableMapOf(
                "grid-a" to PersonProfileView("grid-a", status = PersonStatus.ACTIVE, primaryOrgKey = "company"),
                "grid-b" to PersonProfileView("grid-b", status = PersonStatus.ACTIVE, primaryOrgKey = "company"),
                "boss" to PersonProfileView("boss", status = PersonStatus.ACTIVE, primaryOrgKey = "company"),
            )
        val orgs =
            mutableMapOf(
                "company" to
                    OrgUnitView("company", "公司", OrgType.COMPANY, parentKey = null, status = OrgStatus.ENABLED, leaderUsername = "boss"),
            )

        override fun byUsername(username: String): PersonProfileView? = profiles[username]

        override fun batchByUsername(usernames: Collection<String>): List<PersonProfileView> = usernames.mapNotNull { profiles[it] }

        override fun listByRoleKey(roleKey: String): List<PersonSummaryView> =
            profiles.values.filter { roleKey in it.roleKeys }.map { PersonSummaryView(it.username, status = it.status) }

        override fun getOrgByKey(orgKey: String): OrgUnitView? = orgs[orgKey]

        override fun listOrgMembers(orgKey: String): List<PersonSummaryView> =
            profiles.values.filter { it.primaryOrgKey == orgKey }.map { PersonSummaryView(it.username, status = it.status) }

        override fun listSubtreeOrgKeys(orgKey: String): List<String> = listOf(orgKey)

        override fun resolveCompany(orgKey: String): OrgUnitView? = orgs["company"]

        override fun listByCrewTree(treeKey: String): List<OrgUnitView> = emptyList()
    }

    /** 出箱端口捕获面（③④通道端口语义——真库出箱行由 kortex-app DispatchOutboxBridge IT 断言） */
    class ItPublisher : DispatchEventPublisher {
        val events = mutableListOf<DispatchEvent>()

        override fun publishAfterCommit(event: DispatchEvent) {
            events += event
        }
    }

    // ---------------------------------------------------------------- 注入面

    @Autowired
    lateinit var ruleService: DispatchRuleService

    @Autowired
    lateinit var facade: DispatchPipelineApi

    @Autowired
    lateinit var publisher: ItPublisher

    @Autowired
    lateinit var taskPort: TaskAssignmentPort

    @Autowired
    lateinit var dataSource: DataSource

    @Autowired
    lateinit var queryService: DecisionQueryService

    @Autowired
    lateinit var correctionService: ManualCorrectionService

    // ---------------------------------------------------------------- 辅助

    /** 规则发布（person 分派器直配 usernames——安全网 ACTIVE 全保留） */
    private fun publishPersonRule(ruleKey: String) {
        val payload =
            RuleDraftPayload(
                name = "真实链规则",
                steps =
                    listOf(
                        DispatchStep(
                            dispatcher = "person",
                            config = buildJsonObject { put("usernames", "grid-a,grid-b") },
                        ),
                    ),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val draft = ruleService.create(ruleKey, payload, "t")
        ruleService.publish(draft.id, draft.versionNo, "t")
    }

    /** kx_flow_task 旁路直插（真实任务行——state=CREATED 候选空，rev=1） */
    private fun insertTask(
        id: Long,
        instanceId: String,
        assignee: String? = null,
    ) {
        dataSource.connection.use { conn ->
            conn
                .prepareStatement(
                    "INSERT INTO kx_flow_task (id, instance_id, activity_inst_id, business_key, node_key, assignee, " +
                        "candidate_users, candidate_groups, state, rev) VALUES (?, ?, 1, ?, 't1', ?, '[]'::jsonb, '[]'::jsonb, 'CREATED', 1)",
                ).use { ps ->
                    ps.setLong(1, id)
                    ps.setString(2, instanceId)
                    ps.setString(3, "BK-$id")
                    if (assignee == null) ps.setNull(4, Types.VARCHAR) else ps.setString(4, assignee)
                    ps.executeUpdate()
                }
        }
    }

    private fun query(
        sql: String,
        binder: (PreparedStatement) -> Unit = {},
    ): List<Map<String, Any?>> =
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                binder(ps)
                ps.executeQuery().use { rs ->
                    val meta = rs.metaData
                    buildList {
                        while (rs.next()) {
                            add((1..meta.columnCount).associate { i -> meta.getColumnName(i) to rs.getObject(i) })
                        }
                    }
                }
            }
        }

    private fun taskOf(id: Long): Map<String, Any?> = query("SELECT * FROM kx_flow_task WHERE id = ?") { it.setLong(1, id) }.single()

    private fun jsonListOf(
        id: Long,
        column: String,
    ): List<String> {
        val raw = (taskOf(id)[column] as PGobject).value.orEmpty()
        val elements = KJson.default.parseToJsonElement(raw).jsonArray
        return elements.map { it.jsonPrimitive.content }
    }

    private fun usersOf(id: Long): List<String> = jsonListOf(id, "candidate_users")

    private fun groupsOf(id: Long): List<String> = jsonListOf(id, "candidate_groups")

    private fun variableOf(
        instanceId: String,
        varKey: String,
    ): List<String> {
        val raw =
            query("SELECT var_value::text AS v FROM kx_flow_variable WHERE instance_id = ? AND var_key = ?") { ps ->
                ps.setString(1, instanceId)
                ps.setString(2, varKey)
            }.single()["v"] as String
        val elements = KJson.default.parseToJsonElement(raw).jsonArray
        return elements.map { it.jsonPrimitive.content }
    }

    private fun triggerOf(
        taskId: String?,
        instanceId: String,
        role: DispatchRole = DispatchRole.HANDLER,
        ruleKey: String = "wb-rule-1",
    ) = DispatchTrigger(
        triggerType = DispatchTriggerType.TASK_CREATED,
        defKey = "flow-def",
        instanceId = instanceId,
        taskId = taskId,
        nodeKey = "t1",
        role = role,
        initiator = ActorSnapshot(username = "alice"),
        ruleKeys = listOf(ruleKey),
    )

    // ---------------------------------------------------------------- 用例

    @Test
    fun `TASK_CREATED 全链写回四通道——候选组变量出箱`() {
        publishPersonRule("wb-rule-1")
        insertTask(101, "flow-inst-1")
        publisher.events.clear()

        val outcome = facade.resolve(triggerOf("101", "flow-inst-1", ruleKey = "wb-rule-1"))
        assertTrue(outcome.candidates.map { it.username }.containsAll(listOf("grid-a", "grid-b")))
        // ②候选 + 组维度（权威替换 + groupKey = 分派角色）
        assertEquals(listOf("grid-a", "grid-b"), usersOf(101))
        assertEquals(listOf("dispatch:handler"), groupsOf(101))
        assertEquals(2L, taskOf(101)["rev"])
        // ①流程变量（instance 作用域 + List<String> 形态）
        assertEquals(listOf("grid-a", "grid-b"), variableOf("flow-inst-1", "dispatch_handler_assignees"))
        // ③出箱：dispatch.completed（④CC 通道见 CC 用例）
        assertTrue(publisher.events.any { it.type == "dispatch.completed" && it.anchors["taskId"] == "101" })
        // 决策行写回快照（claimedSkip=false）
        val row = queryService.detail(outcome.decisionId!!)
        assertEquals(false, checkNotNull(row.writeBack).claimedSkip)
    }

    @Test
    fun `TASK_CLAIMED 守卫——已签收任务写回整体跳过`() {
        publishPersonRule("wb-rule-2")
        insertTask(102, "flow-inst-2", assignee = "alice") // 已签收（claimed = assignee 非空）
        publisher.events.clear()

        val outcome = facade.resolve(triggerOf("102", "flow-inst-2", ruleKey = "wb-rule-2"))
        assertTrue(outcome.writeBack?.claimedSkip == true)
        // 候选不被覆盖（TASK_CLAIMED——不自动改派）
        assertTrue(usersOf(102).isEmpty())
        // 决策行注记（notes 进 input_snapshot_json——TASK_CLAIMED 守卫留痕）
        val claimedRow = queryService.detail(outcome.decisionId!!)
        assertTrue(
            claimedRow
                .inputSnapshot
                ?.jsonObject
                ?.get("notes")
                ?.jsonPrimitive
                ?.content
                ?.contains("TASK_CLAIMED") == true,
        )
    }

    @Test
    fun `写回失败不阻塞——任务缺位 WRITE_BACK_FAILED 注记管道正常返回`() {
        publishPersonRule("wb-rule-3")
        publisher.events.clear()

        // taskId 无对应 kx_flow_task 行——适配器 40414 → 管道 catch 收口（不重试不阻塞）
        val outcome = facade.resolve(triggerOf("999999", "flow-inst-3", ruleKey = "wb-rule-3"))
        assertTrue(outcome.candidates.isNotEmpty())
        val row = queryService.detail(outcome.decisionId!!)
        // 写回失败注记（notes 进 input_snapshot_json——不重试不阻塞留痕）
        assertTrue(
            row
                .inputSnapshot
                ?.jsonObject
                ?.get("notes")
                ?.jsonPrimitive
                ?.content
                ?.contains("WRITE_BACK_FAILED") == true,
        )
        val failedWriteBack = checkNotNull(row.writeBack)
        assertTrue(failedWriteBack.failures.contains("TASK_CANDIDATE"))
        assertTrue(failedWriteBack.failures.contains("CANDIDATE_GROUP"))
        // 事件照发（③通道——completed 不因任务写回失败中止）
        assertTrue(publisher.events.any { it.type == "dispatch.completed" })
    }

    @Test
    fun `CC 角色仅事件不写任务`() {
        publishPersonRule("wb-rule-4")
        insertTask(103, "flow-inst-4")
        publisher.events.clear()

        val outcome = facade.resolve(triggerOf("103", "flow-inst-4", role = DispatchRole.CC, ruleKey = "wb-rule-4"))
        assertTrue(outcome.candidates.isNotEmpty())
        // 任务面零写回（候选空）+ ④出箱 dispatch.cc
        assertTrue(usersOf(103).isEmpty())
        assertTrue(publisher.events.none { it.type == "dispatch.completed" })
        assertTrue(publisher.events.any { it.type == "dispatch.cc" && it.anchors["taskId"] == "103" })
    }

    @Test
    fun `人工指派真实链——候选收口幂等静默 setAssignee 与 MANUAL_REASSIGN 决策行`() {
        insertTask(104, "flow-inst-5", assignee = "alice") // 已签收重派（交接班 / AI 建议改派例外通道）
        taskPort.addCandidateUser("104", "old-candidate")

        val decisionId =
            correctionService.assign(
                CorrectionCommand(
                    taskId = "104",
                    instanceId = "flow-inst-5",
                    defKey = "flow-def",
                    nodeKey = "t1",
                    businessKey = "BK-104",
                    targetUsername = "grid-b",
                    reason = "交接班重派",
                    actor = ActorSnapshot(username = "admin"),
                    parentDecisionId = null,
                    triggerType = DecisionTriggerType.MANUAL_REASSIGN,
                ),
            )
        // 真实链写回：旧候选收口（幂等静默）+ setAssignee
        assertEquals("grid-b", taskOf(104)["assignee"])
        assertTrue(usersOf(104).isEmpty())
        // 决策行：MANUAL_REASSIGN + applyMode MANUAL + ASSIGNEE 通道注记
        val row = queryService.detail(decisionId)
        assertEquals("MANUAL_REASSIGN", row.triggerType)
        assertEquals("MANUAL", row.applyMode)
        assertEquals(listOf("grid-b"), row.finalAssignees)
        assertEquals(listOf("ASSIGNEE"), checkNotNull(row.writeBack).plan)
    }

    @Test
    fun `直连原语守卫三态与变量面独立写`() {
        // setAssignee 缺位 → 抛（管道外直调面如实透出）；候选写回缺位任务 → 抛（真实链写回失败语义直接来源）
        assertTrue(runCatching { taskPort.setAssignee("999999", "u1") }.isFailure)
        assertTrue(runCatching { taskPort.addCandidatesIfUnclaimed("999999", listOf("u1"), null) }.isFailure)
        // 复核读：缺位 / 非法标识 = null
        assertNull(taskPort.getTask("999999"))
        assertNull(taskPort.getTask("task-abc"))
        // ①变量通道独立于任务行（instanceId 任意键面）
        taskPort.setVariables("flow-inst-6", mapOf("dispatch_handler_assignees" to listOf("grid-a")))
        assertEquals(listOf("grid-a"), variableOf("flow-inst-6", "dispatch_handler_assignees"))
        assertTrue(query("SELECT count(*) AS c FROM kx_flow_task WHERE id = 999999").single()["c"] == 0L)
    }
}
