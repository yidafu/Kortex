package dev.yidafu.kortex.runtime.formdata

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.flow.api.FlowViewResolutionApi
import dev.yidafu.kortex.flow.api.SubmitView
import dev.yidafu.kortex.flow.api.TaskViewRef
import dev.yidafu.kortex.intake.core.idempotency.IdempotencyPortImpl
import dev.yidafu.kortex.intake.domain.repository.IntakeIdempotencyRepository
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.BindingView
import dev.yidafu.kortex.runtime.api.DeptRef
import dev.yidafu.kortex.runtime.api.ExtensionApproverApi
import dev.yidafu.kortex.runtime.api.FlowExecutionApi
import dev.yidafu.kortex.runtime.api.FlowProgressView
import dev.yidafu.kortex.runtime.api.FormDataReadContext
import dev.yidafu.kortex.runtime.api.FormDataReadHandler
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.PublishConfigView
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.SlaDocumentProjection
import dev.yidafu.kortex.runtime.api.SlaProjectionPort
import dev.yidafu.kortex.runtime.api.SnapshotBlockView
import dev.yidafu.kortex.runtime.api.SnapshotFieldView
import dev.yidafu.kortex.runtime.api.SubmitFields
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.WoTypeApi
import dev.yidafu.kortex.runtime.api.WorkOrderApprovalPort
import dev.yidafu.kortex.runtime.formdata.RuntimeFormdataIT.FakeDispatchPort
import dev.yidafu.kortex.runtime.formdata.RuntimeFormdataIT.FakeOrgPort
import dev.yidafu.kortex.runtime.formdata.RuntimeFormdataIT.FakeSnapshotApi
import dev.yidafu.kortex.runtime.formdata.RuntimeFormdataIT.RecordingOutbox
import dev.yidafu.kortex.runtime.formdata.RuntimeFormdataIT.RecordingSlaClock
import dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitCommand
import dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitService
import dev.yidafu.kortex.runtime.formdata.core.extension.ExtensionService
import dev.yidafu.kortex.runtime.formdata.core.query.DataQueryService
import dev.yidafu.kortex.runtime.formdata.core.query.DeadlineMarkComposer
import dev.yidafu.kortex.runtime.formdata.core.query.DeadlineMarkEnricher
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentDetailAggregator
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentListQuery
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentListService
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentQueryService
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentSummaryService
import dev.yidafu.kortex.runtime.formdata.core.query.DraftService
import dev.yidafu.kortex.runtime.formdata.core.query.DraftUpsertCommand
import dev.yidafu.kortex.runtime.formdata.core.query.RenderDataSegmentBuilder
import dev.yidafu.kortex.runtime.formdata.core.query.WorkOrderVisibilityService
import dev.yidafu.kortex.runtime.formdata.core.takeover.WriteTakeoverDispatcher
import dev.yidafu.kortex.runtime.formdata.core.validation.RuntimeValidationConfiguration
import dev.yidafu.kortex.runtime.formdata.core.workorder.GateService
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommand
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService
import dev.yidafu.kortex.runtime.formdata.domain.repository.ExtensionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.FormDataVersionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WoGateRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderDraftRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderPoolRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderTransitionRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderHandleRecordTable
import dev.yidafu.kortex.runtime.formdata.infra.gateway.DataQueryGateway
import dev.yidafu.kortex.runtime.formdata.infra.gateway.DynamicTableGateway
import dev.yidafu.kortex.runtime.formdata.infra.gateway.FormDataChangeRecorder
import dev.yidafu.kortex.runtime.formdata.infra.gateway.GatewayBusinessDataWritePort
import dev.yidafu.kortex.runtime.formdata.infra.gateway.TableGroupSchemaLoader
import dev.yidafu.kortex.runtime.formdata.infra.port.DocumentRelAdapter
import dev.yidafu.kortex.runtime.formdata.web.FormDataController
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import java.time.OffsetDateTime
import javax.sql.DataSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.postgresql.ds.PGSimpleDataSource
import org.slf4j.LoggerFactory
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
 * WB1/WB2/WB3 读面全链 IT（工单工作台读面核心设计 §5-1 三行测试要点逐条）：真 PG（Testcontainers）
 * 执行 V2/V3/V4/V15 迁移真身 + 业务动态表建表；WB4 数据查询面独立 IT（DataQueryIT——V8 op_log +
 * pg_class 熔断注入场景分离，避免本类场景互扰）。
 */
