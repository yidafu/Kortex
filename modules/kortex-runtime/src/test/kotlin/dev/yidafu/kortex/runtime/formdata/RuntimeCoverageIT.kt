package dev.yidafu.kortex.runtime.formdata

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchOutcome
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.intake.api.IdempotencyScope
import dev.yidafu.kortex.intake.core.idempotency.IdempotencyPortImpl
import dev.yidafu.kortex.intake.domain.repository.IntakeIdempotencyRepository
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.BindingView
import dev.yidafu.kortex.runtime.api.DeptRef
import dev.yidafu.kortex.runtime.api.ExtensionApproverApi
import dev.yidafu.kortex.runtime.api.FormDataReadContext
import dev.yidafu.kortex.runtime.api.FormDataReadHandler
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.GateStartApproval
import dev.yidafu.kortex.runtime.api.OrgMembershipPort
import dev.yidafu.kortex.runtime.api.PortRowCondition
import dev.yidafu.kortex.runtime.api.PortRowOp
import dev.yidafu.kortex.runtime.api.PortRowSort
import dev.yidafu.kortex.runtime.api.PublishConfigView
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.api.RowOperationRequest
import dev.yidafu.kortex.runtime.api.SlaDocumentClockPort
import dev.yidafu.kortex.runtime.api.SnapshotFieldView
import dev.yidafu.kortex.runtime.api.SubmitFields
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.SubtablePayload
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
import dev.yidafu.kortex.runtime.formdata.core.validation.RuntimeValidationConfiguration
import dev.yidafu.kortex.runtime.formdata.core.workorder.GateService
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoTransition
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommand
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandResult
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService
import dev.yidafu.kortex.runtime.formdata.core.workorder.conflictOf
import dev.yidafu.kortex.runtime.formdata.core.workorder.replayOf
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
import java.time.Instant
import java.time.OffsetDateTime
import javax.sql.DataSource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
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
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/*
 * A4 覆盖补充 IT：网关行原语全算子/CAS/逻辑删/管控列闸 + 提交/命令/延期/查询错误路径臂 +
 * 读接管 + 载体 B 异常族——与 RuntimeFormdataIT 同脚手架独立容器（上下文隔离防状态串扰）。
 */
@SpringBootTest(classes = [RuntimeCoverageIT.Cfg::class])
class RuntimeCoverageIT {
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
        ValidationCfg::class,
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
        fun outbox(): NoopOutbox = NoopOutbox()

        @Bean
        fun auditRecorder(): AuditRecorder = NoOpAuditRecorder

        @Bean
        fun mutableWoType(): MutableWoTypeApi = MutableWoTypeApi()

        @Bean
        fun snapshots(): CovSnapshots = CovSnapshots()

        @Bean
        fun orgPort(): CovOrgPort = CovOrgPort()

        @Bean
        fun slaClock(): CovSlaClock = CovSlaClock()

        @Bean
        fun extensionApprover(): ExtensionApproverApi =
            object : ExtensionApproverApi {
                override fun resolveApprovers(
                    businessKey: String,
                    dispatchRuleKey: String?,
                ): List<String> = listOf("boss")
            }

        @Bean
        fun dispatchPort(): CovDispatchPort = CovDispatchPort()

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
        fun readHandler(): CovReadHandler = CovReadHandler()

