package dev.yidafu.kortex.runtime.formdata

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchOutcome
import dev.yidafu.kortex.intake.core.idempotency.IdempotencyPortImpl
import dev.yidafu.kortex.intake.domain.repository.IntakeIdempotencyRepository
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.BindingView
import dev.yidafu.kortex.runtime.api.DeptRef
import dev.yidafu.kortex.runtime.api.ExtensionApproverApi
import dev.yidafu.kortex.runtime.api.FormDataWriteContext
import dev.yidafu.kortex.runtime.api.FormDataWriteHandler
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.GateStartApproval
import dev.yidafu.kortex.runtime.api.OrgMembershipPort
import dev.yidafu.kortex.runtime.api.PublishConfigView
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.SlaDocumentClockPort
import dev.yidafu.kortex.runtime.api.SnapshotBlockView
import dev.yidafu.kortex.runtime.api.SnapshotFieldView
import dev.yidafu.kortex.runtime.api.SubmitFields
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.WoTypeApi
import dev.yidafu.kortex.runtime.api.WorkOrderApprovalPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchTrigger
import dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitCommand
import dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitService
import dev.yidafu.kortex.runtime.formdata.core.extension.ExtensionService
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentQueryService
import dev.yidafu.kortex.runtime.formdata.core.query.WorkOrderVisibilityService
import dev.yidafu.kortex.runtime.formdata.core.takeover.WriteTakeoverDispatcher
import dev.yidafu.kortex.runtime.formdata.core.validation.RuntimeScriptKeys
import dev.yidafu.kortex.runtime.formdata.core.validation.RuntimeValidationConfiguration
import dev.yidafu.kortex.runtime.formdata.core.workorder.GateService
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommand
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService
import dev.yidafu.kortex.runtime.formdata.domain.repository.ExtensionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.FormDataVersionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WoGateRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderPoolRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderTransitionRepository
import dev.yidafu.kortex.runtime.formdata.infra.gateway.DynamicTableGateway
import dev.yidafu.kortex.runtime.formdata.infra.gateway.FormDataChangeRecorder
import dev.yidafu.kortex.runtime.formdata.infra.gateway.GatewayBusinessDataWritePort
import dev.yidafu.kortex.runtime.formdata.infra.gateway.TableGroupSchemaLoader
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import javax.sql.DataSource
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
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
 * A4 运行态写面全链 IT（R11-b/c/d/e 门禁 = 迁移矩阵/幂等/派单落位/SLA 接线/可见域 + 提交管线
 * + 接管双载体 + 延期）：真 PG（Testcontainers）执行 V3+V4 迁移真身 + 业务动态表建表；
 * 行为基线 = （R11 新增能力——非原仓对齐）。
 */
@SpringBootTest(classes = [RuntimeFormdataIT.Cfg::class])
class RuntimeFormdataIT {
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
        IdempotencyPortImpl::class,
        IntakeIdempotencyRepository::class,
        BoundScriptEvaluator::class,
        ScriptFunctionRegistry::class,
        RuntimeValidationConfigurationBean::class,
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
                // 钉版快照按单据解析 formKey（多表单共注册时 values.first() 会指错——P3.2 IT 引入第二表单起改真解析）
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
                override fun start(request: GateStartApproval) = Unit