@SpringBootTest(classes = [WorkbenchReadIT.Cfg::class])
class WorkbenchReadIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        init {
            pg.start()
        }

        private val NOW: OffsetDateTime = OffsetDateTime.parse("2026-01-10T10:00:00+00:00")
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        DocumentSubmitService::class,
        WorkOrderCommandService::class,
        GateService::class,
        WoGateRepository::class,
        DocumentQueryService::class,
        WorkOrderVisibilityService::class,
        ExtensionService::class,
        WriteTakeoverDispatcher::class,
        GatewayBusinessDataWritePort::class,
        TableGroupSchemaLoader::class,
        DynamicTableGateway::class,
        FormDataChangeRecorder::class,
        WorkOrderRepository::class,
        WorkOrderTransitionRepository::class,
        WorkOrderPoolRepository::class,
        ExtensionRepository::class,
        FormDataVersionRepository::class,
        WorkOrderDraftRepository::class,
        DraftService::class,
        DocumentListService::class,
        DocumentSummaryService::class,
        DataQueryService::class,
        DataQueryGateway::class,
        FormDataController::class,
        DocumentRelAdapter::class,
        DocumentDetailAggregator::class,
        RenderDataSegmentBuilder::class,
        DeadlineMarkEnricher::class,
        IdempotencyPortImpl::class,
        IntakeIdempotencyRepository::class,
        BoundScriptEvaluator::class,
        ScriptFunctionRegistry::class,
        WbValidationConfigBean::class,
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
        fun outbox(): RecordingOutbox = RecordingOutbox()

        @Bean
        fun auditRecorder(): AuditRecorder = NoOpAuditRecorder

        @Bean
        fun snapshots(ds: DataSource): FakeSnapshotApi =
            FakeSnapshotApi { businessKey ->
                ds.connection.use { conn ->
                    conn.createStatement().use { stmt ->
                        stmt.executeQuery("SELECT form_key FROM kx_work_order WHERE business_key = '$businessKey'").use { rs ->
                            if (rs.next()) rs.getString(1) else null
                        }
                    }
                }
            }

        @Bean
        fun woTypeApi(): WoTypeApi =
            object : WoTypeApi {
                override fun getPrefixByForm(formKey: String): String? = "IT"
            }

        @Bean
        fun orgPort(): FakeOrgPort = FakeOrgPort()

        @Bean
        fun slaClock(): RecordingSlaClock = RecordingSlaClock()

        @Bean
        fun slaProjection(): FakeSlaProjection = FakeSlaProjection()

        @Bean
        fun flowApi(): FakeFlowApi = FakeFlowApi()

        @Bean
        fun flowViewResolutionApi(): FakeFlowViewApi = FakeFlowViewApi()

        @Bean
        fun orgQueryApi(): FakeOrgQueryApi = FakeOrgQueryApi()

        @Bean
        fun extensionApprover(): ExtensionApproverApi =
            object : ExtensionApproverApi {
                override fun resolveApprovers(
                    businessKey: String,
                    dispatchRuleKey: String?,
                ): List<String> = listOf("boss")
            }

        @Bean
        fun dispatchPort(): FakeDispatchPort = FakeDispatchPort()

        @Bean
        fun approvalPort(): WorkOrderApprovalPort =
            object : WorkOrderApprovalPort {
                override fun start(request: dev.yidafu.kortex.runtime.api.GateStartApproval) = Unit

                override fun withdrawGate(
                    approvalInstanceId: String,
                    actor: String,
                ) = Unit
            }

        @Bean
        fun readHandler(): RecordingReadHandler = RecordingReadHandler()

        @Bean
        fun throwingReadHandler(): ThrowingReadHandler = ThrowingReadHandler()

        @Bean
        fun schemaBoot(ds: DataSource): WbSchemaBoot = WbSchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = V2/V3/V4/V15 迁移真身 + 业务动态表（主表 wo_it_record + 子表 wo_it_item） */
    class WbSchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val migrations =
                listOf(
                    "V2__design_modeling_form.sql",
                    "V3__platform_core.sql",
                    "V4__runtime_work_order.sql",
                    "V15__runtime_wo_draft.sql",
                    "V24__runtime_wo_gate.sql",
                    "V28__runtime_wo_handle_record.sql",
                    "V31__runtime_work_order_dispatch_pin.sql",
                ).joinToString("\n") {
                    WbSchemaBoot::class.java.classLoader
                        .getResource(it)!!
                        .readText()
                }
            exec(migrations)
            exec(
                """
                CREATE TABLE wo_it_record (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    business_key VARCHAR(64) NOT NULL,
                    amount NUMERIC(12, 2),
                    note VARCHAR(256),
                    region VARCHAR(64),
                    region_len INT,
                    qty INT,
                    total INT
                );
                CREATE TABLE wo_it_item (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    business_key VARCHAR(64) NOT NULL,
                    row_no INT,
                    qty INT,
                    memo VARCHAR(64)
                );
                CREATE TABLE wo_ghost_table (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    business_key VARCHAR(64) NOT NULL
                );
                """.trimIndent(),
            )
        }

        private fun exec(sql: String) {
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
                conn.createStatement().use { stmt -> statements.forEach { stmt.execute(it) } }
            }
        }
    }

    class FakeSlaProjection : SlaProjectionPort {
        var breached: Set<String> = emptySet()
        var projections: Map<String, SlaDocumentProjection> = emptyMap()
        var fail: Boolean = false

        override fun businessKeysByFilter(filter: String): Set<String> {
            if (fail) error("sla projection down")
            return if (filter == "BREACHED") breached else emptySet()
        }

        override fun projectionsOf(businessKeys: Collection<String>): Map<String, SlaDocumentProjection> {
            if (fail) error("sla projection down")
            return businessKeys.filterNotNull().filter { it in projections }.associateWith { projections.getValue(it) }
        }

        private fun Collection<String>.filterNotNull(): Collection<String> = this
    }

    class FakeFlowApi : FlowExecutionApi {
        var progress: FlowProgressView? = null
        var fail: Boolean = false

        override fun resolveProgress(businessKey: String): FlowProgressView? {
            if (fail) error("flow down")
            return progress
        }
    }

    /** R15-6 节点视图解析 fake（三级降级链在流程域自测；此处供渲染包裁剪接线断言） */
    class FakeFlowViewApi : FlowViewResolutionApi {
        var next: SubmitView? = null
        val refs = mutableListOf<TaskViewRef>()

        override fun resolve(
            businessKey: String,
            nodeKey: String,
            assignee: String?,
        ): SubmitView? = next.also { refs += TaskViewRef(businessKey, nodeKey = nodeKey, assignee = assignee) }

        override fun resolve(ref: TaskViewRef): SubmitView? = next.also { refs += ref }
    }

    class FakeOrgQueryApi : dev.yidafu.kortex.workforce.api.OrgQueryApi {
        var subtrees: Map<String, List<String>> = emptyMap()

        private fun view(code: String) =
            dev.yidafu.kortex.workforce.api.OrgUnitView(
                orgId = code.hashCode().toLong(),
                orgKey = code,
                name = code,
                orgType = dev.yidafu.kortex.workforce.api.OrgType.DEPT,
                parentId = null,
                path = "/$code",
                status = dev.yidafu.kortex.workforce.api.OrgStatus.ENABLED,
            )

        override fun getOrg(orgId: Long) = null

        override fun getOrgByKey(orgKey: String) = null

        override fun listChildren(
            parentId: Long?,
            includeDisabled: Boolean,
        ) = emptyList<dev.yidafu.kortex.workforce.api.OrgUnitView>()

        var fail: Boolean = false

        override fun listSubtree(
            orgKey: String,
            includeDisabled: Boolean,
        ): List<dev.yidafu.kortex.workforce.api.OrgUnitView> {
            check(!fail) { "org subtree down" }
            return subtrees[orgKey].orEmpty().map { view(it) }
        }

        override fun resolveCompany(orgId: Long) = null

        override fun listCrewMembers(crewOrgId: Long) = emptyList<dev.yidafu.kortex.workforce.api.PersonSummaryView>()

        override fun listOrgMembers(orgId: Long) = emptyList<dev.yidafu.kortex.workforce.api.PersonSummaryView>()

        override fun listOrgMembersByOrgIds(orgIds: Collection<Long>) = emptyList<dev.yidafu.kortex.workforce.api.PersonSummaryView>()

        override fun listByCrewTree(
            treeKey: String,
            includeDisabled: Boolean,
        ) = emptyList<dev.yidafu.kortex.workforce.api.OrgUnitView>()
    }

    class RecordingReadHandler : FormDataReadHandler {
        override val readKey: String = "it.read"

        /** 触达计数（列表面不接管负例——列表路径零触达对照详情 E3 臂） */
        var invocations = 0
            private set

        override fun read(ctx: FormDataReadContext): JsonObject {
            invocations += 1
            // 只读 Port 双原语走通（readTree + queryRows——读接管 handler 唯一数据通道）
            val tree = ctx.data.readTree(ctx.businessKey)
            val rows = ctx.data.queryRows("wo_it_record")
            return buildJsonObject {
                put("echo", "carrier-R")
                put("treeKeys", tree.size)
                put("rowCount", rows.size)
            }
        }
    }

    class ThrowingReadHandler : FormDataReadHandler {
        override val readKey: String = "it.read-throw"

        override fun read(ctx: FormDataReadContext): JsonObject = error("handler exploded")
    }

    class WbValidationConfigBean : RuntimeValidationConfiguration()

    class RecordingOutbox : OutboxPublisher {
        val events = mutableListOf<KEvent>()

        override fun publish(event: KEvent) {
            events += event
        }
    }

    // ------------------------------------------------------------ 装配

    @Autowired private lateinit var submitService: DocumentSubmitService

    @Autowired private lateinit var queryService: DocumentQueryService

    @Autowired private lateinit var visibilityService: WorkOrderVisibilityService

    @Autowired private lateinit var listService: DocumentListService

    @Autowired private lateinit var summaryService: DocumentSummaryService

    @Autowired private lateinit var relAdapter: dev.yidafu.kortex.runtime.formdata.infra.port.DocumentRelAdapter

    @Autowired private lateinit var aggregator: DocumentDetailAggregator

    @Autowired private lateinit var gateService: dev.yidafu.kortex.runtime.formdata.core.workorder.GateService

    @Autowired private lateinit var draftService: DraftService

    @Autowired private lateinit var orderRepo: WorkOrderRepository

    @Autowired private lateinit var commandService: WorkOrderCommandService

    @Autowired private lateinit var transitionRepo: WorkOrderTransitionRepository

    @Autowired private lateinit var enricher: dev.yidafu.kortex.runtime.formdata.core.query.DeadlineMarkEnricher

    @Autowired private lateinit var extensionRepo: ExtensionRepository

    @Autowired private lateinit var versionRepo: FormDataVersionRepository

    @Autowired private lateinit var orgPort: FakeOrgPort

    @Autowired private lateinit var slaProjection: FakeSlaProjection

    @Autowired private lateinit var flowApi: FakeFlowApi

    @Autowired private lateinit var flowViewApi: FakeFlowViewApi

    @Autowired private lateinit var orgQueryApi: FakeOrgQueryApi

    @Autowired private lateinit var snapshots: FakeSnapshotApi

    @Autowired private lateinit var poolRepo: WorkOrderPoolRepository

    @Autowired private lateinit var renderBuilder: RenderDataSegmentBuilder

    @Autowired private lateinit var formDataController: FormDataController

    @Autowired private lateinit var readHandler: RecordingReadHandler

    private fun <T> inTx(block: () -> T): T =
        org.jetbrains.exposed.v1.jdbc.transactions
            .transaction { block() }

    /** 用例隔离（共享容器单 PG——用例前清运行态表，防种子跨用例渗透） */
    @BeforeEach
    fun cleanTables() {
        execDdl(
            "TRUNCATE kx_work_order, kx_wo_transition, kx_wo_handle_record, kx_wo_extension, " +
                "kx_form_data_version, kx_wo_draft, wo_it_record, wo_it_item",
        )
        slaProjection.breached = emptySet()
        slaProjection.projections = emptyMap()
        slaProjection.fail = false
        flowApi.progress = null
        flowApi.fail = false
        orgQueryApi.fail = false
    }

    private fun execDdl(sql: String) {
        dataSource.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { stmt -> stmt.execute(sql) }
        }
    }

    private fun assertKortex(
        code: Int,
        block: () -> Unit,
    ) {
        val ex = assertThrows<KortexException>(block)
        assertEquals(code, ex.errorCode.code)
    }

    private fun seedOrg() {
        orgPort.depts = mapOf("alice" to DeptRef("D1", "一部"), "bob" to DeptRef("D1", "一部"))
        orgPort.superiors = mapOf("bob" to "boss")
        orgPort.pools = mapOf("bob" to listOf("pool-x"))
        orgPort.subtrees = mapOf("boss" to listOf("D1"))
        orgQueryApi.subtrees = mapOf("D1" to listOf("D1", "D1-1"))
        inTx {
            if (poolRepo.findByKey("pool-x") == null) {
                poolRepo.insert("pool-x", "X 池", "ORG", buildJsonObject { put("keys", "D1") }, "MANUAL", "boss", OffsetDateTime.now())
            }
            Unit
        }
    }

    private fun seedOrder(
        businessKey: String,
        status: String = "PROCESSING",
        startedBy: String = "alice",
        handlerActor: String? = null,
        poolKey: String? = null,
        woTypeCode: String = "030101",
        woTypeSubCode: String? = null,
        deptCode: String = "D1",
        deadlineAt: OffsetDateTime? = null,
        title: String? = null,
    ) = inTx {
        orderRepo.insert(
            businessKey = businessKey,
            formKey = "it-form",
            formVersion = 1,
            woTypeCode = woTypeCode,
            woTypeSubCode = woTypeSubCode,
            deptCode = deptCode,
            deptName = "一部",
            title = title,
            description = null,
            priority = "NORMAL",
            startedBy = startedBy,
            startedByName = null,
            sourceChannel = "APP",
            sourceSystem = null,
            deadlineAt = deadlineAt,
            longitude = null,
            latitude = null,
            status = status,
            actor = startedBy,
            now = NOW,
        )
        if (handlerActor != null || poolKey != null) {
            orderRepo.casTransition(
                businessKey = businessKey,
                expectedStatus = status,
                expectedVersionNo = 0,
                toStatus = status,
                actor = startedBy,
                now = NOW,
                holder =
                    dev.yidafu.kortex.runtime.formdata.domain.repository.HolderUpdate(
                        handlerActor = handlerActor,
                        handlerName = null,
                        poolKey = poolKey,
                        poolName = null,
                    ),
            )
        }
        Unit
    }

    private fun list(
        actor: String = "alice",
        scope: String = "MINE",
        woTypeCode: String? = null,
        woTypeSubCode: String? = null,
        deptCode: String? = null,
        docStatus: String? = null,
        deadlineFilter: String? = null,
        keyword: String? = null,
        startedByMine: Boolean = false,
        handlerActor: String? = null,
        poolKey: String? = null,
        sort: String? = null,
        page: Int = 1,
        size: Int = 50,
    ): DocumentListService.ListPage =
        listService.list(
            DocumentListQuery(
                scope = scope,
                actor = actor,
                handlerActor = handlerActor,
                poolKey = poolKey,
                woTypeCode = woTypeCode,
                woTypeSubCode = woTypeSubCode,
                deptCode = deptCode,
                docStatus = docStatus,
                deadlineFilter = deadlineFilter,
                startedByMine = startedByMine,
                keyword = keyword,
                sort = sort,
                page = page,
                size = size,
                now = NOW,
            ),
        )

    private fun keysOf(page: DocumentListService.ListPage): List<String> = page.rows.map { it.businessKey }

    // ------------------------------------------------------------ WB1：列表

    @Test
    fun `WB1 双列形态路由三态——一级前缀闭区间、二级等值、三级 subCode 等值`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("BK-T1", woTypeCode = "030100", woTypeSubCode = "030102", status = "CLOSED")
        seedOrder("BK-T2", woTypeCode = "030200", woTypeSubCode = "030201", status = "CLOSED")
        seedOrder("BK-T3", woTypeCode = "030100", woTypeSubCode = "030103", status = "CLOSED")
        // 一级（030000）→ 前缀闭区间 [030000, 030999]：全命中
        assertEquals(setOf("BK-T1", "BK-T2", "BK-T3"), keysOf(list(woTypeCode = "030000")).toSet())
        // 二级（030100）→ wo_type_code 等值
        assertEquals(setOf("BK-T1", "BK-T3"), keysOf(list(woTypeCode = "030100")).toSet())
        // 三级（subCode 携带时优先）→ wo_type_sub_code 等值
        assertEquals(listOf("BK-T1"), keysOf(list(woTypeCode = "030100", woTypeSubCode = "030102")))
        assertEquals(listOf("BK-T1"), keysOf(list(woTypeSubCode = "030102")))
    }

    @Test
    fun `WB1 索引下推断言——EXPLAIN wo_type 等值、dept IN、deadline 窗口走索引`() {
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute("SET enable_seqscan = OFF")

                fun explain(sql: String): String =
                    stmt.executeQuery(sql).use { rs ->
                        buildString {
                            while (rs.next()) appendLine(rs.getString(1))
                        }
                    }
                val type = explain("EXPLAIN SELECT id FROM kx_work_order WHERE wo_type_code = '030100'")
                assertTrue(type.contains("idx_wo_type_code"), type)
                val dept = explain("EXPLAIN SELECT id FROM kx_work_order WHERE dept_code IN ('D1', 'D2')")
                assertTrue(dept.contains("idx_wo_dept_code"), dept)
                val deadline =
                    explain(
                        "EXPLAIN SELECT id FROM kx_work_order WHERE deadline_at >= '2026-01-10T10:00:00+00' AND deadline_at < '2026-01-11T10:00:00+00'",
                    )
                assertTrue(deadline.contains("idx_wo_deadline_at"), deadline)
            }
        }
    }

    @Test
    fun `WB1 deadlineFilter 三档——UPCOMING 含等端、OVERDUE 主表直判、BREACHED 投影交集与缺位降级`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("BK-U1", deadlineAt = NOW, handlerActor = "alice") // 等端 → UPCOMING
        seedOrder("BK-U2", deadlineAt = NOW.plusHours(2), handlerActor = "alice")
        seedOrder("BK-U3", deadlineAt = NOW.minusHours(1), handlerActor = "alice") // 超期
        seedOrder("BK-U4", deadlineAt = NOW.plusHours(30), handlerActor = "alice") // 窗外
        // UPCOMING = [now, now+24h) 含等端
        assertEquals(setOf("BK-U1", "BK-U2"), keysOf(list(deadlineFilter = "UPCOMING")).toSet())
        // OVERDUE 主表直判
        assertEquals(setOf("BK-U3"), keysOf(list(deadlineFilter = "OVERDUE")).toSet())
        // BREACHED 投影交集（端口在场：只有 BK-U1 升级越限）
        slaProjection.breached = setOf("BK-U1")
        assertEquals(setOf("BK-U1"), keysOf(list(deadlineFilter = "BREACHED")).toSet())
        // BREACHED 投影空集 → 短路空页
        slaProjection.breached = emptySet()
        assertEquals(0, list(deadlineFilter = "BREACHED").total)
        // BREACHED 端口异常 → 降级空页（runCatching 语义）
        slaProjection.fail = true
        assertEquals(0, list(deadlineFilter = "BREACHED").total)
        slaProjection.fail = false
        // 行富化：端口在场 → 投影标记采信（BK-U3 投影 OVERDUE）
        slaProjection.projections = mapOf("BK-U3" to SlaDocumentProjection(mark = "OVERDUE", escalated = true))
        val enriched = list(deadlineFilter = "OVERDUE")
        assertEquals(DeadlineMarkComposer.OVERDUE, enriched.marks.marks["BK-U3"])
        assertTrue("BK-U3" in enriched.marks.escalatedKeys)
        // 缺位降级（手工构造无端口实例）：退化为 OVERDUE 主表直判 + slaDegraded
        val degradedList =
            DocumentListService(orderRepo, visibilityService, DeadlineMarkEnricher(extensionRepo, null))
        val degraded =
            inTx {
                degradedList.list(
                    DocumentListQuery(scope = "MINE", actor = "alice", deadlineFilter = "OVERDUE", now = NOW),
                )
            }
        assertEquals(DeadlineMarkComposer.OVERDUE, degraded.marks.marks["BK-U3"])
        assertTrue(degraded.marks.degraded)
    }

    @Test
    fun `WB1 summaries——超限 42201 FieldError、空入参直返、EXTENSION_PENDING 优先级`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("BK-S1", deadlineAt = NOW.minusHours(2), handlerActor = "alice")
        seedOrder("BK-S2", deadlineAt = NOW.plusHours(5), handlerActor = "alice")
        // 在途 PENDING 延期（优先级最高臂）
        inTx {
            extensionRepo.insert(
                businessKey = "BK-S1",
                applicant = "alice",
                origDeadlineAt = NOW.minusHours(2),
                requestedDeadlineAt = NOW.plusHours(48),
                reason = "抢修延期",
                dispatchRuleKey = null,
                approverSource = "RULE",
                resolvedApprovers =
                    buildJsonObject {
                        put(
                            "approvers",
                            kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("boss"))),
                        )
                    },
                actor = "alice",
                now = NOW,
            )
        }
        assertKortex(42201) { summaryService.summaries((1..51).map { "BK-X$it" }) }
        val ex = assertThrows<KortexException> { summaryService.summaries((1..51).map { "BK-X$it" }) }
        assertEquals("businessKeys", ex.issues?.firstOrNull()?.field)
        // 空入参恒空数组不查库
        assertTrue(inTx { summaryService.summaries(emptyList()) }.rows.isEmpty())
        // EXTENSION_PENDING 优先于投影 OVERDUE
        slaProjection.projections = mapOf("BK-S1" to SlaDocumentProjection(mark = "OVERDUE"))
        val result = inTx { summaryService.summaries(listOf("BK-S1", "BK-S2", "BK-GHOST")) }
        assertEquals(DeadlineMarkComposer.EXTENSION_PENDING, result.marks.marks["BK-S1"])
        assertEquals(DeadlineMarkComposer.NONE, result.marks.marks["BK-S2"])
        assertFalse2(result.marks.degraded)
        assertEquals(setOf("BK-S1", "BK-S2"), result.rows.map { it.businessKey }.toSet()) // 不在册键不出结果集
    }

    @Test
    fun `WB1 slaKey 批量富化（C9 接通）与 DocumentRelAdapter rel 反查`() {
        seedOrg()
        snapshots.defaultConfig = PublishConfigView(slaKey = "sla-it")
        snapshots.register("it-form")
        seedOrder("BK-SL1", deadlineAt = NOW.plusHours(3), handlerActor = "alice")
        seedOrder("BK-SL2", deadlineAt = NOW.plusHours(4), handlerActor = "alice")
        // 快照批读 → publishConfig.slaKey 投影列；单据缺席键不入富化集
        val result = inTx { summaryService.summaries(listOf("BK-SL1", "BK-SL2")) }
        assertEquals("sla-it", result.slaKeys["BK-SL1"])
        assertEquals("sla-it", result.slaKeys["BK-SL2"])

        // slaKey 空（缺省发布配置）= 不入富化集（wire 恒 null 语义）
        snapshots.defaultConfig = PublishConfigView()
        snapshots.register("it-form")
        val noSla = inTx { summaryService.summaries(listOf("BK-SL1")) }
        assertTrue(noSla.slaKeys.isEmpty())

        // rel 反查（§12.2 链接——design 侧快照桥的反查锚）：在册单映射 + 幽灵键 null + 批量缺键不入
        val rel = inTx { relAdapter.relOf("BK-SL1") }
        assertEquals("it-form", rel?.formKey)
        assertEquals(1, rel?.formVersion) // seedOrder 走 v1
        assertNull(inTx { relAdapter.relOf("BK-GHOST-REL") })
        val rels = inTx { relAdapter.relsOf(listOf("BK-SL1", "BK-SL2", "BK-GHOST-REL")) }
        assertEquals(setOf("BK-SL1", "BK-SL2"), rels.keys)

        // 端口缺位（直构 null）：slaKeys 空映射不造值——slaDegraded 语义归投影标记臂
        val orphanSummaries = DocumentSummaryService(orderRepo, enricher, null)
        val orphanResult = inTx { orphanSummaries.summaries(listOf("BK-SL1")) }
        assertEquals(1, orphanResult.rows.size)
        assertTrue(orphanResult.slaKeys.isEmpty())

        // 端口故障（直构抛出）：runCatching 降级空映射不造值
        val brokenApi =
            object : FormSnapshotApi {
                override fun publishedSnapshot(formKey: String): PublishedSnapshot = error("测试故障注入")

                override fun snapshotOf(businessKey: String): PublishedSnapshot = error("测试故障注入")

                override fun snapshotsOf(businessKeys: Collection<String>): Map<String, PublishedSnapshot> = error("测试故障注入")
            }
        val brokenSummaries = DocumentSummaryService(orderRepo, enricher, brokenApi)
        val brokenResult = inTx { brokenSummaries.summaries(listOf("BK-SL1")) }
        assertEquals(1, brokenResult.rows.size)
        assertTrue(brokenResult.slaKeys.isEmpty())
    }

    private fun assertFalse2(b: Boolean) =
        org.junit.jupiter.api.Assertions
            .assertFalse(b)

    @Test
    fun `WB1 keyword 等值与前缀两路 + docStatus 单值直查`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("IT-KW-0001", title = "水表抢修工单", status = "CLOSED")
        seedOrder("IT-KW-0002", title = "管网巡检工单", status = "CLOSED")
        // 等值：business_key 全码
        assertEquals(listOf("IT-KW-0001"), keysOf(list(keyword = "IT-KW-0001")))
        // 前缀：title 左前缀
        assertEquals(listOf("IT-KW-0001"), keysOf(list(keyword = "水表")))
        // 中缀不建（仅前缀/等值两路）
        assertTrue(keysOf(list(keyword = "表抢")).isEmpty())
        // docStatus 单值直查
        assertEquals(setOf("IT-KW-0001", "IT-KW-0002"), keysOf(list(docStatus = "CLOSED")).toSet())
        assertTrue(keysOf(list(docStatus = "PROCESSING")).isEmpty())
    }

    @Test
    fun `WB1 scope 可见域——MINE 双臂、POOL 池集、DEPT 主管子树、越域 40302、词表非法 42201`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("BK-V1", startedBy = "alice", status = "CLOSED")
        seedOrder("BK-V2", startedBy = "bob", handlerActor = "alice", deptCode = "D2", status = "CLOSED")
        seedOrder("BK-V3", startedBy = "bob", poolKey = "pool-x", deptCode = "D2", status = "CLOSED")
        seedOrder("BK-V4", startedBy = "bob", deptCode = "D1", status = "CLOSED")
        // MINE = 发起人 ∪ 处理人
        assertEquals(setOf("BK-V1", "BK-V2"), keysOf(list(actor = "alice")).toSet())
        // POOL = 池成员
        assertEquals(setOf("BK-V3"), keysOf(list(actor = "bob", scope = "POOL")).toSet())
        // DEPT = 主管子树（boss 子树 D1）
        assertEquals(setOf("BK-V1", "BK-V4"), keysOf(list(actor = "boss", scope = "DEPT")).toSet())
        // 非主管越域 40302（alice 无子树）
        assertKortex(40302) { list(actor = "alice", scope = "DEPT") }
        // 词表非法 42201
        assertKortex(42201) { list(scope = "ALL") }
        assertKortex(42201) { list(sort = "WO_TYPE") }
        assertKortex(42201) { list(deadlineFilter = "PAST") }
    }

    @Test
    fun `WB1 scope=HANDLED——人员办理台账：转出后原处理人仍可查、未经手不可见、迁移日志同事务双写`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("BK-H1", status = "PENDING_DISPATCH", startedBy = "alice")
        // boss 派单 → bob 转派 carol（bob 经手后不再是当前处理人）
        commandService.execute(
            WorkOrderCommand("BK-H1", WoAction.DISPATCH, ActorInfo("boss"), targetHandlerActor = "bob"),
        )
        commandService.execute(
            WorkOrderCommand("BK-H1", WoAction.TRANSFER, ActorInfo("bob"), reason = "转派", targetHandlerActor = "carol"),
        )
        assertEquals("carol", inTx { orderRepo.requireByBusinessKey("BK-H1") }.handlerActor)
        // 原处理人 bob 经手历史可见（MINE 已不可见——当前处理人 = carol）
        assertEquals(setOf("BK-H1"), keysOf(list(actor = "bob", scope = "HANDLED")).toSet())
        assertTrue(keysOf(list(actor = "bob")).isEmpty())
        // 派单动作同样计入 boss 的经手历史；未动作的申请人 / 目标处理人不可见
        assertEquals(setOf("BK-H1"), keysOf(list(actor = "boss", scope = "HANDLED")).toSet())
        assertTrue(keysOf(list(actor = "alice", scope = "HANDLED")).isEmpty())
        assertTrue(keysOf(list(actor = "carol", scope = "HANDLED")).isEmpty())
        // 台账行数与迁移日志一致（DISPATCH + TRANSFER；同事务双写、event_id 同锚）
        assertEquals(2L, inTx { WorkOrderHandleRecordTable.selectAll().count() })
        assertEquals(2L, inTx { transitionRepo.pageByBusinessKey("BK-H1", 1, 50).second })
        // 非迁移动作（优先级调整）同样落台账但不占迁移 seq
        commandService.changePriority("BK-H1", "HIGH", ActorInfo("boss"))
        assertEquals(3L, inTx { WorkOrderHandleRecordTable.selectAll().count() })
        assertEquals(2L, inTx { transitionRepo.pageByBusinessKey("BK-H1", 1, 50).second })
    }

    @Test
    fun `WB1 分页钳制与排序——page 越界归一、size 钳 200、DEADLINE NULLS LAST 沉底`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("BK-P1", deadlineAt = NOW.plusHours(1), status = "CLOSED")
        seedOrder("BK-P2", deadlineAt = null, status = "CLOSED")
        seedOrder("BK-P3", deadlineAt = NOW.plusHours(2), status = "CLOSED")
        // DEADLINE 序：临期最近在前，无截止单据沉底（NULLS LAST）
        assertEquals(listOf("BK-P1", "BK-P3", "BK-P2"), keysOf(list(sort = "DEADLINE")))
        // page 越界钳 1（page 0 → 首页）；size 钳 1..200（不抛）
        assertEquals(3, list(page = 0).total)
        assertTrue(list(size = 300).rows.size <= 200)
    }

    // ------------------------------------------------------------ WB2：详情聚合 + 版本快照

    @Test
    fun `WB2 E3 读接管三路——声明透传、未声明 BFS、未备案 40959、handler 异常透出不回落`() {
        seedOrg()
        snapshots.register("it-form")
        val created =
            inTx {
                submitService.create(
                    DocumentSubmitCommand(
                        formKey = "it-form",
                        payload = SubmitPackage(SubmitFields(main = buildJsonObject { put("note", "树读值") })),
                        title = "IT 单",
                        description = null,
                        priority = null,
                        sourceChannel = "APP",
                        sourceSystem = null,
                        deadlineAt = null,
                        longitude = null,
                        latitude = null,
                        coordSystem = null,
                        actor = ActorInfo("alice"),
                        idemKey = null,
                        businessKey = "BK-E3-1",
                    ),
                )
            }
        val bk = created.businessKey
        // 未声明 → readTree BFS 默认组装（主表行字段回读）
        assertEquals("树读值", treeString(inTx { queryService.readTreeOf(orderRepo.requireByBusinessKey(bk), "alice") }, "note"))
        // 声明 dataReadKey（已备案）→ handler DataNode 透传
        snapshots.register("it-form", config = PublishConfigView(dataReadKey = "it.read"))
        assertEquals("carrier-R", treeString(inTx { queryService.readTreeOf(orderRepo.requireByBusinessKey(bk), "alice") }, "echo"))
        // 声明未备案键 → 40959 透出不回落
        snapshots.register("it-form", config = PublishConfigView(dataReadKey = "ghost.key"))
        assertKortex(40959) { inTx { queryService.readTreeOf(orderRepo.requireByBusinessKey(bk), "alice") } }
        // handler 异常原样透出不回落
        snapshots.register("it-form", config = PublishConfigView(dataReadKey = "it.read-throw"))
        val ex = assertThrows<IllegalStateException> { inTx { queryService.readTreeOf(orderRepo.requireByBusinessKey(bk), "alice") } }
        assertEquals("handler exploded", ex.message)
        snapshots.register("it-form")
    }

    @Test
    fun `WB1 列表面不接管负例——dataReadKey 声明只作用详情（读 handler 列表路径零触达）`() {
        seedOrg()
        snapshots.register("it-form")
        val created =
            inTx {
                submitService.create(
                    DocumentSubmitCommand(
                        formKey = "it-form",
                        payload = SubmitPackage(SubmitFields(main = buildJsonObject { put("note", "树读值") })),
                        title = "IT 单",
                        description = null,
                        priority = null,
                        sourceChannel = "APP",
                        sourceSystem = null,
                        deadlineAt = null,
                        longitude = null,
                        latitude = null,
                        coordSystem = null,
                        actor = ActorInfo("alice"),
                        idemKey = null,
                        businessKey = "BK-LIST-GATE",
                    ),
                )
            }
        val bk = created.businessKey // create 生成真单号（IT 前缀）——businessKey 形参为幂等种子
        snapshots.register("it-form", config = PublishConfigView(dataReadKey = "it.read"))
        // 列表面恒默认组装（主表投影行集——无 E3 入口）：声明在场读 handler 仍零触达（keyword 锚定本例行，免分页漂移）
        val before = readHandler.invocations
        assertTrue(list(keyword = bk).rows.any { it.businessKey == bk })
        assertEquals(before, readHandler.invocations)
        // 对照臂：详情面同声明走 E3（handler 触达透传 carrier-R）
        assertEquals(
            "carrier-R",
            treeString(inTx { queryService.readTreeOf(orderRepo.requireByBusinessKey(bk), "alice") }, "echo"),
        )
        assertEquals(before + 1, readHandler.invocations)
        snapshots.register("it-form")
    }

    @Test
    fun `WB2 详情防枚举——不存在单据 40490 与快照缺同码（order 首查臂）`() {
        assertKortex(40490) { inTx { aggregator.aggregate("BK-NO-SUCH-DETAIL", null, "alice") } }
    }

    @Test
    fun `WB2 transitions 端点级——不存在单据 40490 同码（读编排归位 core 后的端点级语义）`() {
        assertKortex(40490) { inTx { formDataController.listFormDataTransitions("alice", "BK-NO-SUCH-TRANSITIONS", 1, 20) } }
    }

    @Test
    fun `WB2 docVersion 快照读不走接管 + 快照不可变 + 版本链升序 + 40490 双语义 + 非整数 42201`() {
        seedOrg()
        snapshots.register("it-form")
        val v1Payload =
            inTx {
                submitService.create(
                    DocumentSubmitCommand(
                        formKey = "it-form",
                        payload = SubmitPackage(SubmitFields(main = buildJsonObject { put("note", "v1 原文") })),
                        title = "IT 单",
                        description = null,
                        priority = null,
                        sourceChannel = "APP",
                        sourceSystem = null,
                        deadlineAt = null,
                        longitude = null,
                        latitude = null,
                        coordSystem = null,
                        actor = ActorInfo("alice"),
                        idemKey = null,
                        businessKey = "BK-VS-1",
                    ),
                )
            }
        val bk = v1Payload.businessKey
        inTx {
            submitService.update(
                DocumentSubmitCommand(
                    formKey = "it-form",
                    payload = SubmitPackage(SubmitFields(main = buildJsonObject { put("note", "v2 改") })),
                    title = "IT 单",
                    description = null,
                    priority = null,
                    sourceChannel = "APP",
                    sourceSystem = null,
                    deadlineAt = null,
                    longitude = null,
                    latitude = null,
                    coordSystem = null,
                    actor = ActorInfo("alice"),
                    idemKey = null,
                    businessKey = bk,
                ),
            )
        }
        val v1First = inTx { versionRepo.findByBusinessKeyAndVersion(bk, 1)!!.payload.toString() }
        // 二次提交后再读旧快照——逐字节不变
        inTx {
            submitService.update(
                DocumentSubmitCommand(
                    formKey = "it-form",
                    payload = SubmitPackage(SubmitFields(main = buildJsonObject { put("note", "v3 改") })),
                    title = "IT 单",
                    description = null,
                    priority = null,
                    sourceChannel = "APP",
                    sourceSystem = null,
                    deadlineAt = null,
                    longitude = null,
                    latitude = null,
                    coordSystem = null,
                    actor = ActorInfo("alice"),
                    idemKey = null,
                    businessKey = bk,
                ),
            )
        }
        assertEquals(v1First, inTx { versionRepo.findByBusinessKeyAndVersion(bk, 1)!!.payload.toString() })
        // 版本链升序 + 未知单据空数组
        val versions = inTx { queryService.versions(bk) }
        assertEquals(listOf(1, 2, 3), versions.map { it.docVersion })
        assertTrue(inTx { queryService.versions("BK-NO-SUCH") }.isEmpty())
        // 40490 双语义：单据缺 / 快照缺同码
        assertKortex(40490) { inTx { queryService.versionSnapshot("BK-NO-SUCH", "1") } }
        assertKortex(40490) { inTx { queryService.versionSnapshot(bk, "99") } }
        // docVersion 非整数 42201
        assertKortex(42201) { inTx { queryService.versionSnapshot(bk, "abc") } }
    }

    @Test
    fun `WB2 聚合降级——formData 段 null 可渲染、renderPackage 独立、warn 日志在场`() {
        seedOrg()
        // 快照绑定指向缺失物理表 → 默认组装 SQL 失败 → formData null（runCatching 段 null）
        snapshots.register(
            "ghost-form",
            fields =
                listOf(
                    SnapshotFieldView("note", "备注", "string", "text-input"),
                    SnapshotFieldView("secret", "密文", "string", "text-input", sensitivityLevel = "HIGH"),
                ),
            bindings = listOf(BindingView("note", "wo_ghost_table", "note"), BindingView("secret", "wo_ghost_table", "secret")),
        )
        seedOrder("BK-DG-1")
        // form_key 指向 ghost-form——直接改主表行（seedOrder 走 it-form）
        inTx {
            dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.update({
                dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.businessKey eq "BK-DG-1"
            }) {
                it[dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.formKey] = "ghost-form"
            }
        }
        val logger = LoggerFactory.getLogger(DocumentDetailAggregator::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>()
        appender.start()
        logger.addAppender(appender)
        val agg = inTx { aggregator.aggregate("BK-DG-1", null, "alice") }
        logger.detachAppender(appender)
        assertNull(agg.formData)
        assertNotNull(agg.renderPackage) // 与 formData 解耦各自降级
        assertTrue(appender.list.any { it.level == Level.WARN && itFormattedMessage(it).contains("formData") })
    }

    private fun itFormattedMessage(event: ILoggingEvent): String = event.formattedMessage

    @Test
    fun `WB2 operations 三键——update 自持判定、extensionApply 两判据、extensionDecide 固化审批人含我`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("BK-OP-1", startedBy = "alice", handlerActor = "bob", deadlineAt = NOW.plusHours(4))
        // update：处置人 / 发起人可编辑（E8 缺位最小自持判定——收口挂账）
        assertTrue(inTx { aggregator.aggregate("BK-OP-1", null, "bob") }.operations.update)
        assertTrue(inTx { aggregator.aggregate("BK-OP-1", null, "alice") }.operations.update)
        val outsider = inTx { aggregator.aggregate("BK-OP-1", null, "mallory") }
        assertFalse2(outsider.operations.update)
        // extensionApply：有截止 ∧ 无 PENDING
        assertTrue(inTx { aggregator.aggregate("BK-OP-1", null, "alice") }.operations.extensionApply)
        // 在途 PENDING → apply false；固化审批人含我 → decide true
        inTx {
            extensionRepo.insert(
                businessKey = "BK-OP-1",
                applicant = "alice",
                origDeadlineAt = NOW.plusHours(4),
                requestedDeadlineAt = NOW.plusHours(48),
                reason = "延期",
                dispatchRuleKey = null,
                approverSource = "RULE",
                resolvedApprovers =
                    buildJsonObject {
                        put(
                            "approvers",
                            kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("boss"))),
                        )
                    },
                actor = "alice",
                now = NOW,
            )
        }
        val withPending = inTx { aggregator.aggregate("BK-OP-1", null, "alice") }
        assertFalse2(withPending.operations.extensionApply)
        assertFalse2(withPending.operations.extensionDecide) // 固化集 ["boss"] 不含申请人 alice
        assertTrue(withPending.deadline.pendingExtension != null)
        val bossView = inTx { aggregator.aggregate("BK-OP-1", null, "boss") }
        assertTrue(bossView.operations.extensionDecide) // resolved_approvers 含我
        // 无截止单据 → apply false
        seedOrder("BK-OP-2", startedBy = "alice")
        assertFalse2(inTx { aggregator.aggregate("BK-OP-2", null, "alice") }.operations.extensionApply)
        // 终态归零（WB5 操作批实证修正——CLOSED 无出边，update/apply 双键随终态归零，
        // 呈现面不得为终态单据亮操作位；WorkOrderStateMachine.isTerminal 单源）
        seedOrder("BK-OP-3", startedBy = "alice", handlerActor = "bob", deadlineAt = NOW.plusHours(4))
        inTx {
            dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.update({
                dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.businessKey eq "BK-OP-3"
            }) {
                it[dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.status] = "CLOSED"
            }
        }
        val closed = inTx { aggregator.aggregate("BK-OP-3", null, "bob") }
        assertFalse2(closed.operations.update)
        assertFalse2(closed.operations.extensionApply)
    }

    @Test
    fun `WB2 flow 段——端口在场出段、无实例段省略、缺位降级 null`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("BK-FL-1")
        flowApi.progress =
            FlowProgressView(
                instanceState = "RUNNING",
                defKey = "flow-80100",
                defName = "水力模型告警流程",
                activities =
                    listOf(
                        dev.yidafu.kortex.runtime.api
                            .FlowActivityView("审核", "COMPLETED", "boss"),
                    ),
            )
        val withFlow = inTx { aggregator.aggregate("BK-FL-1", null, "alice") }
        assertNotNull(withFlow.flow)
        assertEquals("RUNNING", withFlow.flow!!.instanceState)
        assertEquals(
            "审核",
            withFlow.flow.activities
                .single()
                .nodeName,
        )
        // 无实例 → 段省略
        flowApi.progress = null
        assertNull(inTx { aggregator.aggregate("BK-FL-1", null, "alice") }.flow)
        // 端口异常 → 降级 null 不阻断
        flowApi.fail = true
        assertNull(inTx { aggregator.aggregate("BK-FL-1", null, "alice") }.flow)
        flowApi.fail = false
        // 端口缺位（手工构造无 flow 端口实例）→ null；闸位面以空清单仓近似（aggregate 段降级 null 同口径）
        val bare =
            DocumentDetailAggregator(
                orderRepo,
                versionRepo,
                extensionRepo,
                snapshots,
                queryService,
                renderBuilder,
                gateService = gateService,
            )
        assertNull(inTx { bare.aggregate("BK-FL-1", null, "alice") }.flow)
    }

    @Test
    fun `WB2 renderPackage——HISTORY 可编辑集空与 deadline 剔除、掩码出口原值不下发、computed 服务端求值`() {
        seedOrg()
        snapshots.register(
            "render-form",
            fields =
                listOf(
                    SnapshotFieldView("note", "备注", "string", "text-input"),
                    SnapshotFieldView("secret", "密文", "string", "text-input", sensitivityLevel = "HIGH"),
                    SnapshotFieldView(
                        "total",
                        "合计",
                        "integer",
                        "number-input",
                        extJson =
                            buildJsonObject {
                                put("computeScript", "function evaluate(ctx){ return ctx.qty * 2 }")
                            },
                    ),
                    SnapshotFieldView("due", "截止", "datetime", "datetime-input", semanticRole = "deadline"),
                ),
            bindings =
                listOf(
                    BindingView("note", "wo_it_record", "note"),
                    BindingView("secret", "wo_it_record", "region"),
                    BindingView("total", "wo_it_record", "total"),
                    BindingView("due", "wo_it_record", "region_len"),
                ),
        )
        seedOrder("BK-RP-1", startedBy = "alice", handlerActor = "bob")
        inTx {
            dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.update({
                dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.businessKey eq "BK-RP-1"
            }) {
                it[dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.formKey] = "render-form"
            }
        }
        val tree =
            buildJsonObject {
                put("note", "原文")
                put("secret", "机密值")
                put("total", 1)
                put("due", "2026-01-11T00:00:00")
                put("qty", 21)
            }
        val order = inTx { orderRepo.requireByBusinessKey("BK-RP-1") }
        // EDIT（处置人）——全主字段可编辑；掩码不生效（处置人）
        val edit =
            inTx {
                renderBuilder.build(
                    snapshots.publishedSnapshot("render-form"),
                    order,
                    tree,
                    "bob",
                    RenderDataSegmentBuilder.ViewMode.EDIT,
                )
            }
        assertEquals(setOf("note", "secret", "total", "due"), edit.editablePaths.toSet())
        assertEquals("机密值", str(edit.main["secret"]))
        assertTrue(edit.maskPolicy.isEmpty())
        // computed 服务端权威求值（qty=21 → 42），字段级失败降级原值不阻断
        assertEquals("42", str(edit.computed["total"]))
        // EDIT（非处置人）——HIGH 敏感掩码出口 + 原值不下发 + maskPolicy 条目
        val masked =
            inTx {
                renderBuilder.build(
                    snapshots.publishedSnapshot("render-form"),
                    order,
                    tree,
                    "mallory",
                    RenderDataSegmentBuilder.ViewMode.EDIT,
                )
            }
        assertTrue(masked.editablePaths.isEmpty())
        assertEquals("******", str(masked.main["secret"]))
        assertEquals(1, masked.maskPolicy.size)
        assertEquals("secret", masked.maskPolicy.single().fieldPath)
        // HISTORY——可编辑集 ∅ + deadline 字段恒剔除（M05 §4）
        val history =
            inTx {
                renderBuilder.build(
                    snapshots.publishedSnapshot("render-form"),
                    order,
                    tree,
                    "bob",
                    RenderDataSegmentBuilder.ViewMode.HISTORY,
                )
            }
        assertTrue(history.editablePaths.isEmpty())
        assertNull(history.main["due"])
    }

    private fun str(el: kotlinx.serialization.json.JsonElement?): String = (el as? JsonPrimitive)?.content ?: el.toString()

    private fun treeString(
        tree: JsonObject,
        key: String,
    ): String = (tree[key] as? JsonPrimitive)?.content.orEmpty()

    // ------------------------------------------------------------ WB3：草稿

    @Test
    fun `WB3 草稿生命周期——创建 versionNo 0、PUT CAS 失配 40902、缺 versionNo 42201、删除后不可读`() {
        seedOrg()
        val cmd = DraftUpsertCommand("it-form", 1, "草稿一", buildJsonObject { put("note", "v0") }, null)
        val created = inTx { draftService.create("alice", cmd) }
        assertTrue(created.draftId.length == 32)
        assertEquals(0, created.versionNo)
        // PUT 缺 versionNo → 42201
        assertKortex(42201) {
            inTx { draftService.update(created.draftId, "alice", DraftUpsertCommand("it-form", 1, "草稿一", buildJsonObject { }, null)) }
        }
        // CAS 失配 → 40902
        assertKortex(40902) {
            inTx {
                draftService.update(
                    created.draftId,
                    "alice",
                    DraftUpsertCommand("it-form", 1, "草稿一", buildJsonObject { put("note", "x") }, 99),
                )
            }
        }
        // 正确 CAS → versionNo 1
        val updated =
            inTx {
                draftService.update(
                    created.draftId,
                    "alice",
                    DraftUpsertCommand("it-form", 1, "草稿一", buildJsonObject { put("note", "v1") }, 0),
                )
            }
        assertEquals(1, updated.versionNo)
        assertEquals("v1", str((inTx { draftService.get(created.draftId, "alice") }.payload as JsonObject)["note"]))
        // 删除 → 逻辑删 → 同码 40491（deleted 臂）
        inTx { draftService.delete(created.draftId, "alice") }
        assertKortex(40491) { inTx { draftService.get(created.draftId, "alice") } }
    }

    @Test
    fun `WB3 草稿本人可见性 40491 三态同码——不存在、他人、已删防枚举`() {
        seedOrg()
        val created = inTx { draftService.create("alice", DraftUpsertCommand("it-form", 1, null, buildJsonObject { }, null)) }
        // 不存在
        assertKortex(40491) { inTx { draftService.get("no-such-draft", "alice") } }
        // 他人（行在但非本人——同码不区分防枚举）
        assertKortex(40491) { inTx { draftService.get(created.draftId, "bob") } }
        // 他人删除同样 40491
        assertKortex(40491) { inTx { draftService.delete(created.draftId, "bob") } }
        // 本人仍可读（他人删除未生效）
        assertNotNull(inTx { draftService.get(created.draftId, "alice") })
    }

    @Test
    fun `WB3 清单 formKey 反查恢复 P2-08——本人视角分页、update_time DESC 序`() {
        seedOrg()
        val d1 = inTx { draftService.create("alice", DraftUpsertCommand("it-form", 1, "草稿一", buildJsonObject { }, null)) }
        val d2 = inTx { draftService.create("alice", DraftUpsertCommand("other-form", 1, "草稿二", buildJsonObject { }, null)) }
        inTx { draftService.create("bob", DraftUpsertCommand("it-form", 1, "他人草稿", buildJsonObject { }, null)) }
        // 本人视角：仅本人草稿
        val (mine, total) = inTx { draftService.list("alice", null, 1, 20) }
        assertEquals(2, total)
        assertEquals(setOf(d1.draftId, d2.draftId), mine.map { it.draftId }.toSet())
        // formKey 反查：单条命中恢复面
        val (byForm, byFormTotal) = inTx { draftService.list("alice", "other-form", 1, 20) }
        assertEquals(1, byFormTotal)
        assertEquals(d2.draftId, byForm.single().draftId)
        // 提交成功清理（删除）→ 反查不再出现
        inTx { draftService.delete(d2.draftId, "alice") }
        assertEquals(0, inTx { draftService.list("alice", "other-form", 1, 20) }.second)
    }

    // ------------------------------------------------------------ WB1/WB2 覆盖补臂（kover 钉版收敛）

    @Test
    fun `WB1 deptCode 子树展开下推——OrgQueryApi 展开、恒空集、超限 42201、端口缺位恒空`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("BK-DP1", deptCode = "D1", status = "CLOSED")
        seedOrder("BK-DP2", deptCode = "D1-1", status = "CLOSED")
        seedOrder("BK-DP3", deptCode = "D9", status = "CLOSED")
        // 展开 [D1, D1-1] → 两行命中
        assertEquals(setOf("BK-DP1", "BK-DP2"), keysOf(list(deptCode = "D1")).toSet())
        // 反查无展开 → 恒空集不退化全表
        assertEquals(0, list(deptCode = "NOPE").total)
        // 超限 42201 拒不静默截断
        orgQueryApi.subtrees = mapOf("D1" to (1..2001).map { "C$it" })
        assertKortex(42201) { list(deptCode = "D1") }
        orgQueryApi.subtrees = mapOf("D1" to listOf("D1", "D1-1"))
        // 端口缺位（手工构造无 OrgQueryApi 实例）→ 恒空集
        val degradedList = DocumentListService(orderRepo, visibilityService, DeadlineMarkEnricher(extensionRepo, null))
        val degraded =
            inTx {
                degradedList.list(
                    DocumentListQuery(scope = "MINE", actor = "alice", deptCode = "D1", now = NOW),
                )
            }
        assertEquals(0, degraded.total)
    }

    @Test
    fun `WB1 startedBy-mine 与 handlerActor、poolKey 等值下推`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("BK-M1", startedBy = "alice", status = "CLOSED")
        seedOrder("BK-M2", startedBy = "bob", handlerActor = "alice", status = "CLOSED")
        seedOrder("BK-M3", startedBy = "bob", poolKey = "pool-x", status = "CLOSED")
        seedOrder("BK-M4", startedBy = "bob", status = "CLOSED")
        // startedBy=mine
        assertEquals(listOf("BK-M1"), keysOf(list(startedByMine = true)))
        // handlerActor 等值（scope=MINE 双臂 + 等值收窄）
        assertEquals(setOf("BK-M2"), keysOf(list(actor = "alice", handlerActor = "alice")).toSet())
        // poolKey 等值（POOL 可见域 + 等值收窄）
        assertEquals(listOf("BK-M3"), keysOf(list(actor = "bob", scope = "POOL", poolKey = "pool-x")))
    }

    @Test
    fun `WB1 mark 富化——projectionsOf 异常降级 slaDegraded`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("BK-MK1", deadlineAt = NOW.minusHours(1), handlerActor = "alice")
        slaProjection.fail = true
        val page = list(deadlineFilter = "OVERDUE")
        assertEquals(DeadlineMarkComposer.OVERDUE, page.marks.marks["BK-MK1"]) // 降级直判臂
        assertTrue(page.marks.degraded)
        slaProjection.fail = false
    }

    @Test
    fun `WB2 renderPackage 补臂——MEDIUM 掩码、敏感空值原 null、computed 布尔与非整值与拒绝降级`() {
        seedOrg()
        snapshots.register(
            "render-form2",
            fields =
                listOf(
                    SnapshotFieldView("mid", "中敏", "string", "text-input", sensitivityLevel = "MEDIUM"),
                    SnapshotFieldView("hold", "空敏", "string", "text-input", sensitivityLevel = "HIGH"),
                    SnapshotFieldView(
                        "flag",
                        "布尔计算",
                        "boolean",
                        "switch",
                        extJson =
                            buildJsonObject {
                                put("computeScript", "function evaluate(ctx){ return ctx.qty > 10 }")
                            },
                    ),
                    SnapshotFieldView(
                        "ratio",
                        "比率计算",
                        "decimal",
                        "number-input",
                        extJson =
                            buildJsonObject {
                                put("computeScript", "function evaluate(ctx){ return ctx.qty / 4 }")
                            },
                    ),
                    SnapshotFieldView(
                        "boom",
                        "拒绝计算",
                        "string",
                        "text-input",
                        extJson =
                            buildJsonObject {
                                put("computeScript", "function evaluate(ctx){ throw new KxError('E_COMPUTE', 'boom') }")
                            },
                    ),
                ),
            bindings =
                listOf(
                    BindingView("mid", "wo_it_record", "note"),
                    BindingView("hold", "wo_it_record", "region"),
                    BindingView("flag", "wo_it_record", "region_len"),
                    BindingView("ratio", "wo_it_record", "qty"),
                    BindingView("boom", "wo_it_record", "total"),
                ),
        )
        seedOrder("BK-RP2", startedBy = "alice", handlerActor = "bob")
        inTx {
            dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.update({
                dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.businessKey eq "BK-RP2"
            }) {
                it[dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.formKey] = "render-form2"
            }
        }
        val tree =
            buildJsonObject {
                put("mid", "内部值")
                put("qty", 22)
            } // hold 缺席 = JsonNull 臂；boom 抛 KxError = 拒绝降级臂
        val order = inTx { orderRepo.requireByBusinessKey("BK-RP2") }
        val masked =
            inTx {
                renderBuilder.build(
                    snapshots.publishedSnapshot("render-form2"),
                    order,
                    tree,
                    "mallory",
                    RenderDataSegmentBuilder.ViewMode.EDIT,
                )
            }
        assertEquals("******", str(masked.main["mid"])) // MEDIUM 非处置人掩码
        assertEquals(kotlinx.serialization.json.JsonNull, masked.main["hold"]) // 敏感空值保持 JsonNull（掩码不造值）
        assertEquals(2, masked.maskPolicy.size)
        assertEquals("MASK_HIGH", masked.maskPolicy.last().maskRuleKey)
        // computed：布尔臂 + 非整 Double 臂 + 拒绝降级原值（缺席原值 = JsonNull）
        assertEquals("true", str(masked.computed["flag"]))
        assertEquals("5.5", str(masked.computed["ratio"]))
        assertEquals("null", str(masked.computed["boom"]))
    }

    @Test
    fun `WB2 deadline 段——投影键缺失降级 degraded 置位`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("BK-SLA-1", deadlineAt = NOW.plusHours(3), handlerActor = "alice")
        slaProjection.projections = mapOf("BK-OTHER" to SlaDocumentProjection(conclusion = "ON_TIME"))
        val agg = inTx { aggregator.aggregate("BK-SLA-1", null, "alice") }
        assertTrue(agg.deadline.degraded) // 投影查无该键 = 降级（不造值）
        assertNull(agg.deadline.sla)
        assertTrue(agg.slaDegraded)
    }

    @Test
    fun `WB2 聚合补臂——HISTORY 聚合与快照缺 40490、接管声明聚合、SLA 投影异常降级、版本快照成功读`() {
        seedOrg()
        snapshots.register("it-form")
        val created =
            inTx {
                submitService.create(
                    DocumentSubmitCommand(
                        formKey = "it-form",
                        payload = SubmitPackage(SubmitFields(main = buildJsonObject { put("note", "聚合原文") })),
                        title = "IT 单",
                        description = null,
                        priority = null,
                        sourceChannel = "APP",
                        sourceSystem = null,
                        deadlineAt = null,
                        longitude = null,
                        latitude = null,
                        coordSystem = null,
                        actor = ActorInfo("alice"),
                        idemKey = null,
                        businessKey = "BK-AG-1",
                    ),
                )
            }
        val bk = created.businessKey
        // HISTORY 聚合：docVersion 携带 = 快照读不走接管 + 可编辑集 ∅
        val history = inTx { aggregator.aggregate(bk, 1, "alice") }
        assertEquals("聚合原文", treeString(history.formData!!, "note"))
        assertEquals(RenderDataSegmentBuilder.ViewMode.HISTORY, history.renderPackage!!.viewMode)
        assertTrue(history.renderPackage.editablePaths.isEmpty())
        // 快照缺 → 40490（聚合面双语义）
        assertKortex(40490) { inTx { aggregator.aggregate(bk, 99, "alice") } }
        // 版本快照端点成功读（40490 双语义的成功面）
        assertEquals("聚合原文", treeString(inTx { queryService.versionSnapshot(bk, "1") }.payload, "note"))
        // 接管声明聚合：E3 路径经聚合透传 handler DataNode（只读 Port 双原语走通）
        snapshots.register("it-form", config = PublishConfigView(dataReadKey = "it.read"))
        val takeover = inTx { aggregator.aggregate(bk, null, "alice") }
        assertEquals("carrier-R", treeString(takeover.formData!!, "echo"))
        snapshots.register("it-form")
        // SLA 投影异常 → deadline 段 degraded（runCatching 语义不阻断聚合）
        slaProjection.fail = true
        val degraded = inTx { aggregator.aggregate(bk, null, "alice") }
        assertTrue(degraded.deadline.degraded)
        assertTrue(degraded.slaDegraded)
        slaProjection.fail = false
        // SLA 投影在场：conclusion/escalated 摘要出段
        slaProjection.projections = mapOf(bk to SlaDocumentProjection(conclusion = "ON_TIME", escalated = true))
        val withSla = inTx { aggregator.aggregate(bk, null, "alice") }
        assertEquals("ON_TIME", withSla.deadline.sla!!.conclusion)
        assertTrue(withSla.deadline.sla.escalated)
    }

    @Test
    fun `WB1 列表补臂——formKey 等值、发起时间闭窗、BREACHED 端口缺位降级、子树端口异常恒空、pageByScope 等值收窄`() {
        seedOrg()
        snapshots.register("it-form")
        seedOrder("BK-LX1", status = "CLOSED")
        seedOrder("BK-LX2", status = "CLOSED", handlerActor = "alice", startedBy = "bob")
        // formKey 等值 + started_at 闭窗（NOW 种子时刻含等端）
        val windowed =
            listService.list(
                DocumentListQuery(
                    scope = "MINE",
                    actor = "alice",
                    formKey = "it-form",
                    startedFrom = NOW.minusMinutes(1),
                    startedTo = NOW,
                    now = NOW,
                ),
            )
        assertEquals(setOf("BK-LX1", "BK-LX2"), keysOf(windowed).toSet())
        val outOfWindow =
            listService.list(
                DocumentListQuery(scope = "MINE", actor = "alice", startedFrom = NOW.plusMinutes(1), now = NOW),
            )
        assertEquals(0, outOfWindow.total)
        // BREACHED 端口缺位（手工无端口实例）→ 降级空页 + degraded
        val degradedList = DocumentListService(orderRepo, visibilityService, DeadlineMarkEnricher(extensionRepo, null))
        val breached =
            inTx {
                degradedList.list(DocumentListQuery(scope = "MINE", actor = "alice", deadlineFilter = "BREACHED", now = NOW))
            }
        assertEquals(0, breached.total)
        assertTrue(breached.marks.degraded)
        // 子树端口异常 → runCatching 恒空集（不退化全表）
        orgQueryApi.fail = true
        assertEquals(0, list(deptCode = "D1").total)
        orgQueryApi.fail = false
        // pageByScope handlerActor 等值收窄臂（可见域服务既有入口）
        val (rows, _) = inTx { visibilityService.pageByScope("MINE", "alice", "alice", null, 1, 10) }
        assertEquals(listOf("BK-LX2"), rows.map { it.businessKey })
    }

    @Test
    fun `WB2 renderPackage 求值补臂——字符串结果、求值异常降级、树 null 与布尔入参`() {
        seedOrg()
        snapshots.register(
            "render-form3",
            fields =
                listOf(
                    SnapshotFieldView(
                        "label",
                        "文本计算",
                        "string",
                        "text-input",
                        extJson =
                            buildJsonObject {
                                put("computeScript", "function evaluate(ctx){ return ctx.on ? 'ON' : 'OFF' }")
                            },
                    ),
                    SnapshotFieldView(
                        "bad",
                        "异常计算",
                        "string",
                        "text-input",
                        extJson =
                            buildJsonObject {
                                put("computeScript", "function evaluate(ctx){ return ctx.none.deep.value }")
                            },
                    ),
                ),
            bindings =
                listOf(
                    BindingView("label", "wo_it_record", "note"),
                    BindingView("bad", "wo_it_record", "region"),
                ),
        )
        seedOrder("BK-RP3", startedBy = "alice", handlerActor = "bob")
        inTx {
            dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.update({
                dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.businessKey eq "BK-RP3"
            }) {
                it[dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.formKey] = "render-form3"
            }
        }
        val tree =
            buildJsonObject {
                put("on", true)
                put("gone", kotlinx.serialization.json.JsonNull)
                put("bad", "原值")
            }
        val order = inTx { orderRepo.requireByBusinessKey("BK-RP3") }
        val pkg =
            inTx {
                renderBuilder.build(
                    snapshots.publishedSnapshot("render-form3"),
                    order,
                    tree,
                    "bob",
                    RenderDataSegmentBuilder.ViewMode.EDIT,
                )
            }
        assertEquals("ON", str(pkg.computed["label"])) // 字符串结果臂 + 布尔入参臂
        assertEquals("原值", str(pkg.computed["bad"])) // 求值异常（TypeError）降级原值不阻断
    }

    @Test
    fun `R15-6 渲染包裁剪——可见块收窄结构段与可编辑集、旧链路零变化`() {
        seedOrg()
        snapshots.register(
            "render-form5",
            fields =
                listOf(
                    SnapshotFieldView("amount", "金额", "decimal", "number-input", groupName = "basic"),
                    SnapshotFieldView("note", "备注", "string", "text-input", groupName = "basic"),
                    SnapshotFieldView("items", "子表", "subtable", "subtable", groupName = "items-block"),
                    SnapshotFieldView("qty", "数量", "integer", "number-input", parentFieldKey = "items", groupName = "items-block"),
                ),
            blocks =
                listOf(
                    SnapshotBlockView("basic", "基本信息", 1),
                    SnapshotBlockView("items-block", "子表块", 2),
                ),
        )
        seedOrder("BK-RP5", startedBy = "alice", handlerActor = "bob")
        inTx {
            dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.update({
                dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.businessKey eq "BK-RP5"
            }) {
                it[dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.formKey] = "render-form5"
            }
        }
        val snapshot = snapshots.publishedSnapshot("render-form5")
        val order = inTx { orderRepo.requireByBusinessKey("BK-RP5") }
        val tree =
            buildJsonObject {
                put("amount", "12")
                put("note", "原文")
            }
        val narrowed =
            inTx {
                renderBuilder.build(
                    snapshot,
                    order,
                    tree,
                    "bob",
                    RenderDataSegmentBuilder.ViewMode.TASK,
                    RenderDataSegmentBuilder.BlockProjection(listOf("basic"), listOf("basic")),
                )
            }
        assertEquals(listOf("basic"), narrowed.visibleBlocks)
        assertEquals(listOf("basic"), narrowed.editableBlocks)
        assertEquals(listOf("amount", "note"), narrowed.editablePaths, "可编辑集按可编辑块展开")
        assertEquals(setOf("amount", "note"), narrowed.main.keys, "数据段随可见块收窄")
        val form = checkNotNull(narrowed.form)
        assertEquals(2, (form["fields"] as kotlinx.serialization.json.JsonArray).size, "结构段字段仅可见块归属")
        assertEquals(1, (form["blocks"] as kotlinx.serialization.json.JsonArray).size, "结构段块目录随裁剪")
        // 绑定全 VIEW = 只读（不回落 handler 自持臂）
        val readOnly =
            inTx {
                renderBuilder.build(
                    snapshot,
                    order,
                    tree,
                    "bob",
                    RenderDataSegmentBuilder.ViewMode.TASK,
                    RenderDataSegmentBuilder.BlockProjection(listOf("basic"), emptyList()),
                )
            }
        assertTrue(readOnly.editablePaths.isEmpty())
        // 旧链路（projection null）零变化——结构段不下发 + 全主字段
        val legacy = inTx { renderBuilder.build(snapshot, order, tree, "bob", RenderDataSegmentBuilder.ViewMode.EDIT) }
        assertNull(legacy.form)
        assertTrue(legacy.visibleBlocks.isEmpty())
        assertEquals(setOf("amount", "note", "items"), legacy.main.keys)
        assertEquals(listOf("amount", "note", "items"), legacy.editablePaths)
    }

    @Test
    fun `R15-6 详情视角——TASK 视角接投影、解析落空如实降级、HISTORY 词表只读`() {
        seedOrg()
        snapshots.register(
            "render-form5",
            fields =
                listOf(
                    SnapshotFieldView("amount", "金额", "decimal", "number-input", groupName = "basic"),
                    SnapshotFieldView("note", "备注", "string", "text-input", groupName = "basic"),
                ),
            blocks = listOf(SnapshotBlockView("basic", "基本信息", 1)),
        )
        seedOrder("BK-RP6", startedBy = "alice", handlerActor = "bob")
        inTx {
            dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.update({
                dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.businessKey eq "BK-RP6"
            }) {
                it[dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.formKey] = "render-form5"
            }
        }
        flowViewApi.next =
            SubmitView(
                formKey = "render-form5",
                formVersion = 1,
                displayFieldKeys = listOf("amount", "note"),
                editableFieldKeys = listOf("note"),
                displayBlocks = listOf("basic"),
                editableBlocks = listOf("basic"),
            )
        val task = inTx { aggregator.aggregate("BK-RP6", null, "bob", "TASK", 7L) }
        val pkg = checkNotNull(task.renderPackage)
        assertEquals(RenderDataSegmentBuilder.ViewMode.TASK, pkg.viewMode)
        assertEquals(listOf("basic"), pkg.visibleBlocks)
        assertEquals(
            "7",
            flowViewApi.refs
                .last()
                .taskId
                .toString(),
            "taskId 透传流程侧解析",
        )
        // 端口解析落空（无 rel / 无实例）→ 不裁剪 + degraded 如实置位
        flowViewApi.next = null
        val degraded = inTx { aggregator.aggregate("BK-RP6", null, "bob", "TASK", null) }
        val degradedPkg = checkNotNull(degraded.renderPackage)
        assertTrue(degradedPkg.degraded)
        assertNull(degradedPkg.form)
        // HISTORY 词表（显式视角）——只读且不查绑定
        val history = inTx { aggregator.aggregate("BK-RP6", null, "bob", "HISTORY", null) }
        val historyPkg = checkNotNull(history.renderPackage)
        assertEquals(RenderDataSegmentBuilder.ViewMode.HISTORY, historyPkg.viewMode)
        assertTrue(historyPkg.editablePaths.isEmpty())
        assertTrue(flowViewApi.refs.none { it.viewMode == "HISTORY" }, "历史面不查绑定")
    }

    @Autowired
    private lateinit var dataSource: DataSource
}
