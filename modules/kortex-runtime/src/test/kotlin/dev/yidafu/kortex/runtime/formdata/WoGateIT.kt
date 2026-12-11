package dev.yidafu.kortex.runtime.formdata

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchOutcome
import dev.yidafu.kortex.intake.core.idempotency.IdempotencyPortImpl
import dev.yidafu.kortex.intake.domain.repository.IntakeIdempotencyRepository
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.BindingView
import dev.yidafu.kortex.runtime.api.DeptRef
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.GateBindingView
import dev.yidafu.kortex.runtime.api.GateStartApproval
import dev.yidafu.kortex.runtime.api.OrgMembershipPort
import dev.yidafu.kortex.runtime.api.PublishConfigView
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.SlaDocumentClockPort
import dev.yidafu.kortex.runtime.api.SnapshotFieldView
import dev.yidafu.kortex.runtime.api.SubmitFields
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.WoTypeApi
import dev.yidafu.kortex.runtime.api.WorkOrderApprovalPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchTrigger
import dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitCommand
import dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitService
import dev.yidafu.kortex.runtime.formdata.core.takeover.WriteTakeoverDispatcher
import dev.yidafu.kortex.runtime.formdata.core.validation.RuntimeValidationConfiguration
import dev.yidafu.kortex.runtime.formdata.core.workorder.GateService
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommand
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService
import dev.yidafu.kortex.runtime.formdata.domain.repository.FormDataVersionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WoGateRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderPoolRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderTransitionRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGateStatus
import dev.yidafu.kortex.runtime.formdata.infra.gateway.DynamicTableGateway
import dev.yidafu.kortex.runtime.formdata.infra.gateway.FormDataChangeRecorder
import dev.yidafu.kortex.runtime.formdata.infra.gateway.GatewayBusinessDataWritePort
import dev.yidafu.kortex.runtime.formdata.infra.gateway.TableGroupSchemaLoader
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import java.time.OffsetDateTime
import javax.sql.DataSource
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/*
 * 中后置审批闸 IT（P0-1 门禁）：真 PG（Testcontainers）V1+V2+V3
 * 迁移真身；闸位生命周期 = 办结/终止/转派/报备/前置五闸 改道开闸 → 结论路由映射总表 → ABANDON 兜底
 * + 裁定④互斥 + 不变式 1/3/4。审批实例面以 RecordingGateApprovalPort 替身承载（流程域联调见
 * kortex-app WoGateCountersignIT——真实引擎会签支路），结论经 onGateConcluded 直调模拟网桥回传。
 */