                override fun withdrawGate(
                    approvalInstanceId: String,
                    actor: String,
                ) = Unit
            }

        @Bean
        fun writeHandler(): RecordingWriteHandler = RecordingWriteHandler()

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = V3+V4 迁移真身 + 业务动态表（主表 wo_it_record + 子表 wo_it_item——建模声明列形态） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val migrations =
                listOf(
                    "V2__design_modeling_form.sql",
                    "V3__platform_core.sql",
                    "V4__runtime_work_order.sql",
                    "V24__runtime_wo_gate.sql",
                    "V28__runtime_wo_handle_record.sql",
                    "V31__runtime_work_order_dispatch_pin.sql",
                ).joinToString("\n") {
                    SchemaBoot::class.java.classLoader
                        .getResource(it)!!
                        .readText()
                }
            val business =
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
                    qty INT,
                    memo VARCHAR(64)
                );
                """.trimIndent()
            exec(migrations)
            exec(business)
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

    class RecordingOutbox : OutboxPublisher {
        val events = mutableListOf<KEvent>()

        override fun publish(event: KEvent) {
            events += event
        }
    }

    class RecordingSlaClock : SlaDocumentClockPort {
        val calls = mutableListOf<String>()
        var policyDeadline: String? = null

        override fun deadlineFor(
            slaKey: String?,
            startedAt: String,
        ): String? = policyDeadline

        override fun onCreated(
            businessKey: String,
            deadlineAt: String?,
            startedAt: String,
            slaKey: String?,
            docStatus: String,
        ) {
            calls += "onCreated"
        }

        override fun onApproved(businessKey: String) {
            calls += "onApproved"
        }

        override fun onProcessingStarted(businessKey: String) {
            calls += "onProcessingStarted"
        }

        override fun onTransferred(businessKey: String) {
            calls += "onTransferred"
        }

        override fun onClosed(
            businessKey: String,
            docStatus: String,
        ) {
            calls += "onClosed"
        }

        override fun onDeadlineExtended(
            businessKey: String,
            newDeadlineAt: String,
        ) {
            calls += "onDeadlineExtended"
        }

        override fun arm(
            businessKey: String,
            expectedResponseAt: String?,
        ) {
            calls += "arm"
        }

        override fun disarm(businessKey: String) {
            calls += "disarm"
        }

        override fun expectedResponseAt(businessKey: String): String? = null
    }

    class FakeOrgPort : OrgMembershipPort {
        var pools: Map<String, List<String>> = emptyMap()
        var subtrees: Map<String, List<String>> = emptyMap()
        var superiors: Map<String, String> = emptyMap()
        var depts: Map<String, DeptRef> = emptyMap()
        var inactive: Set<String> = emptySet()

        override fun isPoolMember(
            poolKey: String,
            actor: String,
        ): Boolean = pools[actor]?.contains(poolKey) == true

        override fun poolsOf(actor: String): List<String> = pools[actor].orEmpty()

        override fun deptSubtreeOf(actor: String): List<String> = subtrees[actor].orEmpty()

        override fun isActive(actor: String): Boolean = actor !in inactive

        override fun superiorOf(actor: String): String? = superiors[actor]

        override fun deptOf(actor: String): DeptRef? = depts[actor]
    }

    class FakeDispatchPort : WorkOrderDispatchPort {
        var outcome: WorkOrderDispatchOutcome? = null
        var lastTrigger: WorkOrderDispatchTrigger? = null

        override fun resolveForWorkOrder(trigger: WorkOrderDispatchTrigger): WorkOrderDispatchOutcome {
            lastTrigger = trigger
            return outcome ?: WorkOrderDispatchOutcome(null, null, null, emptyList(), degraded = true, fallbackLevel = "EMPTY")
        }
    }

    class FakeSnapshotApi(
        private val formKeyOf: (String) -> String?,
    ) : FormSnapshotApi {
        val snapshots = mutableMapOf<String, PublishedSnapshot>()
        var defaultConfig: PublishConfigView = PublishConfigView()

        fun register(
            formKey: String,
            config: PublishConfigView = defaultConfig,
            fields: List<SnapshotFieldView> =
                listOf(
                    SnapshotFieldView("amount", "金额", "decimal", "number-input"),
                    SnapshotFieldView("note", "备注", "string", "text-input"),
                    SnapshotFieldView("items", "子表", "subtable", "subtable"),
                    SnapshotFieldView("qty", "数量", "integer", "number-input", parentFieldKey = "items"),
                    SnapshotFieldView("memo", "行备注", "string", "text-input", parentFieldKey = "items"),
                ),
            bindings: List<BindingView> =
                listOf(
                    BindingView("amount", "wo_it_record", "amount"),
                    BindingView("note", "wo_it_record", "note"),
                    BindingView("qty", "wo_it_item", "qty"),
                    BindingView("memo", "wo_it_item", "memo"),
                ),
            blocks: List<SnapshotBlockView> = emptyList(),
        ) {
            snapshots[formKey] =
                PublishedSnapshot(
                    formKey = formKey,
                    version = 1,
                    woTypeCode = "030101",
                    bizPrefix = "IT",
                    fields = fields,
                    blocks = blocks,
                    bindings = bindings,
                    publishConfig = config,
                )
        }

        override fun publishedSnapshot(formKey: String): PublishedSnapshot = snapshots[formKey] ?: error("测试快照未注册：$formKey")

        override fun snapshotOf(businessKey: String): PublishedSnapshot =
            snapshots[formKeyOf(businessKey) ?: error("单据不存在：$businessKey")]
                ?: error("测试快照未注册：${formKeyOf(businessKey)}")
    }

    class RecordingWriteHandler : FormDataWriteHandler {
        var invoked = 0
        var lastCtx: FormDataWriteContext? = null

        override val writeKey: String = "it.handler-write"

        override fun write(ctx: FormDataWriteContext) {
            invoked++
            lastCtx = ctx
            ctx.data.insertRow("wo_it_record", buildJsonObject { put("note", "carrier-A") })
        }
    }

    class RuntimeValidationConfigurationBean : RuntimeValidationConfiguration()

    @Autowired private lateinit var submitService: DocumentSubmitService

    @Autowired private lateinit var commandService: WorkOrderCommandService

    @Autowired private lateinit var queryService: DocumentQueryService

    @Autowired private lateinit var visibilityService: WorkOrderVisibilityService

    @Autowired private lateinit var extensionService: ExtensionService

    @Autowired private lateinit var orderRepo: WorkOrderRepository

    @Autowired private lateinit var transitionRepo: WorkOrderTransitionRepository

    @Autowired private lateinit var outbox: RecordingOutbox

    @Autowired private lateinit var slaClock: RecordingSlaClock

    @Autowired private lateinit var orgPort: FakeOrgPort

    @Autowired private lateinit var snapshots: FakeSnapshotApi

    @Autowired private lateinit var dispatchPort: FakeDispatchPort

    @Autowired private lateinit var writeHandler: RecordingWriteHandler

    @Autowired private lateinit var dataSource: DataSource

    /** 共享 fake 复位（2026-12-06 审查修复——跨用例共享 context 归零统一到 @BeforeEach，取代散点手动复位；差值断言语义不受影响） */
    @BeforeEach
    fun resetSharedFakes() {
        outbox.events.clear()
        slaClock.calls.clear()
        orgPort.inactive = emptySet()
        dispatchPort.outcome = null
        snapshots.snapshots.clear()
        writeHandler.invoked = 0
        writeHandler.lastCtx = null
    }

    private fun cmd(
        formKey: String = "it-form",
        main: JsonObject =
            buildJsonObject {
                put("amount", 10.5)
                put("note", "首单")
            },
        deadlineAt: OffsetDateTime? = null,
        idemKey: String? = null,
        businessKey: String? = null,
        initialStatus: String? = null,
        assignee: String? = null,
        longitude: Double? = null,
        latitude: Double? = null,
        title: String = "IT 单",
        priority: String? = null,
    ): DocumentSubmitCommand =
        DocumentSubmitCommand(
            formKey = formKey,
            payload = SubmitPackage(SubmitFields(main = main)),
            title = title,
            description = null,
            priority = priority,
            sourceChannel = null,
            sourceSystem = null,
            deadlineAt = deadlineAt,
            longitude = longitude,
            latitude = latitude,
            coordSystem = null,
            actor = ActorInfo("alice"),
            idemKey = idemKey,
            businessKey = businessKey,
            initialStatus = initialStatus,
            assignee = assignee,
        )

    @Autowired private lateinit var poolRepo: WorkOrderPoolRepository

    private fun seedOrg() {
        orgPort.depts = mapOf("alice" to DeptRef("D1", "一部"), "bob" to DeptRef("D1", "一部"))
        orgPort.superiors = mapOf("bob" to "boss")
        orgPort.pools = mapOf("bob" to listOf("pool-x"))
        orgPort.subtrees = mapOf("boss" to listOf("D1"))
        inTx {
            if (poolRepo.findByKey("pool-x") == null) {
                poolRepo.insert("pool-x", "X 池", "ORG", buildJsonObject { put("keys", "D1") }, "MANUAL", "boss", OffsetDateTime.now())
            }
            Unit
        }
    }

    private fun createDefault(businessKey: String? = null) = submitService.create(cmd(businessKey = businessKey))

    @Test
    fun `建单主链（快照钉版 + 默认级联 + 版本快照 + 事件双档 + SLA onCreated）`() {
        seedOrg()
        snapshots.register("it-form")
        val before = outbox.events.size
        val slaBefore = slaClock.calls.count { it == "onCreated" }
        val result = createDefault()
        assertTrue(result.businessKey.startsWith("IT"))
        assertEquals("PENDING_DISPATCH", result.status)
        val order = inTx { orderRepo.requireByBusinessKey(result.businessKey) }
        assertEquals("D1", order.deptCode)
        assertEquals("alice", order.startedBy)
        assertEquals(1, order.docVersion)
        // 默认级联：主表行已写
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                val rs = stmt.executeQuery("SELECT amount, note FROM wo_it_record WHERE business_key = '${result.businessKey}'")
                assertTrue(rs.next())
                assertEquals(10.5, rs.getDouble("amount"), 0.0001)
                assertEquals("首单", rs.getString("note"))
            }
        }
        // 事件双档：form.data.created + wo.created
        val newEvents = outbox.events.drop(before)
        assertTrue(newEvents.any { it.eventType == "form.data.created" })
        assertTrue(newEvents.any { it.eventType == "wo.created" })
        // SLA 武装恰一次
        assertEquals(slaBefore + 1, slaClock.calls.count { it == "onCreated" })
    }

    @Test
    fun `更新主链（docVersion 递增 + 快照行 + 审计事件）`() {
        seedOrg()
        snapshots.register("it-form")
        val created = createDefault()
        val updated =
            submitService.update(
                cmd(businessKey = created.businessKey, main = buildJsonObject { put("note", "改注") }),
            )
        assertEquals(2, updated.docVersion)
        val detail = queryService.detail(created.businessKey, null, "alice")
        assertEquals("改注", detail.payload["note"]?.let { (it as JsonPrimitive).content })
        // 版本快照读（不走接管——读回 v1）：v1 payload = 建单时 port.readTree 落版本表
        // （DocumentSubmitService.kt:206-207），期望值 = 本用例更新前写入的 note 原值「首单」
        // （cmd 缺省 main 字面量），与更新后「改注」异值——断言有鉴别力
        val v1 = queryService.detail(created.businessKey, 1, "alice")
        assertEquals("首单", (v1.payload["note"] as JsonPrimitive).content)
    }

    @Test
    fun `六态迁移矩阵（dispatch→accept→transfer→close + 终态不可变）`() {
        seedOrg()
        snapshots.register("it-form")
        // R11-e 首响钟基线（calls 跨测试累积——用差值断言）：创建（无审批）arm 恰一次
        val armsBefore = slaClock.calls.count { it == "arm" }
        val disarmsBefore = slaClock.calls.count { it == "disarm" }
        val created = createDefault()
        val bk = created.businessKey
        val actor = ActorInfo("boss")
        assertEquals(armsBefore + 1, slaClock.calls.count { it == "arm" })

        // DISPATCH（手工目标）
        val dispatched = commandService.execute(WorkOrderCommand(bk, WoAction.DISPATCH, actor, targetHandlerActor = "bob"))
        assertEquals("PENDING_ACCEPT", dispatched.toStatus)
        assertEquals("bob", dispatched.assigneeKey)
        assertEquals("bob", inTx { orderRepo.requireByBusinessKey(bk) }.handlerActor)
        // 派单不重 arm（首响钟已在创建时点武装）
        assertEquals(armsBefore + 1, slaClock.calls.count { it == "arm" })

        // ACCEPT（actor = handler）→ disarm（首响时点 = processing_started_at 随 CAS 落主表）
        val accepted = commandService.execute(WorkOrderCommand(bk, WoAction.ACCEPT, ActorInfo("bob")))
        assertEquals("PROCESSING", accepted.toStatus)
        assertNotNull(inTx { orderRepo.requireByBusinessKey(bk) }.processingStartedAt)
        assertEquals(disarmsBefore + 1, slaClock.calls.count { it == "disarm" })

        // TRANSFER（handler → 新目标；首响不重置——不重 arm 不重 disarm）
        val transferred =
            commandService.execute(
                WorkOrderCommand(bk, WoAction.TRANSFER, ActorInfo("bob"), reason = "转派", targetHandlerActor = "carol"),
            )
        assertEquals("PENDING_ACCEPT", transferred.toStatus)
        assertEquals("carol", inTx { orderRepo.requireByBusinessKey(bk) }.handlerActor)
        assertNotNull(inTx { orderRepo.requireByBusinessKey(bk) }.processingStartedAt)
        assertEquals(armsBefore + 1, slaClock.calls.count { it == "arm" })
        assertEquals(disarmsBefore + 1, slaClock.calls.count { it == "disarm" })

        // RETURN_TO_POOL 不合法（carol 非 handler? carol 是 handler ✓ 但状态是 PENDING_ACCEPT → RETURN_TO_POOL 合法）
        val returned = commandService.execute(WorkOrderCommand(bk, WoAction.RETURN_TO_POOL, ActorInfo("carol"), reason = "退回"))
        assertEquals("PENDING_DISPATCH", returned.toStatus)
        assertEquals(null, inTx { orderRepo.requireByBusinessKey(bk) }.handlerActor)

        // CLOSE 不合法（PENDING_DISPATCH 无 CLOSE 出边——40901）
        assertKortex(40901) { commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, actor)) }

        // 再派单 + 接单 + 关闭
        commandService.execute(WorkOrderCommand(bk, WoAction.DISPATCH, actor, targetHandlerActor = "bob"))
        commandService.execute(WorkOrderCommand(bk, WoAction.ACCEPT, ActorInfo("bob")))
        val closed = commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob")))
        assertEquals("CLOSED", closed.toStatus)
        assertEquals("RESOLVED", inTx { orderRepo.requireByBusinessKey(bk) }.closeReason)
        assertNotNull(inTx { orderRepo.requireByBusinessKey(bk) }.completedAt)

        // 终态不可变（一切动作 40901）
        assertKortex(40901) { commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob"))) }
        assertKortex(40901) {
            commandService.execute(WorkOrderCommand(bk, WoAction.TRANSFER, ActorInfo("bob"), reason = "x", targetHandlerActor = "bob"))
        }

        // 迁移时间线（seq 升序 = 迁移后 version_no）
        val (rows, total) = inTx { transitionRepo.pageByBusinessKey(bk, 1, 50) }
        assertEquals(total, rows.size.toLong())
        assertTrue(rows.map { it.seq }.sorted() == rows.map { it.seq })
    }

    /*
     * 事务原子性（2026-11-15 审查批次 3）。四件套写入顺序 =
     * 主表 CAS UPDATE → kx_wo_transition INSERT → SLA 时钟 → outbox.publish → audit.record。
     * 用真 PG 触发器在第二件（迁移日志 INSERT）注入失败，验证第一件随事务回滚、后三件零留痕；
     * 撤掉注入后同一单据可正常迁移（阳性对照，证明失败来自注入而非单据本身不可迁移）。
     *
     * 覆盖边界（不得冒称）：本 IT 上下文里 outbox = 进程内 RecordingOutbox、audit = NoOp，
     * 都不是真表，故「kx_outbox_event / kx_op_log 同事务零残留」不在本用例证明范围；
     * 生产实现的事务一致性须由 message / audit 模块各自的真表 IT 覆盖。
     */
    @Test
    fun `事务原子性（迁移日志写失败注入：状态版本回滚 + 日志零行 + 后续副作用零留痕）`() {
        seedOrg()
        snapshots.register("it-form")
        // 用建单返回的真实 businessKey 作注入锚（不假定 cmd.businessKey 会被采纳为落库主键）
        val bk = createDefault().businessKey
        val orderSql = "SELECT status || '|' || version_no FROM kx_work_order WHERE business_key = ?"
        val before = scalar(orderSql, bk)
        assertNotNull(before)
        val outboxBefore = outbox.events.size
        val clockBefore = slaClock.calls.size

        // 真库级故障注入：只针对本单据的迁移日志 INSERT 抛异常，其余测试的单据不受影响
        val dollar = "${'$'}${'$'}"
        execSql(
            """
            CREATE OR REPLACE FUNCTION kortex_it_fail_transition() RETURNS trigger AS $dollar
            BEGIN
              IF NEW.business_key = '$bk' THEN
                RAISE EXCEPTION 'INJECTED_TRANSITION_FAILURE';
              END IF;
              RETURN NEW;
            END;
            $dollar LANGUAGE plpgsql
            """.trimIndent(),
        )
        execSql(
            """
            CREATE TRIGGER trg_it_fail_transition
            BEFORE INSERT ON kx_wo_transition
            FOR EACH ROW EXECUTE FUNCTION kortex_it_fail_transition()
            """.trimIndent(),
        )
        try {
            assertThrows<Exception> {
                commandService.execute(WorkOrderCommand(bk, WoAction.DISPATCH, ActorInfo("boss"), targetHandlerActor = "bob"))
            }
            assertEquals(before, scalar(orderSql, bk), "注入失败后主表状态与版本必须回到执行前（事务回滚生效）")
            assertEquals(
                0,
                countRows("SELECT COUNT(*)::text FROM kx_wo_transition WHERE business_key = ?", bk),
                "注入失败后迁移日志必须零行（阳性对照：触发器确实在 INSERT 前拦下）",
            )
            assertEquals(outboxBefore, outbox.events.size, "故障点之后的 outbox 不得留事件")
            assertEquals(clockBefore, slaClock.calls.size, "故障点之后的 SLA 时钟不得接线")
        } finally {
            execSql("DROP TRIGGER IF EXISTS trg_it_fail_transition ON kx_wo_transition")
            execSql("DROP FUNCTION IF EXISTS kortex_it_fail_transition()")
        }

        // 阳性对照：撤掉注入，同一单据、同一命令成功，四件套按序落位
        val recovered = commandService.execute(WorkOrderCommand(bk, WoAction.DISPATCH, ActorInfo("boss"), targetHandlerActor = "bob"))
        assertEquals("PENDING_ACCEPT", recovered.toStatus)
        assertEquals("bob", recovered.assigneeKey)
        assertEquals(1, countRows("SELECT COUNT(*)::text FROM kx_wo_transition WHERE business_key = ?", bk), "恢复后迁移日志恰 1 行")
        assertEquals(outboxBefore + 1, outbox.events.size, "恢复后 outbox 恰多 1 个事件")
    }

    @Test
    fun `审批族迁移（PENDING_APPROVAL 三出边——直插行构造前置态）`() {
        seedOrg()
        snapshots.register("it-form")
        // 常规单只作前置态占位（本用例断言面全在下方直插的 PENDING_APPROVAL 行上——原此处
        // assertTrue(bk.isNotEmpty()) 断的是测试自造键恒真，已删；不绑定返回值以免无用变量）
        createDefault()
        // 直插 PENDING_APPROVAL（审批绑定建单路径随 D 批——本构造覆盖状态面）
        insertOrder("IT-AP-1", "PENDING_APPROVAL")
        val ap = "IT-AP-1"
        // WITHDRAW 仅申请人
        assertKortex(40302) { commandService.execute(WorkOrderCommand(ap, WoAction.WITHDRAW, ActorInfo("bob"))) }
        val withdrawn = commandService.execute(WorkOrderCommand(ap, WoAction.WITHDRAW, ActorInfo("alice")))
        assertEquals("CANCELLED", withdrawn.toStatus)
        assertEquals("WITHDRAWN", inTx { orderRepo.requireByBusinessKey(ap) }.closeReason)

        // 直接 APPROVE/REJECT 一律拒（P0：审批结论只能由审批流驱动）
        insertOrder("IT-AP-2", "PENDING_APPROVAL")
        assertKortex(40302) { commandService.execute(WorkOrderCommand("IT-AP-2", WoAction.REJECT, ActorInfo("approver"))) }

        // REJECT → CANCELLED（APPROVAL_REJECTED；gateInstanceId 模拟闸位结论驱动）
        val rejected =
            commandService.execute(
                WorkOrderCommand("IT-AP-2", WoAction.REJECT, ActorInfo("approver"), gateInstanceId = "IT-GATE-REJ"),
            )
        assertEquals("CANCELLED", rejected.toStatus)
        assertEquals("APPROVAL_REJECTED", inTx { orderRepo.requireByBusinessKey("IT-AP-2") }.closeReason)

        // APPROVE → PENDING_DISPATCH + SLA onApproved + 首响 arm（R11-e——审批路径进待受理面）
        insertOrder("IT-AP-3", "PENDING_APPROVAL")
        val slaBefore = slaClock.calls.count { it == "onApproved" }
        val armsBeforeApprove = slaClock.calls.count { it == "arm" }
        val approved =
            commandService.execute(
                WorkOrderCommand("IT-AP-3", WoAction.APPROVE, ActorInfo("approver"), gateInstanceId = "IT-GATE-APV"),
            )
        assertEquals("PENDING_DISPATCH", approved.toStatus)
        assertEquals(slaBefore + 1, slaClock.calls.count { it == "onApproved" })
        assertEquals(armsBeforeApprove + 1, slaClock.calls.count { it == "arm" })
        assertTrue(outbox.events.any { it.eventType == "wo.approved" && it.scope.businessKey == "IT-AP-3" })
    }

    @Test
    fun `guard 族（reason 必填·目标在职·池认领·越池拒·取消三源）`() {
        seedOrg()
        snapshots.register("it-form")
        val created = createDefault()
        val bk = created.businessKey
        val boss = ActorInfo("boss")

        // DISPATCH 目标不在职 42201
        orgPort.inactive = setOf("gone")
        assertKortex(42201) { commandService.execute(WorkOrderCommand(bk, WoAction.DISPATCH, boss, targetHandlerActor = "gone")) }
        orgPort.inactive = emptySet()

        // 池派单 + 池成员认领 + 越池拒
        val dispatched = commandService.execute(WorkOrderCommand(bk, WoAction.DISPATCH, boss, targetPoolKey = "pool-x"))
        // TRANSFER 无目标 42201（PENDING_ACCEPT 前置态就位；池派单无 handler——主管执行）
        assertKortex(42201) { commandService.execute(WorkOrderCommand(bk, WoAction.TRANSFER, boss, reason = "x")) }
        assertEquals("PENDING_ACCEPT", dispatched.toStatus)
        assertEquals("pool-x", inTx { orderRepo.requireByBusinessKey(bk) }.poolKey)
        assertKortex(40302) { commandService.execute(WorkOrderCommand(bk, WoAction.ACCEPT, ActorInfo("stranger"))) }
        val claimed = commandService.execute(WorkOrderCommand(bk, WoAction.ACCEPT, ActorInfo("bob")))
        assertEquals("PROCESSING", claimed.toStatus)
        assertEquals("bob", inTx { orderRepo.requireByBusinessKey(bk) }.handlerActor)

        // CANCEL reason 必填（PROCESSING 需主管）
        assertKortex(42201) { commandService.execute(WorkOrderCommand(bk, WoAction.CANCEL, boss)) }
        val cancelled = commandService.execute(WorkOrderCommand(bk, WoAction.CANCEL, boss, reason = "重复", closeReason = "DUPLICATE"))
        assertEquals("CANCELLED", cancelled.toStatus)
        assertEquals("DUPLICATE", inTx { orderRepo.requireByBusinessKey(bk) }.closeReason)
    }

    @Test
    fun `自动派单 stub 空结果与端口返回 handler 两形态`() {
        seedOrg()
        snapshots.register("it-form")
        // stub 空（FakeDispatchPort 缺省 outcome=null → RuntimePortDefaults? 不——本 IT 注入 FakeDispatchPort 覆盖）：
        dispatchPort.outcome = null
        val empty = createDefault()
        assertEquals("PENDING_DISPATCH", empty.status) // 空结果保持待分派（degraded 不阻塞）
        assertEquals(null, empty.assigneeKey)

        // 唯一处置人 = 派单即接单（60100 形态）：建单自动派单命中 bob 后同事务 ACCEPT → PROCESSING
        dispatchPort.outcome = WorkOrderDispatchOutcome(42L, "bob", null, emptyList(), degraded = false, fallbackLevel = null)
        val resolved = submitService.create(cmd(longitude = 120.1, latitude = 30.2))
        assertEquals("PROCESSING", resolved.status)
        assertEquals("bob", resolved.assigneeKey)
        assertEquals(42L, resolved.decisionId)
        val order = inTx { orderRepo.requireByBusinessKey(resolved.businessKey) }
        assertEquals("bob", order.handlerActor)
        assertTrue(order.processingStartedAt != null, "派单即接单须落 processing_started_at")
        assertEquals(
            "ACCEPT",
            inTx {
                transitionRepo
                    .pageByBusinessKey(resolved.businessKey, 1, 20)
                    .first
                    .last()
                    .action
            },
        )
        // 60100 规则输入/坐标必须进入分派管道（原实现只传四键，规则与地理维静默失效）
        val trigger = requireNotNull(dispatchPort.lastTrigger)
        assertEquals(DispatchTriggerType.WO_CREATED, trigger.triggerType)
        assertEquals(120.1, trigger.coordinate?.lon)
        assertEquals(30.2, trigger.coordinate?.lat)
        assertEquals(10.5, (trigger.ruleInputs["amount"] as? JsonPrimitive)?.content?.toDouble())
        assertEquals("IT 单", (trigger.ruleInputs["title"] as? JsonPrimitive)?.content)

        // 落池（无唯一处置人）= PENDING_ACCEPT 等人工认领（不得自动接单）
        dispatchPort.outcome = WorkOrderDispatchOutcome(43L, null, "pool-x", emptyList(), degraded = false, fallbackLevel = null)
        val pooled = createDefault()
        assertEquals("PENDING_ACCEPT", pooled.status)
        // 坐标半缺（仅经度）不触发 GeoPoint 构造
        dispatchPort.outcome = null
        submitService.create(cmd(longitude = 120.0))
        assertTrue(dispatchPort.lastTrigger?.coordinate == null)
        assertEquals("pool-x", pooled.poolKey)
        assertTrue(inTx { orderRepo.requireByBusinessKey(pooled.businessKey) }.processingStartedAt == null)
    }

    @Test
    fun `类型时限——无显式截止时按绑定 SLA 策略计算主表 deadline_at`() {
        seedOrg()
        snapshots.register("it-form", PublishConfigView(slaKey = "it-sla"))
        val policyDeadline = OffsetDateTime.now().plusHours(18)
        slaClock.policyDeadline = policyDeadline.toString()
        val created = submitService.create(cmd())
        slaClock.policyDeadline = null
        val order = inTx { orderRepo.requireByBusinessKey(created.businessKey) }
        assertTrue(order.deadlineAt != null, "策略时限须落到主表 deadline_at（60100 18h 形态）")
        assertEquals(policyDeadline.toInstant().toEpochMilli(), order.deadlineAt!!.toInstant().toEpochMilli())
        // 显式截止优先于策略计算
        val explicit = OffsetDateTime.now().plusHours(3)
        val explicitCreated = submitService.create(cmd(deadlineAt = explicit))
        assertEquals(
            explicit.toInstant().toEpochMilli(),
            inTx { orderRepo.requireByBusinessKey(explicitCreated.businessKey) }.deadlineAt!!.toInstant().toEpochMilli(),
        )
    }

    @Test
    fun `自动派单规则入参投影——主表列与截止时间直带`() {
        seedOrg()
        snapshots.register("it-form")
        dispatchPort.outcome = null
        val deadline = OffsetDateTime.now().plusHours(3)
        // 建单只为驱动派单触发（原末尾 assertTrue(created.businessKey.isNotEmpty()) 断测试自造键恒真，
        // 已删——不绑定返回值以免无用变量；断言面全在下方 ruleInputs 三键）
        submitService.create(cmd(deadlineAt = deadline, priority = "HIGH"))
        val trigger = requireNotNull(dispatchPort.lastTrigger)
        assertEquals("HIGH", (trigger.ruleInputs["priority"] as? JsonPrimitive)?.content)
        assertEquals(deadline.toString(), (trigger.ruleInputs["deadlineAt"] as? JsonPrimitive)?.content)
        assertEquals("IT 单", (trigger.ruleInputs["title"] as? JsonPrimitive)?.content)
    }

    @Test
    fun `同键重放——幂等记录过期后按 event 锚回放且不重复写迁移`() {
        seedOrg()
        snapshots.register("it-form")
        dispatchPort.outcome = null
        val created = createDefault()
        val bk = created.businessKey
        val first =
            commandService.execute(
                WorkOrderCommand(bk, WoAction.DISPATCH, ActorInfo("boss"), targetHandlerActor = "bob", idemKey = "idem-expired-1"),
            )
        assertEquals("PENDING_ACCEPT", first.toStatus)
        val transitionsBefore = countRows("SELECT COUNT(*)::text FROM kx_wo_transition WHERE business_key = ?", bk)
        // 模拟 24h 清理：幂等记录消失后同键重放（P1：不得 CAS 0 后重复 insert 撞 uk）
        execSql("DELETE FROM kx_idempotency_record WHERE idem_key = 'idem-expired-1'")
        assertEquals(
            0,
            countRows("SELECT COUNT(*)::text FROM kx_idempotency_record WHERE idem_key = 'idem-expired-1'"),
            "幂等记录须已删除（否则走 begin 回放，覆盖不到 event 锚反查）",
        )
        val replay =
            commandService.execute(
                WorkOrderCommand(bk, WoAction.DISPATCH, ActorInfo("boss"), targetHandlerActor = "bob", idemKey = "idem-expired-1"),
            )
        assertEquals(first.eventId, replay.eventId)
        assertEquals("PENDING_ACCEPT", replay.toStatus)
        assertEquals(
            transitionsBefore,
            countRows("SELECT COUNT(*)::text FROM kx_wo_transition WHERE business_key = ?", bk),
            "回放不得重复写迁移行",
        )
    }

    @Test
    fun `20100 外部初始态映射——建单即处理中待派办结取消与未知兜底`() {
        seedOrg()
        snapshots.register("it-form")
        dispatchPort.outcome = null // 待派分支不依赖其它用例残留的派单结果

        // 1 = 办理中 → PROCESSING（E-1 带指定处理人的建单复合命令）
        val processing = submitService.create(cmd(initialStatus = "1", assignee = "bob"))
        assertEquals("PROCESSING", processing.status)
        val processingRow = inTx { orderRepo.requireByBusinessKey(processing.businessKey) }
        assertEquals("bob", processingRow.handlerActor)
        assertTrue(processingRow.processingStartedAt != null)
        assertEquals("PROCESSING", processingRow.status)

        // 1 缺指定处理人 → 42201（不得凭空进处理中）
        assertKortex(42201) { submitService.create(cmd(initialStatus = "1")) }
        // 指定处理人不在职 → 42201
        orgPort.inactive = setOf("gone")
        assertKortex(42201) { submitService.create(cmd(initialStatus = "1", assignee = "gone")) }
        orgPort.inactive = emptySet()

        // 0 / 缺省 = 待派；2 = 建单即办结；3/99 = 建单即取消
        assertEquals("PENDING_DISPATCH", submitService.create(cmd(initialStatus = "0")).status)
        // A-10：报文自带执行人不改初始态——作为指定处理人走分派（待接单）
        val withExecutor = submitService.create(cmd(initialStatus = "0", assignee = "bob"))
        assertEquals("PENDING_ACCEPT", withExecutor.status)
        assertEquals("bob", inTx { orderRepo.requireByBusinessKey(withExecutor.businessKey) }.handlerActor)
        val closed = submitService.create(cmd(initialStatus = "2"))
        assertEquals("CLOSED", closed.status)
        assertEquals("RESOLVED", inTx { orderRepo.requireByBusinessKey(closed.businessKey) }.closeReason)
        assertTrue(inTx { orderRepo.requireByBusinessKey(closed.businessKey) }.completedAt != null)
        val cancelled = submitService.create(cmd(initialStatus = "99"))
        assertEquals("CANCELLED", cancelled.status)
        assertEquals("INVALID", inTx { orderRepo.requireByBusinessKey(cancelled.businessKey) }.closeReason)
        assertEquals(
            "OTHER",
            inTx { orderRepo.requireByBusinessKey(submitService.create(cmd(initialStatus = "3")).businessKey) }.closeReason,
        )

        // 未识别 → 待派 + 留痕（不拒单，A-10 兜底）
        assertEquals("PENDING_DISPATCH", submitService.create(cmd(initialStatus = "7")).status)
        // 六态名直传：待接单 / 待审批拒（后者只能经 PRE 审批）；空白 = 缺省
        assertEquals("PENDING_ACCEPT", submitService.create(cmd(initialStatus = "PENDING_ACCEPT")).status)
        assertEquals("PENDING_DISPATCH", submitService.create(cmd(initialStatus = " ")).status)
        assertKortex(42201) { submitService.create(cmd(initialStatus = "PENDING_APPROVAL")) }

        // 审批绑定单拒外部初始态（不得绕过 PRE 审批）
        snapshots.register("it-form", PublishConfigView(approvalKey = "it-approval-def"))
        assertKortex(42201) { submitService.create(cmd(initialStatus = "0")) }
    }

    @Test
    fun `命令幂等重放（同 idemKey 回放首结果）`() {
        seedOrg()
        snapshots.register("it-form")
        val created = createDefault()
        val bk = created.businessKey
        val first =
            commandService.execute(
                WorkOrderCommand(bk, WoAction.DISPATCH, ActorInfo("boss"), targetHandlerActor = "bob", idemKey = "idem-1"),
            )
        val replay =
            commandService.execute(
                WorkOrderCommand(bk, WoAction.DISPATCH, ActorInfo("boss"), targetHandlerActor = "bob", idemKey = "idem-1"),
            )
        assertEquals(first.eventId, replay.eventId)
        assertEquals("PENDING_DISPATCH", replay.fromStatus) // 回放首结果（from 仍是迁移前态）
        // 异摘要 → 40903
        assertKortex(40903) {
            commandService.execute(
                WorkOrderCommand(bk, WoAction.DISPATCH, ActorInfo("boss"), targetHandlerActor = "carol", idemKey = "idem-1"),
            )
        }
    }

    @Test
    fun `命令幂等回滚放行（业务失败注入后同 idemKey 重试 Proceed——abandon 语义）`() {
        // 2026-12-06 审查修复批：幂等 begin 以 REQUIRES_NEW 短事务提交 in-flight 标记，命令事务回滚时
        // 须由 afterCompletion abandon 拆除标记放行同键重试——旧底座「complete 先于业务提交」缺陷的
        // 反向回归锚（若 abandon 语义被回退，本用例的第二次 execute 即 40903/轮询挂起红）。
        seedOrg()
        snapshots.register("it-form")
        val bk = createDefault().businessKey
        val dollar = "${'$'}${'$'}"
        execSql(
            """
            CREATE OR REPLACE FUNCTION kortex_it_fail_transition_idem() RETURNS trigger AS $dollar
            BEGIN
              IF NEW.business_key = '$bk' THEN
                RAISE EXCEPTION 'INJECTED_IDEM_ROLLBACK';
              END IF;
              RETURN NEW;
            END;
            $dollar LANGUAGE plpgsql
            """.trimIndent(),
        )
        execSql(
            """
            CREATE TRIGGER trg_it_fail_transition_idem
            BEFORE INSERT ON kx_wo_transition
            FOR EACH ROW EXECUTE FUNCTION kortex_it_fail_transition_idem()
            """.trimIndent(),
        )
        val command =
            { WorkOrderCommand(bk, WoAction.DISPATCH, ActorInfo("boss"), targetHandlerActor = "bob", idemKey = "idem-rollback-1") }
        try {
            assertThrows<Exception> { commandService.execute(command()) }
        } finally {
            execSql("DROP TRIGGER IF EXISTS trg_it_fail_transition_idem ON kx_wo_transition")
            execSql("DROP FUNCTION IF EXISTS kortex_it_fail_transition_idem()")
        }
        // 同键重试：不得命中失败残留（40903 族）——须作为全新 Proceed 执行成功
        val retried = commandService.execute(command())
        assertEquals("PENDING_ACCEPT", retried.toStatus)
        assertEquals(1, countRows("SELECT COUNT(*)::text FROM kx_wo_transition WHERE business_key = ?", bk), "重试成功后迁移日志恰 1 行")
        // 全环闭合：成功后同键第三次调用 → Replay 首成功结果
        val replay = commandService.execute(command())
        assertEquals(retried.eventId, replay.eventId)
    }

    @Test
    fun `载体 A 写接管（handler 经 Port 写 + 声明即让位默认级联）`() {
        seedOrg()
        snapshots.register("it-form", PublishConfigView(dataWriteKey = "it.handler-write"))
        val created = createDefault()
        assertEquals(1, writeHandler.invoked)
        val ctx = writeHandler.lastCtx!!
        assertEquals(created.businessKey, ctx.businessKey)
        assertEquals("alice", ctx.actor.username)
        // handler 写入的行可见
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                val rs = stmt.executeQuery("SELECT note FROM wo_it_record WHERE business_key = '${created.businessKey}'")
                assertTrue(rs.next())
                assertEquals("carrier-A", rs.getString("note"))
            }
        }
    }

    @Test
    fun `载体 B 写接管（buildWriteData JSON 文本 → 变更集 → Port 落库 + ref 解析）`() {
        seedOrg()
        snapshots.register(
            "it-form-b",
            PublishConfigView(
                dataWriteScript =
                    """
                    function buildWriteData(ctx){
                      return JSON.stringify({ tables: [
                        { table: 'wo_it_record', ops: [
                          { op: 'insert', ref: 'main', cells: { note: 'B-' + ctx.businessKey } } ] },
                        { table: 'wo_it_item', ops: [
                          { op: 'insert', cells: { qty: 3, memo: 'ref' + '->' + 'X' } } ] }
                      ] });
                    }
                    """.trimIndent(),
            ),
        )
        val created = submitService.create(cmd(formKey = "it-form-b"))
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                val rs = stmt.executeQuery("SELECT note FROM wo_it_record WHERE business_key = '${created.businessKey}'")
                assertTrue(rs.next())
                assertEquals("B-" + created.businessKey, rs.getString("note"))
                val rs2 = stmt.executeQuery("SELECT qty FROM wo_it_item WHERE business_key = '${created.businessKey}'")
                assertTrue(rs2.next())
                assertEquals(3, rs2.getInt("qty"))
            }
        }
    }

    @Test
    fun `载体 B 未备案键与变更集非法（40956·40957）`() {
        seedOrg()
        snapshots.register("it-form-unknown-key", PublishConfigView(dataWriteKey = "not.registered"))
        assertKortex(40956) { submitService.create(cmd(formKey = "it-form-unknown-key")) }
        snapshots.register(
            "it-form-bad-json",
            PublishConfigView(
                dataWriteScript =
                    "function buildWriteData(ctx){ return JSON.stringify({ tables: [ { table: 't', ops: [ { op: 'nope' } ] } ] }) }",
            ),
        )
        assertKortex(40957) { submitService.create(cmd(formKey = "it-form-bad-json")) }
    }

    @Test
    fun `延期全链（申请固化审批人 → 批准改截止 + 重臂 → 42265·40991 守卫）`() {
        seedOrg()
        snapshots.register("it-form")
        val created = submitService.create(cmd(deadlineAt = OffsetDateTime.now().plusDays(1)))
        val bk = created.businessKey

        // 早于原截止 → 42265
        assertKortex(42265) { extensionService.apply(bk, OffsetDateTime.now().plusHours(2), "太近", null, ActorInfo("alice")) }
        // 无截止基准 → 42265（真实无截止单据）
        val noDeadline = createDefault()
        assertKortex(
            42265,
        ) { extensionService.apply(noDeadline.businessKey, OffsetDateTime.now().plusDays(9), "无基准", null, ActorInfo("alice")) }

        val newDeadline = OffsetDateTime.now().plusDays(3)
        val row = extensionService.apply(bk, newDeadline, "需要更多时间", null, ActorInfo("alice"))
        assertEquals("PENDING", row.status)
        // 在途唯一 → 40991
        assertKortex(40991) { extensionService.apply(bk, OffsetDateTime.now().plusDays(4), "重复", null, ActorInfo("alice")) }
        // 非固化审批人 → 40991
        assertKortex(40991) { extensionService.operate(bk, row.id, "APPROVE", null, ActorInfo("stranger")) }

        val slaBefore = slaClock.calls.count { it == "onDeadlineExtended" }
        val approved = extensionService.operate(bk, row.id, "APPROVE", "ok", ActorInfo("boss"))
        assertEquals("APPROVED", approved.status)
        // 主表 deadline 已改（第二写入口）
        val deadlineRow = inTx { orderRepo.requireByBusinessKey(bk) }
        assertEquals(
            newDeadline.toInstant().truncatedTo(ChronoUnit.SECONDS),
            deadlineRow.deadlineAt!!.toInstant().truncatedTo(ChronoUnit.SECONDS),
        )
        assertEquals(slaBefore + 1, slaClock.calls.count { it == "onDeadlineExtended" })
        // 再操作已决条目 → 40991
        assertKortex(40991) { extensionService.operate(bk, row.id, "REJECT", null, ActorInfo("boss")) }
        val list = inTx { extensionService.list(bk) }
        assertEquals(1, list.size)
    }

    @Test
    fun `可见域三面（MINE·POOL·DEPT 与越权拒）`() {
        seedOrg()
        snapshots.register("it-form")
        val a = createDefault()
        dispatchPort.outcome = WorkOrderDispatchOutcome(null, "bob", null, emptyList(), degraded = false, fallbackLevel = null)
        val b = createDefault()
        assertEquals("bob", inTx { orderRepo.requireByBusinessKey(b.businessKey) }.handlerActor)

        // MINE：申请人或处理人（b 由 alice 建单派给 bob——两人均可见，处理人∪申请人）
        val mine = visibilityService.pageByScope("MINE", "alice", null, null, 1, 50)
        assertTrue(mine.first.any { it.businessKey == a.businessKey })
        assertTrue(mine.first.any { it.businessKey == b.businessKey })
        val mineBob = visibilityService.pageByScope("MINE", "bob", null, null, 1, 50)
        assertTrue(mineBob.first.any { it.businessKey == b.businessKey })
        assertTrue(mineBob.first.none { it.businessKey == a.businessKey })

        // POOL：池成员可见池内单
        insertOrder("IT-POOL-1", "PENDING_ACCEPT", startedBy = "other")
        val poolView = visibilityService.pageByScope("POOL", "bob", null, "pool-x", 1, 50)
        // （该直插单未落池——pool_key null 不入池视图）
        assertTrue(poolView.first.none { it.businessKey == "IT-POOL-1" })

        // DEPT：主管子树
        val deptView = visibilityService.pageByScope("DEPT", "boss", null, null, 1, 50)
        assertTrue(deptView.first.any { it.businessKey == a.businessKey })
        // 非主管 → 40302
        assertKortex(40302) { visibilityService.pageByScope("DEPT", "alice", null, null, 1, 50) }
    }

    @Test
    fun `负载摘要（HANDLER 聚合 + 超期计数实时）`() {
        seedOrg()
        snapshots.register("it-form")
        dispatchPort.outcome = null // 前序测试端口状态复位（跨用例共享 context——显式归零）
        val overdue = submitService.create(cmd(main = buildJsonObject { put("note", "o1") }, deadlineAt = OffsetDateTime.now().plusDays(1)))
        dispatchPort.outcome = WorkOrderDispatchOutcome(null, "load-bob", null, emptyList(), degraded = false, fallbackLevel = null)
        submitService.create(cmd(main = buildJsonObject { put("note", "o2") }))
        // 时间流逝模拟：直改 deadline_at 为过去（建单面 42264 守卫不让过去时刻——超期面 = SLA 投影口径）
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute(
                    "UPDATE kx_work_order SET deadline_at = now() - interval '2 days' WHERE business_key = '${overdue.businessKey}'",
                )
            }
        }
        val summary = visibilityService.loadSummary("HANDLER", null)
        val bob = summary.first { it.key == "load-bob" }
        assertEquals(1L, bob.openCount)
        assertEquals(0L, bob.overdueCount) // load-bob 的单无截止
        val unassigned = summary.first { it.key == "" }
        assertTrue(unassigned.openCount >= 1)
        assertTrue(unassigned.overdueCount >= 1) // 超期标记（deadline 已过且非终态）
    }

    @Test
    fun `终态拒改与未知 scope（40901·42201）`() {
        seedOrg()
        snapshots.register("it-form")
        val created = createDefault()
        val bk = created.businessKey
        commandService.execute(WorkOrderCommand(bk, WoAction.CANCEL, ActorInfo("alice"), reason = "作废", closeReason = "INVALID"))
        assertKortex(40901) { submitService.update(cmd(businessKey = bk)) }
        assertKortex(42201) { visibilityService.pageByScope("WRONG", "alice", null, null, 1, 20) }
    }

    @Test
    fun `非池成员认领拒绝 + 空 handler 空池不可接单`() {
        seedOrg()
        snapshots.register("it-form")
        val created = createDefault()
        // 未派单直接 ACCEPT（无 handler 无池——迁移表外）→ 40901；落池后非成员认领 → 40302
        assertKortex(40901) { commandService.execute(WorkOrderCommand(created.businessKey, WoAction.ACCEPT, ActorInfo("bob"))) }
        commandService.execute(WorkOrderCommand(created.businessKey, WoAction.DISPATCH, ActorInfo("boss"), targetPoolKey = "pool-x"))
        assertKortex(40302) { commandService.execute(WorkOrderCommand(created.businessKey, WoAction.ACCEPT, ActorInfo("stranger"))) }
    }

    @Test
    fun `三键链（默认值填充 → 计算重算覆写 → 校验拒绝与通过双路 + 计算降级）`() {
        seedOrg()
        // 三键表单：region 默认值 / region_len 计算引用默认值结果 / qty×total 计算覆写 / amount 校验
        snapshots.register(
            "script-form",
            fields =
                listOf(
                    SnapshotFieldView(
                        "region",
                        "区域",
                        "string",
                        "text-input",
                        extJson =
                            buildJsonObject {
                                put(RuntimeScriptKeys.DEFAULT_VALUE, "function evaluate(ctx){ return '华东' }")
                            },
                    ),
                    SnapshotFieldView(
                        "region_len",
                        "区域长度",
                        "integer",
                        "number-input",
                        extJson =
                            buildJsonObject {
                                put(RuntimeScriptKeys.COMPUTE, "function evaluate(ctx){ return ctx.region ? ctx.region.length : 0 }")
                            },
                    ),
                    SnapshotFieldView("qty", "数量", "integer", "number-input"),
                    SnapshotFieldView(
                        "total",
                        "合计",
                        "integer",
                        "number-input",
                        extJson =
                            buildJsonObject {
                                put(RuntimeScriptKeys.COMPUTE, "function evaluate(ctx){ return ctx.qty * 2 }")
                            },
                    ),
                    SnapshotFieldView(
                        "amount",
                        "金额",
                        "decimal",
                        "number-input",
                        extJson =
                            buildJsonObject {
                                put(
                                    RuntimeScriptKeys.VALIDATE,
                                    "function evaluate(ctx){ if (ctx.amount > 100) throw new KxError('form.amount.range', '超标'); return true }",
                                )
                            },
                    ),
                ),
            bindings =
                listOf(
                    BindingView("region", "wo_it_record", "region"),
                    BindingView("region_len", "wo_it_record", "region_len"),
                    BindingView("qty", "wo_it_record", "qty"),
                    BindingView("total", "wo_it_record", "total"),
                    BindingView("amount", "wo_it_record", "amount"),
                ),
        )
        // ① 通过路：region 空字段默认值填充；total=999 客户端值被重算覆写为 14；region_len 级联引用填充值
        val created =
            submitService.create(
                cmd(
                    formKey = "script-form",
                    main =
                        buildJsonObject {
                            put("qty", 7)
                            put("total", 999)
                            put("amount", 50.0)
                        },
                ),
            )
        val detail = queryService.detail(created.businessKey, null, "alice")
        assertEquals("华东", (detail.payload["region"] as JsonPrimitive).content)
        assertEquals(2L, (detail.payload["region_len"] as JsonPrimitive).longOrNull)
        assertEquals(7L, (detail.payload["qty"] as JsonPrimitive).longOrNull)
        assertEquals(14L, (detail.payload["total"] as JsonPrimitive).longOrNull)
        // ② 校验拒绝路：KxError messageKey 透出 42296
        val ex =
            assertThrows<KortexException> {
                submitService.create(
                    cmd(
                        formKey = "script-form",
                        main =
                            buildJsonObject {
                                put("qty", 1)
                                put("amount", 200.0)
                            },
                    ),
                )
            }
        assertEquals(42296, ex.errorCode.code)
        assertTrue(ex.message!!.contains("form.amount.range"))
        // ③ 计算降级路：compute 抛无前缀异常 → 字段 null + 提交成功（不炸管线）
        snapshots.register(
            "degrade-form",
            fields =
                listOf(
                    SnapshotFieldView(
                        "broken",
                        "坏计算",
                        "integer",
                        "number-input",
                        extJson =
                            buildJsonObject {
                                put(RuntimeScriptKeys.COMPUTE, "function evaluate(ctx){ throw new Error('boom') }")
                            },
                    ),
                    SnapshotFieldView("note", "备注", "string", "text-input"),
                ),
            bindings =
                listOf(
                    BindingView("broken", "wo_it_record", "total"),
                    BindingView("note", "wo_it_record", "note"),
                ),
        )
        val degraded =
            submitService.create(
                cmd(
                    formKey = "degrade-form",
                    main =
                        buildJsonObject {
                            put("note", "降级单")
                        },
                ),
            )
        val degradedDetail = queryService.detail(degraded.businessKey, null, "alice")
        assertEquals(JsonNull, degradedDetail.payload["broken"])
        assertEquals("降级单", (degradedDetail.payload["note"] as JsonPrimitive).content)
    }

    /** 绕过服务面直接读 PG 真值（事务回滚取证用——不能用仓储，仓储自身可能参与同一事务） */
    private fun scalar(
        sql: String,
        vararg args: String,
    ): String? =
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                args.forEachIndexed { i, v -> ps.setString(i + 1, v) }
                ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
            }
        }

    private fun countRows(
        sql: String,
        vararg args: String,
    ): Int = scalar(sql, *args)?.toInt() ?: 0

    private fun execSql(sql: String) {
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt -> stmt.execute(sql) }
        }
    }

    /** 测试体直用 Exposed 读的事务包装（服务面自带 @Transactional——测试面直读需自开） */
    private fun <T> inTx(block: () -> T): T = transaction { block() }

    /** 直插指定前置态（审批/池视图构造——服务面无此入口，测试自开事务） */
    private fun insertOrder(
        businessKey: String,
        status: String,
        startedBy: String = "alice",
    ) = inTx {
        orderRepo.insert(
            businessKey = businessKey,
            formKey = "it-form",
            formVersion = 1,
            woTypeCode = "030101",
            deptCode = "D1",
            deptName = "一部",
            title = null,
            description = null,
            priority = "NORMAL",
            startedBy = startedBy,
            startedByName = null,
            sourceChannel = "APP",
            sourceSystem = null,
            deadlineAt = null,
            longitude = null,
            latitude = null,
            status = status,
            actor = startedBy,
            now = OffsetDateTime.now(),
        )
        Unit
    }

    private fun assertKortex(
        code: Int,
        block: () -> Unit,
    ) {
        val ex = assertThrows<KortexException>(block)
        assertEquals(code, ex.errorCode.code)
    }
}