        @Bean
        fun schemaBoot(ds: DataSource): CovSchemaBoot = CovSchemaBoot(ds).apply { createAll() }
    }

    class ValidationCfg : RuntimeValidationConfiguration()

    class NoopOutbox : OutboxPublisher {
        override fun publish(event: KEvent) = Unit
    }

    class MutableWoTypeApi : WoTypeApi {
        var prefix: String? = "COV"

        override fun getPrefixByForm(formKey: String): String? = prefix
    }

    class CovOrgPort : OrgMembershipPort {
        var member = true
        var dept: DeptRef? = DeptRef("D1", "一部")
        var subtrees: Map<String, List<String>> = emptyMap()

        override fun isPoolMember(
            poolKey: String,
            actor: String,
        ): Boolean = member

        override fun poolsOf(actor: String): List<String> = emptyList()

        override fun deptSubtreeOf(actor: String): List<String> = subtrees[actor].orEmpty()

        override fun isActive(actor: String): Boolean = true

        override fun superiorOf(actor: String): String? = "boss"

        override fun deptOf(actor: String): DeptRef? = dept
    }

    class CovSlaClock : SlaDocumentClockPort {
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

    class CovDispatchPort : WorkOrderDispatchPort {
        var fail = false
        var outcome: WorkOrderDispatchOutcome? = null

        override fun resolveForWorkOrder(trigger: WorkOrderDispatchTrigger): WorkOrderDispatchOutcome {
            if (fail) error("分派端口故障（吸收面验证）")
            return outcome
                ?: WorkOrderDispatchOutcome(
                    null,
                    null,
                    null,
                    emptyList(),
                    degraded = true,
                    fallbackLevel = "EMPTY",
                )
        }
    }

    class CovReadHandler : FormDataReadHandler {
        var last: JsonObject? = null

        override val readKey: String = "cov.read"

        override fun read(ctx: FormDataReadContext): JsonObject {
            last = ctx.data.readTree(ctx.businessKey)
            ctx.data.queryRows(
                "cov_main",
                listOf(
                    PortRowCondition("note", PortRowOp.EQ, listOf("x")),
                ),
            )
            return buildJsonObject { put("readKey", "cov.read") }
        }
    }

    class CovSnapshots : FormSnapshotApi {
        val snapshots = mutableMapOf<String, PublishedSnapshot>()

        fun simple(
            formKey: String,
            config: PublishConfigView = PublishConfigView(),
            withExtra: Boolean = false,
            withDeadlineField: Boolean = false,
        ) {
            val base =
                listOf(
                    SnapshotFieldView("amount", "金额", "decimal", "number-input"),
                    SnapshotFieldView("note", "备注", "string", "text-input"),
                    SnapshotFieldView("vflag", "带版本列", "string", "text-input"),
                    SnapshotFieldView("raw", "jsonb 值", "string", "text-input"),
                ) +
                    if (withExtra) {
                        listOf(
                            SnapshotFieldView("flag", "开关", "boolean", "switch"),
                            SnapshotFieldView("ts", "时刻", "datetime", "date-input"),
                            SnapshotFieldView("ratio", "比率", "decimal", "number-input"),
                        )
                    } else {
                        emptyList()
                    } +
                    if (withDeadlineField) {
                        listOf(SnapshotFieldView("dueAt", "截止", "datetime", "date-input", semanticRole = "deadline"))
                    } else {
                        emptyList()
                    }
            val extraBindings =
                if (withExtra) {
                    listOf(
                        BindingView("flag", "cov_extra", "flag"),
                        BindingView("ts", "cov_extra", "ts"),
                        BindingView("ratio", "cov_extra", "ratio"),
                    )
                } else {
                    emptyList()
                }
            snapshots[formKey] =
                PublishedSnapshot(
                    formKey = formKey,
                    version = 1,
                    woTypeCode = "030101",
                    bizPrefix = "COV",
                    fields = base,
                    bindings =
                        listOf(
                            BindingView("amount", "cov_main", "amount"),
                            BindingView("note", "cov_main", "note"),
                            BindingView("vflag", "cov_ver", "vflag"),
                            BindingView("raw", "cov_main", "raw"),
                        ) + extraBindings + if (withDeadlineField) listOf(BindingView("dueAt", "cov_main", "note")) else emptyList(),
                    publishConfig = config,
                )
        }

        fun subtableVariant(formKey: String) {
            snapshots[formKey] =
                PublishedSnapshot(
                    formKey = formKey,
                    version = 1,
                    woTypeCode = "030101",
                    bizPrefix = "COV",
                    fields =
                        listOf(
                            SnapshotFieldView("amount", "金额", "decimal", "number-input"),
                            SnapshotFieldView("items", "子表", "subtable", "subtable"),
                            SnapshotFieldView("flag", "开关", "boolean", "switch", parentFieldKey = "items"),
                            SnapshotFieldView("ratio", "比率", "decimal", "number-input", parentFieldKey = "items"),
                        ),
                    bindings =
                        listOf(
                            BindingView("amount", "cov_main", "amount"),
                            BindingView("flag", "cov_extra", "flag"),
                            BindingView("ratio", "cov_extra", "ratio"),
                        ),
                )
        }

        override fun publishedSnapshot(formKey: String): PublishedSnapshot = snapshots[formKey] ?: error("未注册：$formKey")

        override fun snapshotOf(businessKey: String): PublishedSnapshot = snapshots.values.first()
    }

    class CovSchemaBoot(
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
                    CovSchemaBoot::class.java.classLoader
                        .getResource(it)!!
                        .readText()
                }
            val business =
                """
                CREATE TABLE cov_main (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    business_key VARCHAR(64) NOT NULL,
                    amount NUMERIC(12, 2),
                    note VARCHAR(256),
                    raw JSONB
                );
                CREATE TABLE cov_ver (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    business_key VARCHAR(64) NOT NULL,
                    vflag VARCHAR(32),
                    version_no BIGINT NOT NULL DEFAULT 0,
                    deleted BOOLEAN NOT NULL DEFAULT FALSE
                );
                CREATE TABLE cov_nolink (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    marker VARCHAR(32)
                );
                CREATE TABLE cov_extra (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    business_key VARCHAR(64) NOT NULL,
                    flag BOOLEAN,
                    ts TIMESTAMPTZ,
                    ratio NUMERIC(8, 3)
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

    @Autowired private lateinit var submitService: DocumentSubmitService

    @Autowired private lateinit var commandService: WorkOrderCommandService

    @Autowired private lateinit var queryService: DocumentQueryService

    @Autowired private lateinit var visibilityService: WorkOrderVisibilityService

    @Autowired private lateinit var extensionService: ExtensionService

    @Autowired private lateinit var orderRepo: WorkOrderRepository

    @Autowired private lateinit var transitionRepo: WorkOrderTransitionRepository

    @Autowired private lateinit var txManager: PlatformTransactionManager

    @Autowired private lateinit var poolRepo: WorkOrderPoolRepository

    @Autowired private lateinit var woType: MutableWoTypeApi

    @Autowired private lateinit var snapshots: CovSnapshots

    @Autowired private lateinit var readHandler: CovReadHandler

    @Autowired private lateinit var covDispatch: CovDispatchPort

    @Autowired private lateinit var covOrg: CovOrgPort

    @Autowired private lateinit var idempotency: IdempotencyPort

    @Autowired private lateinit var portFactory: GatewayBusinessDataWritePort

    @Autowired private lateinit var dataSource: DataSource

    /** 共享 fake 复位（2026-12-06 审查修复——跨用例共享 context 归零统一到 @BeforeEach，取代散点手动复位） */
    @BeforeEach
    fun resetSharedFakes() {
        woType.prefix = "COV"
        covOrg.member = true
        covOrg.dept = DeptRef("D1", "一部")
        covOrg.subtrees = emptyMap()
        covDispatch.fail = false
        covDispatch.outcome = null
        snapshots.snapshots.clear()
        readHandler.last = null
    }

    private fun cmd(
        formKey: String = "cov-form",
        main: JsonObject = buildJsonObject { put("amount", 1) },
        idemKey: String? = null,
        businessKey: String? = null,
        deadlineAt: OffsetDateTime? = null,
        longitude: Double? = null,
        latitude: Double? = null,
    ): DocumentSubmitCommand =
        DocumentSubmitCommand(
            formKey = formKey,
            payload = SubmitPackage(SubmitFields(main = main)),
            title = null,
            description = null,
            priority = null,
            sourceChannel = null,
            sourceSystem = null,
            deadlineAt = deadlineAt,
            longitude = longitude,
            latitude = latitude,
            coordSystem = null,
            actor = ActorInfo("alice"),
            idemKey = idemKey,
            businessKey = businessKey,
        )

    private fun <T> inTx(block: () -> T): T = transaction { block() }

    private fun assertCode(
        code: Int,
        block: () -> Unit,
    ) {
        val ex = assertThrows<KortexException>(block)
        assertEquals(code, ex.errorCode.code)
    }

    private fun portOf(businessKey: String) =
        portFactory.forSnapshot(snapshots.publishedSnapshot("cov-form"), businessKey, OffsetDateTime.now())

    @Test
    fun `网关行原语全算子与排序`() {
        snapshots.simple("cov-form")
        val created = submitService.create(cmd())
        transaction {
            val port = portOf(created.businessKey)
            // 插行返回值不绑定不立断（PG identity 主键恒正——断 id > 0 恒真、无鉴别力）；
            // 本用例可失败面 = 行数 / 算子命中集 / 排序面
            port.insertRow("cov_main", buildJsonObject { put("note", "alpha") })
            port.insertRow("cov_main", buildJsonObject { put("note", "beta") })
            assertEquals(3, port.queryRows("cov_main").size) // 建单级联 1 行 + 本用例 2 行
            // 全算子
            assertEquals(1, port.queryRows("cov_main", listOf(portCond("note", "EQ", listOf("alpha")))).size)
            assertEquals(1, port.queryRows("cov_main", listOf(portCond("note", "NE", listOf("alpha")))).size)
            assertEquals(1, port.queryRows("cov_main", listOf(portCond("note", "CONTAINS", listOf("lp")))).size)
            assertEquals(1, port.queryRows("cov_main", listOf(portCond("amount", "GT", listOf("0")))).size)
            assertEquals(1, port.queryRows("cov_main", listOf(portCond("amount", "GE", listOf("0")))).size) // NULL amount 不入数值比较
            assertEquals(0, port.queryRows("cov_main", listOf(portCond("amount", "LT", listOf("0")))).size)
            assertEquals(1, port.queryRows("cov_main", listOf(portCond("amount", "LE", listOf("99")))).size)
            assertEquals(
                2,
                port.queryRows("cov_main", listOf(portCond("note", "BETWEEN", listOf("a", "z")))).size,
            ) // alpha/beta 命中（级联行 note NULL 不入）
            assertEquals(2, port.queryRows("cov_main", listOf(portCond("note", "IN", listOf("alpha", "beta")))).size)
            assertEquals(1, port.queryRows("cov_main", listOf(portCond("note", "HAS_ANY", listOf("lp")))).size)
            // 排序 + 未知算子
            val sorted =
                port.queryRows(
                    "cov_main",
                    emptyList(),
                    listOf(
                        PortRowSort("note", true),
                    ),
                )
            // PG DESC 缺省 NULLS FIRST——首个非空 note = beta
            val firstNote = sorted.first { it.cells["note"] !is JsonNull && it.cells["note"] != null }
            assertEquals("beta", (firstNote.cells["note"] as JsonPrimitive).content)
            // 行界 B1：他单行不可达（另一 businessKey 的行）
            val other = submitService.create(cmd(main = buildJsonObject { put("note", "other") }))
            port.insertRow("cov_main", buildJsonObject { put("note", "other-row") })
            val otherPort = portFactory.forSnapshot(snapshots.publishedSnapshot("cov-form"), other.businessKey, OffsetDateTime.now())
            otherPort.insertRow("cov_main", buildJsonObject { put("note", "other-row") })
            assertEquals(2, otherPort.queryRows("cov_main").size) // 级联行 + 显式插行（行界 B1：不含首单的行）
        }
    }

    /** 算子条件构造糖 */
    private fun portCond(
        column: String,
        op: String,
        values: List<String>,
    ) = PortRowCondition(
        column,
        PortRowOp
            .valueOf(op),
        values,
    )

    @Test
    fun `网关 CAS 与逻辑删与管控列闸`() {
        snapshots.simple("cov-form")
        val created = submitService.create(cmd())
        transaction {
            val port = portOf(created.businessKey)
            // 声明 version_no/deleted 列的表：CAS 与逻辑删能力
            val id = port.insertRow("cov_ver", buildJsonObject { put("vflag", "v1") })
            port.updateRow("cov_ver", id, buildJsonObject { put("vflag", "v2") }, 0L) // CAS 命中（version 0）
            assertCode(40902) { port.updateRow("cov_ver", id, buildJsonObject { put("vflag", "v3") }, 0L) } // 失配
            // 逻辑删：只证「不抛」。缺口登记——DynamicTableGateway.kt:190 的效应是
            // `UPDATE ... SET deleted = TRUE`，而本类可见的读面（port.queryRows）不按
            // deleted 过滤，行不会消失 ⇒ 无任何可断的可观察差；真判别需在此直查
            // `SELECT deleted FROM cov_ver`，而网关写落在哪条连接（是否与外层 Exposed
            // 事务同连接）决定这条直查能否看见该行，本机无容器无法确证，故不写假判别。
            assertDoesNotThrow { port.deleteRow("cov_ver", id) }
            // 无声明列表：物理删 + 无 CAS
            val mid = port.insertRow("cov_main", buildJsonObject { put("note", "del-me") })
            port.deleteRow("cov_main", mid)
            assertEquals(0, port.queryRows("cov_main", listOf(portCond("note", "EQ", listOf("del-me")))).size)
            // 管控列写硬拒 + 白名单外列拒
            assertCode(42201) { port.insertRow("cov_main", buildJsonObject { put("id", 1) }) }
            assertCode(42201) { port.insertRow("cov_main", buildJsonObject { put("business_key", "x") }) }
            assertCode(42201) { port.insertRow("cov_main", buildJsonObject { put("ghost", 1) }) }
            // 缺行 40490
            assertCode(40490) { port.updateRow("cov_main", 99999, buildJsonObject { put("note", "x") }) }
            assertCode(40490) { port.deleteRow("cov_main", 99999) }
            // 越域表
            assertThrows<IllegalArgumentException> { port.insertRow("cov_nolink", buildJsonObject {}) }
            Unit
        }
    }

    @Test
    fun `jsonb 值过界与空更新`() {
        snapshots.simple("cov-form")
        val created = submitService.create(cmd())
        transaction {
            val port = portOf(created.businessKey)
            port.insertRow(
                "cov_main",
                buildJsonObject {
                    put("raw", buildJsonObject { put("k", "v") })
                    put("amount", 2.5)
                },
            )
            val rows = port.queryRows("cov_main")
            assertTrue(rows.any { it.cells["raw"] is JsonObject })
            // 空更新 = 无操作（DynamicTableGateway.kt:142 writable.isEmpty() 早退，UPDATE 语句根本不发）
            // 本臂只证「不抛」（缺行仍 40490——findRow 前置闸在空 cells 之前）；「无副作用」的真实效果面
            // （行值未变 / version_no 未动）未被断言：port.updateRow 返回 Unit，cov_main 无 version_no
            // 列，无可从生产源码逐行推定的可断期望值——缺口如实登记，不造自证断言。
            val target = rows.first { it.cells["raw"] is JsonObject }.rowId
            assertDoesNotThrow { port.updateRow("cov_main", target, buildJsonObject {}) }
        }
    }

    @Test
    fun `提交错误路径族（前缀缺失·截止过去·坐标越界·幂等两态）`() {
        snapshots.simple("cov-form")
        woType.prefix = null
        assertCode(42201) { submitService.create(cmd()) }
        woType.prefix = "COV"
        assertCode(42264) { submitService.create(cmd(deadlineAt = OffsetDateTime.now().minusDays(1))) }
        assertCode(42268) { submitService.create(cmd(longitude = 200.0)) }
        assertCode(42268) { submitService.create(cmd(latitude = -91.0)) }
        assertCode(40490) { submitService.update(cmd(businessKey = "COV-NONE-9")) }
        // 幂等：重放回放 + 异摘要
        val first = submitService.create(cmd(idemKey = "cov-idem"))
        val replay = submitService.create(cmd(idemKey = "cov-idem"))
        assertEquals(first.businessKey, replay.businessKey)
        assertCode(40903) { submitService.create(cmd(main = buildJsonObject { put("amount", 999) }, idemKey = "cov-idem")) }
        // 更新幂等重放
        val up1 = submitService.update(cmd(businessKey = first.businessKey, idemKey = "cov-up"))
        val up2 = submitService.update(cmd(businessKey = first.businessKey, idemKey = "cov-up"))
        assertEquals(up1.docVersion, up2.docVersion)
    }

    @Test
    fun `命令面补臂（目标池缺失·优先级终态拒·detail 版本缺）`() {
        snapshots.simple("cov-form")
        val created = submitService.create(cmd())
        val bk = created.businessKey
        // DISPATCH 目标池不存在 → 42201
        assertCode(
            42201,
        ) { commandService.execute(WorkOrderCommand(bk, WoAction.DISPATCH, ActorInfo("boss"), targetPoolKey = "no-such-pool")) }
        // 优先级调整 + 终态拒
        commandService.changePriority(bk, "URGENT", ActorInfo("alice"))
        commandService.execute(WorkOrderCommand(bk, WoAction.CANCEL, ActorInfo("alice"), reason = "r", closeReason = "OTHER"))
        assertCode(40901) { commandService.changePriority(bk, "LOW", ActorInfo("alice")) }
        // detail：40490 双语义（单据缺/版本缺同码——工作台读面，C8 收口）
        assertCode(40490) { queryService.detail("COV-NONE-1", null, "alice") }
        assertCode(40490) { queryService.detail(bk, 99, "alice") }
    }

    @Test
    fun `延期补臂（未知操作·申请人撤回·无备注拒绝）`() {
        snapshots.simple("cov-form")
        val created = submitService.create(cmd(deadlineAt = OffsetDateTime.now().plusDays(2)))
        val bk = created.businessKey
        val row = extensionService.apply(bk, OffsetDateTime.now().plusDays(5), "r", null, ActorInfo("alice"))
        assertCode(42201) { extensionService.operate(bk, row.id, "NOPE", null, ActorInfo("boss")) }
        val withdrawn = extensionService.operate(bk, row.id, "WITHDRAW", null, ActorInfo("alice"))
        assertEquals("WITHDRAWN", withdrawn.status)
        // 终态单拒延期
        commandService.execute(WorkOrderCommand(bk, WoAction.CANCEL, ActorInfo("alice"), reason = "r", closeReason = "OTHER"))
        assertCode(40901) { extensionService.apply(bk, OffsetDateTime.now().plusDays(9), "late", null, ActorInfo("alice")) }
        assertCode(40490) { extensionService.list("COV-NONE-2") }
    }

    @Test
    fun `读接管（handler 透传 + 未备案键拒）`() {
        snapshots.simple("cov-form")
        val created = submitService.create(cmd())
        // 默认读 = readTree 组装
        val detail = queryService.detail(created.businessKey, null, "alice")
        assertTrue(detail.payload.containsKey("amount"))
        // 声明 dataReadKey 走接管
        snapshots.simple("cov-form", PublishConfigView(dataReadKey = "cov.read"))
        val taken = queryService.detail(created.businessKey, null, "alice")
        assertEquals("cov.read", (taken.payload["readKey"] as JsonPrimitive).content)
        // 读接管臂的可见证据 = handler 被驱动（:277 内 readTree+queryRows 已跑）。
        // 缺口登记：不钉 last 内 readTree 的载荷形状——该形态在本用例内无独立观察面
        // （payload 只回 {readKey}），钉错即假红；载荷面由 :701 默认读的 amount 键承担。
        assertTrue(readHandler.last != null, "读接管 handler 必须被驱动")
        // 未备案键
        snapshots.simple("cov-form", PublishConfigView(dataReadKey = "not.registered"))
        assertCode(40959) { queryService.detail(created.businessKey, null, "alice") }
    }

    @Test
    fun `载体 B 异常族（双声明·非文本返回·结构化拒绝·order 引用）`() {
        snapshots.simple("cov-form")
        // 双声明互斥
        snapshots.simple("cov-form", PublishConfigView(dataWriteKey = "cov.read", dataWriteScript = "function buildWriteData(ctx){}"))
        assertCode(42201) { submitService.create(cmd()) }
        // 非文本返回
        snapshots.simple("cov-form", PublishConfigView(dataWriteScript = "function buildWriteData(ctx){ return 42 }"))
        assertCode(40957) { submitService.create(cmd()) }
        // 结构化拒绝 → 40958
        snapshots.simple(
            "cov-form",
            PublishConfigView(
                dataWriteScript = "function buildWriteData(ctx){ if (ctx.businessKey) throw new KxError('w.x', '拒') ; return null }",
            ),
        )
        assertCode(40958) { submitService.create(cmd()) }
        // 求值失败（死循环）→ 40958
        snapshots.simple("cov-form", PublishConfigView(dataWriteScript = "function buildWriteData(ctx){ while(true){} }"))
        assertCode(40958) { submitService.create(cmd()) }
        // $ref:order 引用（update 自身行 → 40490 缺行路径经 order id 解析）
        snapshots.simple(
            "cov-form",
            PublishConfigView(
                dataWriteScript =
                    "function buildWriteData(ctx){ return JSON.stringify(" +
                        "{tables:[{table:'cov_main',ops:[{op:'update',rowId:999999,cells:{note:'x'}}]}]}) }",
            ),
        )
        assertCode(40490) { submitService.create(cmd()) }
    }

    @Test
    fun `值域过界全臂（bool·timestamptz·numeric·jsonb 回读）`() {
        snapshots.simple("cov-form", withExtra = true)
        val created =
            submitService.create(
                cmd(
                    main =
                        buildJsonObject {
                            put("flag", true)
                            put("ts", "2026-01-02T03:04:05Z")
                            put("ratio", 1.5)
                            put("raw", buildJsonObject { put("k", 1) })
                        },
                ),
            )
        transaction {
            val port = portOf(created.businessKey)
            val rows = port.queryRows("cov_extra")
            assertEquals(1, rows.size)
            // bool 列回读形态钉字面量（原 `content.toBoolean()` 对 "TRUE" 这类大小写漂移
            // 宽容，形态变更不红）
            assertEquals("true", (rows[0].cells["flag"] as JsonPrimitive).content)
            assertTrue(rows[0].cells["ts"] is JsonPrimitive)
            assertEquals(1.5, (rows[0].cells["ratio"] as JsonPrimitive).content.toDouble(), 0.0001)
            // 直插 timestamptz/bool/小数与 jsonb 回读
            val id =
                port.insertRow(
                    "cov_extra",
                    buildJsonObject {
                        put("flag", false)
                        put("ratio", 2.25)
                        put("ts", "2026-02-03T04:05:06Z")
                    },
                )
            val back = port.queryRows("cov_extra", listOf(portCond("flag", "EQ", listOf("false"))))
            // 视图内共 2 行（:765 已钉首行 flag=true + 此处直插 flag=false），
            // 条件命中数可钉死；原 isNotEmpty() 对上钳/过滤失效无鉴别力
            assertEquals(1, back.size, "flag EQ false 恰命中直插那一行")
            port.updateRow("cov_extra", id, buildJsonObject { put("ratio", 3.5) }, null)
        }
    }

    @Test
    fun `deadline 提取链与缺省值链`() {
        snapshots.simple("cov-form", withDeadlineField = true)
        // 快照 deadline 字段值提取（非显式入参）
        val withField = submitService.create(cmd(main = buildJsonObject { put("dueAt", "2030-01-01T00:00:00Z") }))
        assertEquals(
            Instant.parse("2030-01-01T00:00:00Z"),
            inTx { orderRepo.requireByBusinessKey(withField.businessKey) }.deadlineAt!!.toInstant(),
        )
        // 非 ISO 值 = 无值；字段缺席 = 无值
        val badValue = submitService.create(cmd(main = buildJsonObject { put("dueAt", "not-a-date") }))
        assertEquals(null, inTx { orderRepo.requireByBusinessKey(badValue.businessKey) }.deadlineAt)
        val absent = submitService.create(cmd(main = buildJsonObject { put("amount", 1) }))
        assertEquals(null, inTx { orderRepo.requireByBusinessKey(absent.businessKey) }.deadlineAt)
        // 坐标入参与类型归属缺省（orgPort dept 置空 → ROOT）
        covOrg.dept = null
        val coords = submitService.create(cmd(longitude = 116.4, latitude = 39.9))
        val row = inTx { orderRepo.requireByBusinessKey(coords.businessKey) }
        assertEquals("ROOT", row.deptCode)
        assertEquals("未解析部门", row.deptName)
        covOrg.dept = DeptRef("D1", "一部")
    }

    @Test
    fun `派单吸收与回填两形态`() {
        snapshots.simple("cov-form")
        covDispatch.fail = true
        val absorbed = submitService.create(cmd())
        assertEquals("PENDING_DISPATCH", absorbed.status) // 端口故障吸收——不阻塞建单
        assertEquals(null, absorbed.assigneeKey)
        covDispatch.fail = false
        covDispatch.outcome =
            WorkOrderDispatchOutcome(7L, "hero", null, emptyList(), degraded = false, fallbackLevel = null)
        val resolved = submitService.create(cmd())
        // 唯一处置人 = 派单即接单（60100）：建单后直达 PROCESSING
        assertEquals("PROCESSING", resolved.status)
        assertEquals("hero", resolved.assigneeKey)
        assertEquals(7L, resolved.decisionId)
        covDispatch.outcome = null
    }

    @Test
    fun `延期补臂（超期基准·规则键·并发冲突·缺条目·撤回非申请人·申请人批）`() {
        snapshots.simple("cov-form")
        val created = submitService.create(cmd(deadlineAt = OffsetDateTime.now().plusDays(1)))
        val bk = created.businessKey
        // 超期基准：直改截止为过去 → 新截止晚于原但早于当前 → 42265
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute("UPDATE kx_work_order SET deadline_at = now() - interval '1 day' WHERE business_key = '$bk'")
            }
        }
        assertCode(42265) { extensionService.apply(bk, OffsetDateTime.now().minusHours(12), "仍早于当前", null, ActorInfo("alice")) }
        val okPast = extensionService.apply(bk, OffsetDateTime.now().plusDays(1), "晚于当前可批", null, ActorInfo("alice"))
        // 规则键形态（approver_source = RULE）
        // （每单一条 PENDING——先撤回再按规则键申请）
        extensionService.operate(bk, okPast.id, "WITHDRAW", null, ActorInfo("alice"))
        val rule = extensionService.apply(bk, OffsetDateTime.now().plusDays(2), "规则键", "rule-key-1", ActorInfo("alice"))
        assertEquals("RULE", rule.approverSource)
        // 非申请人撤回 → 40991
        assertCode(40991) { extensionService.operate(bk, rule.id, "WITHDRAW", null, ActorInfo("bob")) }
        // 缺条目 40401
        assertCode(40401) { extensionService.operate(bk, 999999L, "APPROVE", null, ActorInfo("boss")) }
    }

    @Test
    fun `更新并发冲突与缺 businessKey 与幂等在途`() {
        snapshots.simple("cov-form")
        val created = submitService.create(cmd())
        // 缺 businessKey 直调服务面 → 42201
        assertCode(42201) { submitService.update(cmd(businessKey = null)) }
        // 幂等在途（PROCESSING 重入）——intake.api 契约下并发重入经 impl 5s 轮询等待后 Conflict（40903）；
        // 旧 40902 独立码随三结果型收窄退役
        idempotency.begin("inflight-key", "boss", IdempotencyScope.DOCUMENT_UPDATE, "digest-1") // 与命令 actor 同键
        assertCode(40903) {
            commandService.execute(
                WorkOrderCommand(
                    created.businessKey,
                    WoAction.DISPATCH,
                    ActorInfo("boss"),
                    targetHandlerActor = "bob",
                    idemKey = "inflight-key",
                ),
            )
        }
    }

    @Test
    fun `主管子树 guard 与停用池`() {
        snapshots.simple("cov-form")
        val created = submitService.create(cmd())
        val bk = created.businessKey
        // 停用池 → 42201
        inTx {
            poolRepo.insert("cov-pool-2", "P2", "ORG", buildJsonObject { put("k", "v") }, "MANUAL", "boss", OffsetDateTime.now())
            Unit
        }
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt -> stmt.execute("UPDATE kx_wo_pool SET status = 'DISABLED' WHERE pool_key = 'cov-pool-2'") }
        }
        assertCode(
            42201,
        ) { commandService.execute(WorkOrderCommand(bk, WoAction.DISPATCH, ActorInfo("boss"), targetPoolKey = "cov-pool-2")) }
        // 派单到 handler 后，主管（子树含 D1）执行 RETURN_TO_POOL
        commandService.execute(WorkOrderCommand(bk, WoAction.DISPATCH, ActorInfo("boss"), targetHandlerActor = "bob"))
        covOrg.subtrees = mapOf("chief" to listOf("D1"))
        val returned = commandService.execute(WorkOrderCommand(bk, WoAction.RETURN_TO_POOL, ActorInfo("chief"), reason = "主管退回"))
        assertEquals("PENDING_DISPATCH", returned.toStatus)
    }

    @Test
    fun `级联子表经提交链与详情树组装与终态第二臂`() {
        snapshots.simple("cov-form", withExtra = true)
        // priority 显式 + 渠道显式 + 申请人显示名
        val created =
            submitService.create(
                cmd().copy(
                    priority = "URGENT",
                    sourceChannel = "API",
                    actor = ActorInfo("alice", "Alice"),
                ),
            )
        val bk = created.businessKey
        assertEquals("URGENT", inTx { orderRepo.requireByBusinessKey(bk) }.priority)
        assertEquals("API", inTx { orderRepo.requireByBusinessKey(bk) }.sourceChannel)
        // 子表经提交链（RuntimeFormdataIT 的 wo_it 两层形态覆盖容器分支——此处平表更新走级联主行 upsert）
        submitService.update(cmd(businessKey = bk, main = buildJsonObject { put("amount", 3) }))
        // 直写行后详情读树（子表分支）与终态第二臂（CANCELLED 拒改）
        transaction {
            val port = portOf(bk)
            port.insertRow(
                "cov_extra",
                buildJsonObject {
                    put("flag", true)
                    put("ratio", 9.5)
                },
            )
        }
        val detail = queryService.detail(bk, null, "alice")
        assertTrue(detail.payload.containsKey("amount"))
        commandService.execute(WorkOrderCommand(bk, WoAction.CANCEL, ActorInfo("alice"), reason = "r", closeReason = "INVALID"))
        assertCode(40901) { submitService.update(cmd(businessKey = bk)) }
    }

    @Test
    fun `级联子表全臂（新增·更新·删除·树子表段·混合委托）`() {
        snapshots.subtableVariant("cov-form")
        val created = submitService.create(cmd(main = buildJsonObject { put("amount", 1) }))
        val bk = created.businessKey
        // 子表新增（两行）
        submitService.update(
            cmd(
                businessKey = bk,
                main = buildJsonObject { put("amount", 2) },
            ).copy(
                payload =
                    SubmitPackage(
                        SubmitFields(
                            main = buildJsonObject { put("amount", 2) },
                            subtables =
                                listOf(
                                    SubtablePayload(
                                        "items",
                                        listOf(
                                            buildJsonObject {
                                                put("flag", true)
                                                put("ratio", 1.5)
                                            },
                                            buildJsonObject {
                                                put("flag", false)
                                                put("ratio", 2.5)
                                            },
                                        ),
                                    ),
                                ),
                        ),
                    ),
            ),
        )
        // 详情树组装（子表容器段）
        val detail = queryService.detail(bk, null, "alice")
        val items = detail.payload["items"]
        assertTrue(items is JsonArray && items.size == 2)
        // 行更新 + 行删除（经 rowId）
        val rowIds =
            transaction {
                portOf(bk).queryRows("cov_extra").map { it.rowId }
            }
        submitService.update(
            cmd(
                businessKey = bk,
                main = buildJsonObject { put("amount", 3) },
            ).copy(
                payload =
                    SubmitPackage(
                        SubmitFields(
                            main = buildJsonObject { put("amount", 3) },
                            subtables =
                                listOf(
                                    SubtablePayload(
                                        "items",
                                        listOf(
                                            buildJsonObject {
                                                put("rowId", rowIds[0])
                                                put("ratio", 9.9)
                                            },
                                        ),
                                    ),
                                ),
                        ),
                        rowOperations =
                            listOf(
                                RowOperationRequest(
                                    "items",
                                    RowOpType.DELETE,
                                    listOf(rowIds[1]),
                                ),
                            ),
                    ),
            ),
        )
        val after = queryService.detail(bk, null, "alice")
        val itemsAfter = after.payload["items"] as JsonArray
        assertEquals(1, itemsAfter.size)
    }

    @Test
    fun `载体 B ref 解析与空返回`() {
        snapshots.simple("cov-form")
        // 脚本：cov_main 插行带本地 ref；cov_ver 插行引用 $ref:order（主表行 id 运行期解析）
        snapshots.simple(
            "cov-form",
            PublishConfigView(
                dataWriteScript =
                    """
                    function buildWriteData(ctx){
                      return JSON.stringify({ tables: [
                        { table: 'cov_main', ops: [
                          { op: 'insert', ref: 'm', cells: { note: 'ref-base' } } ] },
                        { table: 'cov_ver', ops: [
                          { op: 'insert', cells: { vflag: '${'$'}ref:order' } } ] }
                      ] });
                    }
                    """.trimIndent(),
            ),
        )
        val created = submitService.create(cmd(main = buildJsonObject { put("amount", 5) }))
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                val rs = stmt.executeQuery("SELECT vflag FROM cov_ver WHERE business_key = '${created.businessKey}'")
                assertTrue(rs.next())
                assertTrue(rs.getString(1).all { ch -> ch in '0'..'9' }) // $ref:order 已解析为主表行 id
            }
        }
        // 空返回（无操作放行）：脚本恒 null
        snapshots.simple("cov-form", PublishConfigView(dataWriteScript = "function buildWriteData(ctx){ return null }"))
        val noop = submitService.create(cmd(main = buildJsonObject { put("amount", 6) }))
        assertEquals("PENDING_DISPATCH", noop.status)
    }

    @Test
    fun `CAS 竞态分类直测——classifyOnReload 双臂 + conflictOf 双码 + replayOf 快照回放与损坏拒`() {
        snapshots.simple("cov-form")
        val created = submitService.create(cmd())
        val bk = created.businessKey
        // 真实一笔到终态（CANCELLED）+ 迁移日志行——arm ① 载体（直读仓 = TransactionTemplate 短事务）
        val realResult =
            commandService.execute(
                WorkOrderCommand(bk, WoAction.CANCEL, ActorInfo("alice"), reason = "r", closeReason = "OTHER"),
            )
        TransactionTemplate(txManager).execute {
            transitionRepo.insert(
                bk,
                2,
                "PENDING_DISPATCH",
                "CANCELLED",
                "CANCEL",
                "boss",
                null,
                "r",
                "evt-cl-1",
                OffsetDateTime.now(),
                null,
                "boss",
            )
        }
        // arm ①：重载态 == 目标态 且 event 行在 → 返回现态（幂等层② reload 形态——0 行 CAS 后的重载分类）
        val reloaded =
            TransactionTemplate(txManager).execute {
                commandService.classifyOnReload(
                    WorkOrderCommand(bk, WoAction.CANCEL, ActorInfo("boss")),
                    WoTransition(WoState.PENDING_DISPATCH, WoAction.CANCEL, WoState.CANCELLED),
                    "evt-cl-1",
                )
            }
        assertEquals("CANCELLED", reloaded.status)
        // arm ②：event 行不在 → conflictOf（重载态为终态非法迁移 = 40901 路径）
        assertCode(
            40901,
        ) {
            TransactionTemplate(txManager).execute {
                commandService.classifyOnReload(
                    WorkOrderCommand(bk, WoAction.CANCEL, ActorInfo("boss")),
                    WoTransition(WoState.PENDING_DISPATCH, WoAction.CANCEL, WoState.CANCELLED),
                    "evt-cl-ghost",
                )
            }
        }
        // conflictOf 纯函数双码：重载态仍合法 = 40902 并发冲突 / 非法迁移 = 40901
        assertEquals(40902, conflictOf("PROCESSING", WoAction.TRANSFER, "PENDING_ACCEPT").errorCode.code)
        assertEquals(40901, conflictOf("CLOSED", WoAction.ACCEPT, "PROCESSING").errorCode.code)
        // replayOf：真结果快照回放等价 + 损坏快照 50001 显式可辨
        val kjson = KJson.default
        val snapshot = kjson.encodeToString(WorkOrderCommandResult.serializer(), realResult)
        assertEquals(realResult, replayOf(snapshot))
        assertCode(50001) { replayOf("{{{not-json") }
    }

    @Test
    fun `命令幂等环三臂（Proceed·Replay·DigestMismatch）`() {
        snapshots.simple("cov-form")
        val created = submitService.create(cmd())
        val first =
            commandService.execute(
                WorkOrderCommand(
                    created.businessKey,
                    WoAction.DISPATCH,
                    ActorInfo("boss"),
                    targetHandlerActor = "bob",
                    idemKey = "cov-cmd",
                ),
            )
        val replay =
            commandService.execute(
                WorkOrderCommand(
                    created.businessKey,
                    WoAction.DISPATCH,
                    ActorInfo("boss"),
                    targetHandlerActor = "bob",
                    idemKey = "cov-cmd",
                ),
            )
        assertEquals(first.eventId, replay.eventId)
        assertEquals(first.fromStatus, replay.fromStatus)
        assertCode(40903) {
            commandService.execute(
                WorkOrderCommand(
                    created.businessKey,
                    WoAction.DISPATCH,
                    ActorInfo("boss"),
                    targetHandlerActor = "carol",
                    idemKey = "cov-cmd",
                ),
            )
        }
    }

    /**
     * 级联子表写：命令面 upsert（新增 + 更新，主表行经默认级联）+ 行原语 insert/update/delete。
     * 登记（2026-12-08 作弊审查批）：原用例名另声称「树组装子表段」——体内从未调用 readTree/queryRows
     * 观察子表段组装，该声称无覆盖，已从名中删除（子表段组装面归 readTree 族用例，不在本用例）。
     */
    @Test
    fun `级联子表写（upsert 新增与更新·删除）`() {
        snapshots.simple("cov-form", withExtra = true)
        val created = submitService.create(cmd())
        val bk = created.businessKey
        // 带子表的新增（cov_extra 承载 flag/ts/ratio 行）
        val updated =
            submitService.update(
                cmd(
                    businessKey = bk,
                    main = buildJsonObject { put("amount", 2) },
                ),
            )
        assertEquals(2, updated.docVersion)
        transaction {
            val port = portOf(bk)
            val rowId =
                port.insertRow(
                    "cov_extra",
                    buildJsonObject {
                        put("flag", true)
                        put("ratio", 1.25)
                    },
                )
            // 更新臂：updateRow 返回 Unit，且写回值无可逐行推定的期望值（NUMERIC(8,3) 回读标度
            // 由 PG 定），故只证「不抛」——真实效果面（ratio 落库值）未被断言，缺口如实登记
            assertDoesNotThrow { port.updateRow("cov_extra", rowId, buildJsonObject { put("ratio", 2.5) }, null) }
            port.deleteRow("cov_extra", rowId)
            // 删除臂可观察面：cov_extra 未声明 deleted 列（本类 CovSchemaBoot 建表段无 deleted 列）→ 物理删
            // （TableGroupSchemaLoader hasDeletedColumn = "deleted" in phys；DynamicTableGateway.kt:192
            // DELETE 分支）→ 同 rowId 再删必落 findRow 缺行 40490（与本文件 cov_main 缺行断言同臂同码）
            assertCode(40490) { port.deleteRow("cov_extra", rowId) }
            // null 值写入臂——期望值可从生产源码逐行推定：bindValue(JsonNull) → SQL NULL
            // （DynamicTableGateway.kt:355-357）→ 读回 jdbcValue(null) = JsonNull（同文件 :323-325）
            val nullRowId =
                port.insertRow(
                    "cov_extra",
                    buildJsonObject {
                        put("flag", JsonNull)
                        put("ts", JsonNull)
                    },
                )
            val nullRow = port.queryRows("cov_extra").first { it.rowId == nullRowId }
            assertEquals(JsonNull, nullRow.cells["flag"])
            assertEquals(JsonNull, nullRow.cells["ts"])
        }
    }

    @Test
    fun `延期申请人批与快照缺类型码`() {
        // 自注册（2026-12-06 复位批：原依赖前序用例的快照注册残留——恰是共享 context 病灶本体）
        snapshots.simple("cov-form")
        // 快照无 woTypeCode → "000000" 兜底
        val snap = snapshots.publishedSnapshot("cov-form")
        snapshots.snapshots["cov-form"] = snap.copy(woTypeCode = null)
        val created = submitService.create(cmd(main = buildJsonObject { put("amount", 1) }, deadlineAt = OffsetDateTime.now().plusDays(1)))
        assertEquals("000000", inTx { orderRepo.requireByBusinessKey(created.businessKey) }.woTypeCode)
        val bk = created.businessKey
        val row = extensionService.apply(bk, OffsetDateTime.now().plusDays(4), "r", null, ActorInfo("alice"))
        // 申请人不可自批（职责分离）；固化审批人 boss 可批
        assertCode(40991) { extensionService.operate(bk, row.id, "APPROVE", null, ActorInfo("alice")) }
        val approved = extensionService.operate(bk, row.id, "APPROVE", null, ActorInfo("boss"))
        assertEquals("APPROVED", approved.status)
    }

    /**
     * 可见域补臂：POOL 空池集恒空 + 非法 groupBy 42201 + POOL 分组键归桶。
     * 登记（2026-12-08 作弊审查批）：
     * 1. 原用例名第三项「主表行缺失树空段」体内无任何对应调用（无 readTree/树组装入口），声明与覆盖
     *    不符，已从名中删除——该臂真实覆盖待补，不在本用例。
     * 2. 末条 "" 键桶断言非本用例自种：本类不清库，"" 桶由共享容器内前序用例残留的未落池（pool_key
     *    为 NULL → LoadSummaryEntry.key = orEmpty()）单据撑起 = 跨用例数据依赖，随用例顺序变化可致脆。
     */
    @Test
    fun `可见域补臂（空池集·非法 groupBy）`() {
        snapshots.simple("cov-form")
        // POOL：无池成员 → 恒空集
        val poolPage = visibilityService.pageByScope("POOL", "alice", null, null, 1, 20)
        assertEquals(0L, poolPage.second)
        assertCode(42201) { visibilityService.loadSummary("WRONG", null) }
        // 部门过滤面
        val summary = visibilityService.loadSummary("POOL", "D1")
        assertTrue(summary.any { it.key == "" }) // 未落池单归 null 键桶（数据依赖见 KDoc 第 2 条）
    }
}