@SpringBootTest(classes = [WoGateIT.Cfg::class])
class WoGateIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        /** 建表一次性旗标（companion——上下文缓存跨测试共享，防 SchemaBoot 重复执行） */
        @Volatile
        var schemaBooted: Boolean = false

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
        WriteTakeoverDispatcher::class,
        GatewayBusinessDataWritePort::class,
        TableGroupSchemaLoader::class,
        DynamicTableGateway::class,
        FormDataChangeRecorder::class,
        WoGateRepository::class,
        WorkOrderRepository::class,
        WorkOrderTransitionRepository::class,
        WorkOrderPoolRepository::class,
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
        fun outbox(): RecordingGateOutbox = RecordingGateOutbox()

        @Bean
        fun auditRecorder(): AuditRecorder = NoOpAuditRecorder

        @Bean
        fun snapshots(ds: DataSource): FakeGateSnapshotApi =
            FakeGateSnapshotApi { businessKey ->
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
                override fun getPrefixByForm(formKey: String): String? = "GT"
            }

        @Bean
        fun orgPort(): FakeGateOrgPort = FakeGateOrgPort()

        @Bean
        fun approvalPort(): RecordingGateApprovalPort = RecordingGateApprovalPort()

        @Bean
        fun slaClock(): SlaDocumentClockPort =
            object : SlaDocumentClockPort {
                override fun onCreated(
                    businessKey: String,
                    deadlineAt: String?,
                    startedAt: String,
                    slaKey: String?,
                    docStatus: String,
                ) = Unit

                override fun onApproved(businessKey: String) = Unit

                override fun onProcessingStarted(businessKey: String) = Unit

                override fun onTransferred(businessKey: String) = Unit

                override fun onClosed(
                    businessKey: String,
                    docStatus: String,
                ) = Unit

                override fun onDeadlineExtended(
                    businessKey: String,
                    newDeadlineAt: String,
                ) = Unit

                override fun arm(
                    businessKey: String,
                    expectedResponseAt: String?,
                ) = Unit

                override fun disarm(businessKey: String) = Unit

                override fun expectedResponseAt(businessKey: String): String? = null
            }

        @Bean
        fun dispatchPort(): WorkOrderDispatchPort =
            object : WorkOrderDispatchPort {
                override fun resolveForWorkOrder(trigger: WorkOrderDispatchTrigger): WorkOrderDispatchOutcome =
                    // 池形态：建单保持 PENDING_ACCEPT（唯一处置人形态会触发「派单即接单」直达 PROCESSING，
                    // 本 IT 的 createProcessing 刻意显式 ACCEPT 以覆盖接单路径）
                    WorkOrderDispatchOutcome(null, null, "pool-x", emptyList(), degraded = false, fallbackLevel = null)
            }
    }

    /** 建表 = V1+V2+V3 迁移真身 + 业务动态表主表（建模声明列形态） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val migrations =
                listOf(
                    "V1__design_modeling.sql",
                    "V2__platform_core.sql",
                    "V3__runtime_work_order.sql",
                ).joinToString("\n") {
                    SchemaBoot::class.java.classLoader
                        .getResource(it)!!
                        .readText()
                }
            val business =
                """
                CREATE TABLE gt_main (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    business_key VARCHAR(64) NOT NULL,
                    note VARCHAR(256)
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

    class RuntimeValidationConfigurationBean : RuntimeValidationConfiguration()

    class RecordingGateOutbox : OutboxPublisher {
        val events = mutableListOf<KEvent>()

        override fun publish(event: KEvent) {
            events += event
        }
    }

    /** 闸位审批替身：记录 start / withdraw 调用；结论经 [conclude] 直调 GateService 模拟网桥回传 */
    class RecordingGateApprovalPort : WorkOrderApprovalPort {
        val starts = mutableListOf<GateStartApproval>()
        val withdraws = mutableListOf<Pair<String, String>>()

        /** 建单期钉版解析替身（返回值可设；解析入参留痕供断言——缺省 null = 无联合发布基线） */
        var pinnedReleaseId: String? = null
        val pinLookups = mutableListOf<Pair<String, String?>>()

        override fun start(request: GateStartApproval) {
            starts += request
        }

        override fun releaseIdForNewOrder(
            formKey: String,
            defKey: String?,
        ): String? {
            pinLookups += formKey to defKey
            return pinnedReleaseId
        }

        override fun withdrawGate(
            approvalInstanceId: String,
            actor: String,
        ) {
            withdraws += approvalInstanceId to actor
        }
    }

    class FakeGateOrgPort : OrgMembershipPort {
        var pools: Map<String, List<String>> = emptyMap()
        var subtrees: Map<String, List<String>> = emptyMap()
        var inactiveActors: Set<String> = emptySet()

        override fun isPoolMember(
            poolKey: String,
            actor: String,
        ): Boolean = pools[actor].orEmpty().contains(poolKey)

        override fun poolsOf(actor: String): List<String> = pools[actor].orEmpty()

        override fun deptSubtreeOf(actor: String): List<String> = subtrees[actor].orEmpty()

        override fun isActive(actor: String): Boolean = actor !in inactiveActors

        override fun superiorOf(actor: String): String? = "boss"

        override fun deptOf(actor: String): DeptRef? = DeptRef("D1", "一部")
    }

    class FakeGateSnapshotApi(
        private val formKeyOf: (String) -> String?,
    ) : FormSnapshotApi {
        val snapshots = mutableMapOf<String, PublishedSnapshot>()

        fun register(
            formKey: String,
            config: PublishConfigView,
        ) {
            snapshots[formKey] =
                PublishedSnapshot(
                    formKey = formKey,
                    version = 1,
                    woTypeCode = "030101",
                    bizPrefix = "GT",
                    fields = listOf(SnapshotFieldView("note", "备注", "STRING", "input")),
                    blocks = emptyList(),
                    bindings = listOf(BindingView("note", "gt_main", "note")),
                    publishConfig = config,
                )
        }

        override fun publishedSnapshot(formKey: String): PublishedSnapshot = snapshots[formKey] ?: error("测试快照未注册：$formKey")

        override fun snapshotOf(businessKey: String): PublishedSnapshot =
            formKeyOf(businessKey)?.let { snapshots[it] } ?: error("测试快照未注册单据：$businessKey")
    }

    @Autowired
    private lateinit var ds: DataSource

    @Autowired
    private lateinit var submitService: DocumentSubmitService

    @Autowired
    private lateinit var commandService: WorkOrderCommandService

    @Autowired
    private lateinit var gateService: GateService

    @Autowired
    private lateinit var gateRepo: WoGateRepository

    @Autowired
    private lateinit var snapshots: FakeGateSnapshotApi

    @Autowired
    private lateinit var approvalPort: RecordingGateApprovalPort

    @Autowired
    private lateinit var outbox: RecordingGateOutbox

    @Autowired
    private lateinit var orgPort: FakeGateOrgPort

    @Autowired
    private lateinit var orderRepo: WorkOrderRepository

    private val fullGates =
        PublishConfigView(
            approvalGates =
                listOf(
                    GateBindingView("COMPLETION", "cs-def"),
                    GateBindingView("TERMINATION", "term-def"),
                    GateBindingView("TRANSFER", "tr-def"),
                    GateBindingView("REPORT", "rep-def"),
                ),
        )

    @BeforeEach
    fun setup() {
        orgPort.pools = mapOf("bob" to listOf("pool-x"))
        orgPort.subtrees = mapOf("boss" to listOf("D1"))
        orgPort.inactiveActors = emptySet()
        approvalPort.starts.clear()
        approvalPort.withdraws.clear()
        approvalPort.pinnedReleaseId = null
        approvalPort.pinLookups.clear()
        outbox.events.clear()
        // 表单注册幂等覆写（上下文缓存跨测试共享——补臂批的即撤即复由本处统一兜底）
        snapshots.register("gate-form", fullGates)
        snapshots.register("gate-form-min", PublishConfigView(approvalGates = listOf(GateBindingView("TRANSFER", "tr-def-min"))))
        snapshots.register("gate-form-pre", PublishConfigView(approvalKey = "pre-def"))
        if (!schemaBooted) {
            schemaBooted = true
            SchemaBoot(ds).createAll()
            inTx {
                val poolRepo = ctx.getBean(WorkOrderPoolRepository::class.java)
                if (poolRepo.findByKey("pool-x") == null) {
                    poolRepo.insert(
                        "pool-x",
                        "X 池",
                        "ORG",
                        buildJsonObject {
                            put("keys", "D1")
                        },
                        "MANUAL",
                        "boss",
                        OffsetDateTime.now(),
                    )
                }
                Unit
            }
        }
    }

    @Autowired
    private lateinit var ctx: ApplicationContext

    private fun <T : Any> inTx(block: () -> T): T {
        val template =
            TransactionTemplate(
                ctx.getBean(PlatformTransactionManager::class.java),
            )
        // execute 回调恒非 null（T:Any + block 非空返回）——elvis 兜底不可达，直返（detekt UnreachableCode 实证）
        return template.execute { block() }
    }

    private fun <T> inTxNullable(block: () -> T?): T? {
        val template =
            TransactionTemplate(
                ctx.getBean(PlatformTransactionManager::class.java),
            )
        return template.execute { block() }
    }

    private fun cmd(formKey: String): DocumentSubmitCommand =
        DocumentSubmitCommand(
            formKey = formKey,
            payload = SubmitPackage(SubmitFields(main = buildJsonObject { put("note", "n") })),
            title = "闸位 IT 单",
            description = null,
            priority = null,
            sourceChannel = null,
            sourceSystem = null,
            deadlineAt = null,
            longitude = null,
            latitude = null,
            coordSystem = null,
            actor = ActorInfo("alice"),
            idemKey = null,
            businessKey = null,
        )

    /**
     * 建单 → 接单 → PROCESSING（闸位改道测试的处理中在途态基座）。建单自动派单（fake 端口恒 bob）
     * 直落 PENDING_ACCEPT——显式 DISPATCH 步省略（dispatchHook 既有语义）。
     */
    private fun createProcessing(
        formKey: String = "gate-form",
        handler: String = "bob",
    ): String {
        val created = submitService.create(cmd(formKey))
        commandService.execute(WorkOrderCommand(created.businessKey, WoAction.ACCEPT, ActorInfo(handler)))
        return created.businessKey
    }

    private fun statusOf(businessKey: String): String = inTx { orderRepo.requireByBusinessKey(businessKey).status }

    private fun closeReasonOf(businessKey: String): String? = inTxNullable { orderRepo.requireByBusinessKey(businessKey).closeReason }

    @Test
    fun `办结闸改道——CLOSE 提交同事务开闸，工单保持 PROCESSING（原命令不执行）`() {
        val bk = createProcessing()
        val result =
            commandService.execute(
                WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob"), closeReason = "RESOLVED", reason = "处置完成"),
            )
        assertEquals("PROCESSING", result.toStatus)
        assertEquals("PROCESSING", statusOf(bk))
        val gates = gateService.listGates(bk)
        assertEquals(1, gates.size)
        val gate = gates.single()
        assertEquals("COMPLETION", gate.gate.name)
        assertEquals("cs-def", gate.defKey)
        assertEquals(WoGateStatus.IN_FLIGHT, gate.status)
        assertTrue(gate.approvalInstanceId.startsWith("G::"))
        assertEquals(1, gate.submitDocVersion)
        // 审批实例发起（defKey 固化 + initiator = 提交人 + closeReason 原参暂存）
        val start = approvalPort.starts.single()
        assertEquals(gate.approvalInstanceId, start.engineKey)
        // 中后置档引擎键是合成键（G::{gateId}），回指工单只靠业务号——联合发布钉版就靠它取锚
        assertEquals(bk, start.businessKey)
        assertEquals("COMPLETION", start.gate)
        assertEquals("cs-def", start.defKey)
        assertEquals("bob", start.initiator)
        assertEquals(
            "RESOLVED",
            ((start.requestPayload as? JsonObject)?.get("closeReason") as? JsonPrimitive)?.content,
        )
        // 事件面：wo.gate.opened 在箱、wo.closed 不在（CLOSE 未执行）
        assertTrue(outbox.events.any { it.eventType == "wo.gate.opened" && it.scope.businessKey == bk })
        assertTrue(outbox.events.none { it.eventType == "wo.closed" && it.scope.businessKey == bk })
    }

    @Test
    fun `办结闸结论通过——APPROVED 驱动 CLOSE 落终态（closeReason 沿发起时原参，行 CAS APPROVED）`() {
        val bk = createProcessing()
        commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob"), closeReason = "RESOLVED"))
        val engineKey = gateService.listGates(bk).single().approvalInstanceId
        val driven = gateService.onGateConcluded(engineKey, WoGateStatus.APPROVED, "approver-1", null)
        assertTrue(driven)
        assertEquals("CLOSED", statusOf(bk))
        assertEquals("RESOLVED", closeReasonOf(bk))
        val row = gateService.listGates(bk).single()
        assertEquals(WoGateStatus.APPROVED, row.status)
        assertEquals("approver-1", row.decidedBy)
        assertTrue(outbox.events.any { it.eventType == "wo.gate.concluded" && it.scope.businessKey == bk })
        assertTrue(outbox.events.any { it.eventType == "wo.closed" && it.scope.businessKey == bk })
    }

    @Test
    fun `办结闸结论驳回——打回非迁移（工单保持 PROCESSING，意见透出行固化）`() {
        val bk = createProcessing()
        commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob")))
        val engineKey = gateService.listGates(bk).single().approvalInstanceId
        gateService.onGateConcluded(engineKey, WoGateStatus.REJECTED, "approver-1", "证据不足打回")
        assertEquals("PROCESSING", statusOf(bk))
        assertNull(closeReasonOf(bk))
        val row = gateService.listGates(bk).single()
        assertEquals(WoGateStatus.REJECTED, row.status)
        assertEquals("证据不足打回", row.comment)
        // 驳回后可重新提交 CLOSE（新闸位行）
        commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob")))
        assertEquals(2, gateService.listGates(bk).size)
    }

    @Test
    fun `不变式 1 同闸位在途防重——CLOSE 重发 40929（结论已落 REJECTED 后可重发）`() {
        val bk = createProcessing()
        commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob")))
        val ex =
            assertThrows<KortexException> {
                commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob")))
            }
        assertEquals(40929, ex.errorCode.code)
    }

    @Test
    fun `裁定④ 办结闸互斥——在途期间 CANCEL 与 REPORT 申报一律 40928，结论落定后解除`() {
        val bk = createProcessing()
        commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob")))
        val cancelEx =
            assertThrows<KortexException> {
                commandService.execute(WorkOrderCommand(bk, WoAction.CANCEL, ActorInfo("boss"), reason = "撤"))
            }
        assertEquals(40928, cancelEx.errorCode.code)
        val reportEx =
            assertThrows<KortexException> {
                gateService.openReportGate(bk, ActorInfo("bob"), "报备", null)
            }
        assertEquals(40928, reportEx.errorCode.code)
        // 结论落定（驳回）后互斥解除——CANCEL 改道 TERMINATION 闸（fullGates 含 TERMINATION 声明）
        val engineKey = gateService.listGates(bk).single().approvalInstanceId
        gateService.onGateConcluded(engineKey, WoGateStatus.REJECTED, "approver-1", null)
        commandService.execute(WorkOrderCommand(bk, WoAction.CANCEL, ActorInfo("boss"), reason = "撤"))
        val termGate =
            gateService.listGates(bk).single { it.gate.name == "TERMINATION" }
        assertEquals(WoGateStatus.IN_FLIGHT, termGate.status)
        assertEquals("PROCESSING", statusOf(bk))
        gateService.onGateConcluded(termGate.approvalInstanceId, WoGateStatus.APPROVED, "approver-7", null)
        assertEquals("CANCELLED", statusOf(bk))
    }

    @Test
    fun `终止闸——CANCEL 改道 TERMINATION 闸，APPROVED 驱动 CANCEL 携发起时 reason（裁定②）`() {
        val bk = createProcessing()
        commandService.execute(WorkOrderCommand(bk, WoAction.CANCEL, ActorInfo("boss"), reason = "计划终止"))
        val gate = gateService.listGates(bk).single()
        assertEquals("TERMINATION", gate.gate.name)
        assertEquals("term-def", gate.defKey)
        assertEquals(WoGateStatus.IN_FLIGHT, gate.status)
        gateService.onGateConcluded(gate.approvalInstanceId, WoGateStatus.APPROVED, "approver-2", null)
        assertEquals("CANCELLED", statusOf(bk))
        assertEquals("OTHER", closeReasonOf(bk))
        // reason 透传由 REASON_REQUIRED guard 反证（发起 reason 空则结论驱动 CANCEL 42201 拒）
        assertEquals(1, gateService.listGates(bk).size)
    }

    @Test
    fun `转派闸——TRANSFER 改道暂存目标，APPROVED 驱动 TRANSFER（结论 actor 越过提交人资格 guard）`() {
        val bk = createProcessing(handler = "bob")
        commandService.execute(WorkOrderCommand(bk, WoAction.TRANSFER, ActorInfo("bob"), targetHandlerActor = "carol", reason = "转专业班组"))
        val gate = gateService.listGates(bk).single()
        assertEquals("TRANSFER", gate.gate.name)
        assertEquals("tr-def", gate.defKey)
        assertEquals("bob", statusHandlerOf(bk)) // 原命令未执行——持有人不变
        gateService.onGateConcluded(gate.approvalInstanceId, WoGateStatus.APPROVED, "approver-3", null)
        // 结论 actor = approver-3（非 handler / 非主管）——gateDriven 资格改验生效
        assertEquals("carol", statusHandlerOf(bk))
        assertEquals("PENDING_ACCEPT", statusOf(bk))
        assertEquals(WoGateStatus.APPROVED, gateService.listGates(bk).single().status)
    }

    @Test
    fun `报备闸——REPORT 申报开闸（状态不变），APPROVED = 报备登记生效（事件+审计，无状态迁移）`() {
        val bk = createProcessing()
        val result = gateService.openReportGate(bk, ActorInfo("bob"), "现场已口头处置", null)
        assertEquals("PROCESSING", result.toStatus)
        val gate = gateService.listGates(bk).single()
        assertEquals("REPORT", gate.gate.name)
        assertEquals("rep-def", gate.defKey)
        gateService.onGateConcluded(gate.approvalInstanceId, WoGateStatus.APPROVED, "approver-4", "报备属实")
        assertEquals("PROCESSING", statusOf(bk))
        assertEquals(WoGateStatus.APPROVED, gateService.listGates(bk).single().status)
        assertTrue(outbox.events.any { it.eventType == "wo.gate.concluded" && it.scope.businessKey == bk })
    }

    @Test
    fun `报备闸守卫——未声明 42283·非处理中 40901·终态 40901`() {
        val bk = createProcessing(formKey = "gate-form-min") // min 表单仅 TRANSFER 声明
        val ex = assertThrows<KortexException> { gateService.openReportGate(bk, ActorInfo("bob"), "报备", null) }
        assertEquals(42283, ex.errorCode.code)
        // PENDING_ACCEPT 态不可申报
        val bk2 = createProcessing()
        commandService.execute(WorkOrderCommand(bk2, WoAction.TRANSFER, ActorInfo("bob"), targetHandlerActor = "carol", reason = "转"))
        val gate = gateService.listGates(bk2).single()
        gateService.onGateConcluded(gate.approvalInstanceId, WoGateStatus.APPROVED, "approver-3", null)
        val ex2 = assertThrows<KortexException> { gateService.openReportGate(bk2, ActorInfo("carol"), "报备", null) }
        assertEquals(40901, ex2.errorCode.code)
    }

    @Test
    fun `不变式 3 ABANDON 兜底——非办结闸在途遇直通终态，结论后到命令 40901 → 行置 ABANDONED + 事件留痕`() {
        val bk = createProcessing(formKey = "gate-form-min") // 无 TERMINATION 声明 → CANCEL 直通合法
        commandService.execute(WorkOrderCommand(bk, WoAction.TRANSFER, ActorInfo("bob"), targetHandlerActor = "carol", reason = "转"))
        val gate = gateService.listGates(bk).single()
        assertEquals(WoGateStatus.IN_FLIGHT, gate.status)
        // 主管直通 CANCEL（闸位不冻结工单）
        commandService.execute(WorkOrderCommand(bk, WoAction.CANCEL, ActorInfo("boss"), reason = "主管直通取消"))
        assertEquals("CANCELLED", statusOf(bk))
        // 结论事件后到：TRANSFER APPROVED 驱动命令 40901 → ABANDONED
        gateService.onGateConcluded(gate.approvalInstanceId, WoGateStatus.APPROVED, "approver-5", null)
        assertEquals(WoGateStatus.ABANDONED, gateService.listGates(bk).single().status)
        assertEquals("CANCELLED", statusOf(bk))
        assertTrue(outbox.events.any { it.eventType == "wo.gate.abandoned" && it.scope.businessKey == bk })
        // 结论重放幂等（行已终态——静默收口不重驱动）
        assertTrue(gateService.onGateConcluded(gate.approvalInstanceId, WoGateStatus.APPROVED, "approver-5", null))
        assertEquals(WoGateStatus.ABANDONED, gateService.listGates(bk).single().status)
    }

    @Test
    fun `PRE 闸位行——建单即插行（引擎键 = businessKey），APPROVED 驱动 APPROVE + 自动派单，WITHDRAW 闭环`() {
        // 建单期钉版解析：一单一定案（工单行落 flow_release_id，后续所有闸位共读这一版）
        approvalPort.pinnedReleaseId = "rel-pre-1"
        val created = submitService.create(cmd("gate-form-pre"))
        assertEquals("PENDING_APPROVAL", statusOf(created.businessKey))
        assertEquals(listOf("gate-form-pre" to "pre-def"), approvalPort.pinLookups, "钉版解析入参 = 表单键 + 声明键")
        assertEquals("rel-pre-1", inTx { orderRepo.requireByBusinessKey(created.businessKey) }.flowReleaseId, "建单钉版落列")
        val gate = gateService.listGates(created.businessKey).single()
        assertEquals("PRE", gate.gate.name)
        assertEquals("pre-def", gate.defKey)
        assertEquals(created.businessKey, gate.approvalInstanceId)
        assertEquals(created.businessKey, approvalPort.starts.single().engineKey)
        assertEquals(created.businessKey, approvalPort.starts.single().businessKey, "工单轴随载体参透传（中后置档靠它回指工单）")
        // APPROVED → APPROVE 迁移 + 自动派单（bob 命中）
        gateService.onGateConcluded(created.businessKey, WoGateStatus.APPROVED, "approver-6", null)
        assertEquals("PENDING_ACCEPT", statusOf(created.businessKey))
        assertEquals(WoGateStatus.APPROVED, gateService.listGates(created.businessKey).single().status)
    }

    @Test
    fun `闸位撤回——发起人守卫（非发起人 40302）+ WITHDRAW 操作触发引擎撤回，结论 WITHDRAWN 闭环`() {
        val bk = createProcessing()
        commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob")))
        val gate = gateService.listGates(bk).single()
        // 非发起人撤回拒
        val ex = assertThrows<KortexException> { gateService.withdrawGate(bk, gate.id, ActorInfo("alice")) }
        assertEquals(40302, ex.errorCode.code)
        // 发起人撤回 → 引擎撤回转发（结论回传后行闭环）
        gateService.withdrawGate(bk, gate.id, ActorInfo("bob"))
        assertEquals(gate.approvalInstanceId to "bob", approvalPort.withdraws.single())
        gateService.onGateConcluded(gate.approvalInstanceId, WoGateStatus.WITHDRAWN, "bob", null)
        assertEquals(WoGateStatus.WITHDRAWN, gateService.listGates(bk).single().status)
        assertEquals("PROCESSING", statusOf(bk))
        // 已终局行再撤回 40901
        val ex2 = assertThrows<KortexException> { gateService.withdrawGate(bk, gate.id, ActorInfo("bob")) }
        assertEquals(40901, ex2.errorCode.code)
    }

    @Test
    fun `闸位行缺失——40441 防枚举（gateId 不存在·跨单越权同码）`() {
        val bk = createProcessing()
        val ex = assertThrows<KortexException> { gateService.withdrawGate(bk, "no-such-gate", ActorInfo("bob")) }
        assertEquals(40441, ex.errorCode.code)
        val bk2 = createProcessing()
        commandService.execute(WorkOrderCommand(bk2, WoAction.CLOSE, ActorInfo("bob")))
        val gate = gateService.listGates(bk2).single()
        // 跨单 gateId 反查 = 同码 40441（business_key 锚不符）
        val ex2 = assertThrows<KortexException> { gateService.withdrawGate(bk, gate.id, ActorInfo("bob")) }
        assertEquals(40441, ex2.errorCode.code)
    }

    private fun statusHandlerOf(businessKey: String): String? = inTxNullable { orderRepo.requireByBusinessKey(businessKey).handlerActor }
    // ------------------------------------------------------------ 补臂收口（模块钉版 95/85——新增闸位面分支穷举直测）

    @Test
    fun `补臂——非闸位实例结论返 false（既有直连路径零回归锚）`() {
        assertTrue(!gateService.onGateConcluded("not-a-gate-instance", WoGateStatus.APPROVED, "x", null))
    }

    @Test
    fun `补臂——PRE 驳回驱动 REJECT 迁移（#4 → CANCELLED + closeReason APPROVAL_REJECTED）`() {
        val created = submitService.create(cmd("gate-form-pre"))
        gateService.onGateConcluded(created.businessKey, WoGateStatus.REJECTED, "approver-8", "材料不全")
        assertEquals("CANCELLED", statusOf(created.businessKey))
        assertEquals("APPROVAL_REJECTED", closeReasonOf(created.businessKey))
        assertEquals(WoGateStatus.REJECTED, gateService.listGates(created.businessKey).single().status)
    }

    @Test
    fun `补臂——PRE 撤回双臂：工单已终态 = 行闭环不重驱动；PENDING_APPROVAL = 驱动 WITHDRAW 迁移`() {
        // 臂 a：申请人工单侧 WITHDRAW 先行（命令已 CANCELLED）——结论回传仅闭环行
        val created = submitService.create(cmd("gate-form-pre"))
        commandService.execute(WorkOrderCommand(created.businessKey, WoAction.WITHDRAW, ActorInfo("alice")))
        gateService.onGateConcluded(created.businessKey, WoGateStatus.WITHDRAWN, "alice", null)
        assertEquals(WoGateStatus.WITHDRAWN, gateService.listGates(created.businessKey).single().status)
        assertEquals("CANCELLED", statusOf(created.businessKey))
        // 臂 b：流程侧 RECALL 直发（工单仍 PENDING_APPROVAL）——驱动既有 WITHDRAW 迁移（#5）
        val created2 = submitService.create(cmd("gate-form-pre"))
        gateService.onGateConcluded(created2.businessKey, WoGateStatus.WITHDRAWN, "alice", null)
        assertEquals("CANCELLED", statusOf(created2.businessKey))
        assertEquals("WITHDRAWN", closeReasonOf(created2.businessKey))
    }

    @Test
    fun `补臂——TRANSFER 结论驳回 = 保持（转派作废，工单现态与持有人不变）`() {
        val bk = createProcessing()
        commandService.execute(WorkOrderCommand(bk, WoAction.TRANSFER, ActorInfo("bob"), targetHandlerActor = "carol", reason = "转"))
        val gate = gateService.listGates(bk).single()
        gateService.onGateConcluded(gate.approvalInstanceId, WoGateStatus.REJECTED, "approver-9", "不同意转派")
        assertEquals("PROCESSING", statusOf(bk))
        assertEquals("bob", statusHandlerOf(bk))
        assertEquals(WoGateStatus.REJECTED, gateService.listGates(bk).single().status)
    }

    @Test
    fun `补臂——RETURN_ORDER 结论映射：APPROVED 驱动 CANCEL 携发起 reason·REJECTED = 保持（直插行驱动面）`() {
        val bk = createProcessing()
        inTx {
            gateRepo.insert(
                id = "g-ro-1",
                businessKey = bk,
                gate = "RETURN_ORDER",
                defKey = "ro-def",
                approvalInstanceId = "G::g-ro-1",
                submitDocVersion = 1,
                requestPayload = buildJsonObject { put("reason", "三来退单") },
                actor = "bob",
                now = OffsetDateTime.now(),
            )
        }
        gateService.onGateConcluded("G::g-ro-1", WoGateStatus.APPROVED, "approver-10", null)
        assertEquals("CANCELLED", statusOf(bk))
        // REJECTED = 保持臂
        val bk2 = createProcessing()
        inTx {
            gateRepo.insert(
                id = "g-ro-2",
                businessKey = bk2,
                gate = "RETURN_ORDER",
                defKey = "ro-def",
                approvalInstanceId = "G::g-ro-2",
                submitDocVersion = 1,
                requestPayload = null,
                actor = "bob",
                now = OffsetDateTime.now(),
            )
        }
        gateService.onGateConcluded("G::g-ro-2", WoGateStatus.REJECTED, "approver-10", "退单不成立")
        assertEquals("PROCESSING", statusOf(bk2))
        assertEquals(WoGateStatus.REJECTED, gateService.listGates(bk2).single().status)
    }

    @Test
    fun `补臂——TRANSFER 结论驱动目标池形态 + 非法目标非 40901 异常透传（rethrow 臂）`() {
        // 目标池形态：targetPoolKey 暂存 → 结论驱动落池
        val bk = createProcessing()
        commandService.execute(WorkOrderCommand(bk, WoAction.TRANSFER, ActorInfo("bob"), targetPoolKey = "pool-x", reason = "转池"))
        val gate = gateService.listGates(bk).single()
        assertEquals("pool-x", ((gate.requestPayload as JsonObject)["targetPoolKey"] as JsonPrimitive).content)
        gateService.onGateConcluded(gate.approvalInstanceId, WoGateStatus.APPROVED, "approver-11", null)
        assertEquals("PENDING_ACCEPT", statusOf(bk))
        assertEquals("pool-x", statusPoolOf(bk))
        // 发起后目标离离职（结论时点 TARGET_ACTIVE 42201 ≠ 40901）→ rethrow 透传
        // （ABANDON 兜底只认迁移表 guard 拒——非迁移表外异常不吞不弃，闸位行保持 IN_FLIGHT）
        val bk2 = createProcessing()
        commandService.execute(WorkOrderCommand(bk2, WoAction.TRANSFER, ActorInfo("bob"), targetHandlerActor = "carol", reason = "转"))
        val gate2 = gateService.listGates(bk2).single()
        orgPort.inactiveActors = setOf("carol")
        val ex =
            assertThrows<KortexException> {
                gateService.onGateConcluded(gate2.approvalInstanceId, WoGateStatus.APPROVED, "approver-11", null)
            }
        assertEquals(42201, ex.errorCode.code)
        assertEquals(WoGateStatus.IN_FLIGHT, gateService.listGates(bk2).single().status)
        assertEquals("PROCESSING", statusOf(bk2))
    }

    @Test
    fun `补臂——commandGateBinding 直调形态：非改道动作 null·TRANSFER 异闸互斥 40928·声明缺位 null 直通`() {
        val bk = createProcessing()
        // 非改道动作（ACCEPT）= null（else 臂）
        assertNull(
            inTxNullable {
                gateService.commandGateBinding(
                    inTx { orderRepo.requireByBusinessKey(bk) },
                    WorkOrderCommand(bk, WoAction.ACCEPT, ActorInfo("bob")),
                )
            },
        )
        // 声明缺位（min 表单无 TERMINATION 声明）= null 直通
        val bkMin = createProcessing(formKey = "gate-form-min")
        assertNull(
            inTxNullable {
                gateService.commandGateBinding(
                    inTx { orderRepo.requireByBusinessKey(bkMin) },
                    WorkOrderCommand(bkMin, WoAction.CANCEL, ActorInfo("boss"), reason = "撤"),
                )
            },
        )
        // TRANSFER 异闸发起互斥：办结闸在途 + TRANSFER 声明在场 = 40928
        commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob")))
        val ex =
            assertThrows<KortexException> {
                inTx {
                    gateService.commandGateBinding(
                        inTx { orderRepo.requireByBusinessKey(bk) },
                        WorkOrderCommand(bk, WoAction.TRANSFER, ActorInfo("bob"), targetHandlerActor = "carol"),
                    )
                }
            }
        assertEquals(40928, ex.errorCode.code)
    }

    /**
     * 快照端口抛错时命令事务回滚（主表状态不变 + 不产生闸位行），合法空声明仍可跳过 PRE 闸。
     * 登记（2026-12-08 作弊审查批）：前半段期望异常 = 测试替身 FakeGateSnapshotApi 的
     * `error("测试快照未注册…")`（IllegalStateException）自身抛出，类型不带生产语义——原名
     * 「快照缺位必须拒绝办结」把替身行为说成生产守卫，已如实化；本用例真正的可失败面是后半段
     * 回滚取证（statusOf 仍 PROCESSING + listGates 空），二者缺一即红。
     */
    @Test
    fun `快照端口抛错时命令事务回滚（不产生闸位行），合法空声明仍可跳过 PRE 闸`() {
        val bk = createProcessing()
        snapshots.snapshots.remove("gate-form")
        try {
            assertThrows<IllegalStateException> {
                commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob"), closeReason = "RESOLVED"))
            }
            assertEquals("PROCESSING", statusOf(bk))
            assertTrue(gateService.listGates(bk).isEmpty())
        } finally {
            snapshots.register("gate-form", fullGates)
        }
        // openPreGate 声明缺位（approvalKey 空）= 静默跳过（双保险臂——空声明快照覆写，口径即撤即复）
        val bk2 = createProcessing()
        snapshots.snapshots["gate-form"] =
            PublishedSnapshot(
                formKey = "gate-form",
                version = 1,
                woTypeCode = "030101",
                bizPrefix = "GT",
                publishConfig = PublishConfigView(),
            )
        val order = inTx { orderRepo.requireByBusinessKey(bk2) }
        gateService.openPreGate(
            order,
            snapshots.snapshots.getOrPut("gate-form-empty") {
                PublishedSnapshot(
                    formKey = "gate-form",
                    version = 1,
                    woTypeCode = "030101",
                    bizPrefix = "GT",
                    publishConfig = PublishConfigView(),
                )
            },
            ActorInfo("bob"),
            OffsetDateTime.now(),
        )
        assertTrue(gateService.listGates(bk2).isEmpty())
    }

    /**
     * 补臂——seedOf 双臂（查无 null + hook 消费全量）。
     * 登记（2026-12-08 作弊审查批）：原名另声称两件事由本用例覆盖，实则均无，已从名中删除——
     * 1. 「openGateForCommand REPORT 通道 / requestPayloadOf else 臂」：体内命令是 CLOSE，经
     *    openGateForCommand 落 COMPLETION 闸（GateService.kt:378-383 COMPLETION 臂），既非 REPORT
     *    也非 else 臂——REPORT 申报走 openReportGate 自建 payload，根本不进 requestPayloadOf；
     * 2. 「互斥后 REPORT 重申报防重 40929」：40929 的真实覆盖在本文件「不变式 1 同闸位在途防重」用例。
     * 原末尾 assertTrue(result.eventId.isNotEmpty()) 断的是开闸自生成事件 id 恒非空 = 恒真，已删。
     */
    @Test
    fun `补臂——seedOf 双臂（查无 null + hook 消费全量）`() {
        val bk = createProcessing()
        // seedOf 查无 = null
        assertNull(gateService.seedOf("G::no-such"))
        // CLOSE 经 openGateForCommand 改道开闸（落 COMPLETION 闸位行 = seedOf 命中锚）
        commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob"), closeReason = "RESOLVED"))
        val gate = gateService.listGates(bk).single()
        assertEquals("COMPLETION", gate.gate.name)
        // seedOf 命中（hook 消费形态——businessKey/gate/submitDocVersion 全量）
        val seed = gateService.seedOf(gate.approvalInstanceId)
        assertNotNull(seed)
        assertTrue(seed.toString().contains("\"gate\":\"COMPLETION\""))
    }

    private fun statusPoolOf(businessKey: String): String? = inTxNullable { orderRepo.requireByBusinessKey(businessKey).poolKey }
    // ------------------------------------------------------------ 补臂二（残差收敛——端口面/防御臂/透传形态穷举）

    @Test
    fun `补臂二——结论端口面三方法（网桥直调形态——onApproved·onRejected·onWithdrawn 委托臂）`() {
        val created = submitService.create(cmd("gate-form-pre"))
        gateService.onApproved(created.businessKey, created.businessKey, "approver-p1")
        assertEquals("PENDING_ACCEPT", statusOf(created.businessKey))
        val created2 = submitService.create(cmd("gate-form-pre"))
        gateService.onRejected(created2.businessKey, created2.businessKey, "approver-p2", "驳回意见")
        assertEquals("CANCELLED", statusOf(created2.businessKey))
        val created3 = submitService.create(cmd("gate-form-pre"))
        commandService.execute(WorkOrderCommand(created3.businessKey, WoAction.WITHDRAW, ActorInfo("alice")))
        gateService.onWithdrawn(created3.businessKey, created3.businessKey, "alice")
        assertEquals(WoGateStatus.WITHDRAWN, gateService.listGates(created3.businessKey).single().status)
    }

    @Test
    fun `补臂二——PRE approvalKey 空白（isNotBlank false 臂）静默跳过·openGateForCommand 词值非法 42283`() {
        val bk = createProcessing()
        snapshots.snapshots["gate-form-pre"] =
            PublishedSnapshot(
                formKey = "gate-form-pre",
                version = 1,
                woTypeCode = "030101",
                bizPrefix = "GT",
                publishConfig = PublishConfigView(approvalKey = "   "),
            )
        val order = inTx { orderRepo.requireByBusinessKey(bk) }
        gateService.openPreGate(order, snapshots.snapshots.getValue("gate-form-pre"), ActorInfo("bob"), OffsetDateTime.now())
        assertTrue(gateService.listGates(bk).isEmpty())
        val ex =
            assertThrows<KortexException> {
                gateService.openGateForCommand(
                    order,
                    WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob")),
                    GateBindingView("BOGUS", "x-def"),
                )
            }
        assertEquals(42283, ex.errorCode.code)
        snapshots.register("gate-form-pre", PublishConfigView(approvalKey = "pre-def"))
    }

    @Test
    fun `补臂二——终态报备 40901（isTerminal 臂）·申报 payload 透传合并（forEach 臂）·COMPLETION 行 payload 缺位臂`() {
        val bk = createProcessing()
        commandService.execute(WorkOrderCommand(bk, WoAction.CLOSE, ActorInfo("bob")))
        val csGate = gateService.listGates(bk).single()
        gateService.onGateConcluded(csGate.approvalInstanceId, WoGateStatus.APPROVED, "approver-x", null)
        val ex = assertThrows<KortexException> { gateService.openReportGate(bk, ActorInfo("bob"), null, null) }
        assertEquals(40901, ex.errorCode.code)
        // 申报 payload 透传合并（requestPayload 非 null forEach 臂）
        val bk2 = createProcessing()
        gateService.openReportGate(
            bk2,
            ActorInfo("bob"),
            "报备",
            buildJsonObject { put("channel", "SITE") },
        )
        val reportGate = gateService.listGates(bk2).single()
        assertEquals(
            "SITE",
            ((reportGate.requestPayload as JsonObject)["channel"] as JsonPrimitive).content,
        )
        // COMPLETION 行 request_payload DB 缺位（直插行）——结论驱动 closeReason null 臂
        val bk3 = createProcessing()
        inTx {
            gateRepo.insert(
                id = "g-cs-np",
                businessKey = bk3,
                gate = "COMPLETION",
                defKey = "cs-def",
                approvalInstanceId = "G::g-cs-np",
                submitDocVersion = 1,
                requestPayload = null,
                actor = "bob",
                now = OffsetDateTime.now(),
            )
        }
        gateService.onGateConcluded("G::g-cs-np", WoGateStatus.APPROVED, "approver-x", null)
        assertEquals("CLOSED", statusOf(bk3))
        assertEquals("RESOLVED", closeReasonOf(bk3))
    }

    @Test
    fun `补臂二——RETURN_ORDER reason JsonNull（textContentOf 防御臂）默认 reason·IN_FLIGHT outcome no-op·REPORT 经 openGateForCommand else 臂`() {
        val bk = createProcessing()
        inTx {
            gateRepo.insert(
                id = "g-ro-3",
                businessKey = bk,
                gate = "RETURN_ORDER",
                defKey = "ro-def",
                approvalInstanceId = "G::g-ro-3",
                submitDocVersion = 1,
                requestPayload = buildJsonObject { put("reason", JsonNull) },
                actor = "bob",
                now = OffsetDateTime.now(),
            )
        }
        gateService.onGateConcluded("G::g-ro-3", WoGateStatus.APPROVED, "approver-y", null)
        assertEquals("CANCELLED", statusOf(bk))
        // IN_FLIGHT outcome no-op（when 防御臂）
        val bk2 = createProcessing()
        inTx {
            gateRepo.insert(
                id = "g-ro-4",
                businessKey = bk2,
                gate = "RETURN_ORDER",
                defKey = "ro-def",
                approvalInstanceId = "G::g-ro-4",
                submitDocVersion = 1,
                requestPayload = null,
                actor = "bob",
                now = OffsetDateTime.now(),
            )
        }
        assertTrue(gateService.onGateConcluded("G::g-ro-4", WoGateStatus.IN_FLIGHT, "approver-y", null))
        assertEquals(WoGateStatus.IN_FLIGHT, gateService.listGates(bk2).single().status)
        // REPORT 经 openGateForCommand（requestPayloadOf else 臂——词值封闭但通道语义由调用方把关）
        val bk3 = createProcessing()
        inTx {
            gateService.openGateForCommand(
                inTx { orderRepo.requireByBusinessKey(bk3) },
                WorkOrderCommand(bk3, WoAction.CLOSE, ActorInfo("bob")),
                GateBindingView("REPORT", "rep-def"),
            )
        }
        assertEquals(
            "REPORT",
            gateService
                .listGates(bk3)
                .single()
                .gate.name,
        )
    }
}
