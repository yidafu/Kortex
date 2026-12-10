package dev.yidafu.kortex.runtime.formdata

import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.web.GlobalExceptionHandler
import dev.yidafu.kortex.common.web.KortexWebConfiguration
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchOutcome
import dev.yidafu.kortex.intake.core.credential.IntakeCredentialService
import dev.yidafu.kortex.intake.core.credential.IssueCredentialCommand
import dev.yidafu.kortex.intake.core.idempotency.IdempotencyPortImpl
import dev.yidafu.kortex.intake.domain.repository.IntakeCredentialRepository
import dev.yidafu.kortex.intake.domain.repository.IntakeIdempotencyRepository
import dev.yidafu.kortex.intake.domain.table.FieldMappingCarrier
import dev.yidafu.kortex.intake.domain.table.PayloadMappingCarrier
import dev.yidafu.kortex.intake.infra.auth.IntakeAuthConfiguration
import dev.yidafu.kortex.intake.infra.auth.OpenApiSignature
import dev.yidafu.kortex.intake.web.open.OpenApiController
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.BindingView
import dev.yidafu.kortex.runtime.api.DeptRef
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.GateStartApproval
import dev.yidafu.kortex.runtime.api.OrgMembershipPort
import dev.yidafu.kortex.runtime.api.PublishConfigView
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.SlaDocumentClockPort
import dev.yidafu.kortex.runtime.api.SnapshotFieldView
import dev.yidafu.kortex.runtime.api.WoTypeApi
import dev.yidafu.kortex.runtime.api.WorkOrderApprovalPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchTrigger
import dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitService
import dev.yidafu.kortex.runtime.formdata.core.OpenFormDataSubmitAdapter
import dev.yidafu.kortex.runtime.formdata.core.takeover.WriteTakeoverDispatcher
import dev.yidafu.kortex.runtime.formdata.core.validation.RuntimeValidationConfiguration
import dev.yidafu.kortex.runtime.formdata.core.workorder.GateService
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService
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
import java.sql.Connection
import javax.sql.DataSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.web.client.RestClient
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/*
 * I3 开放面机器建单全链 IT（真 AK 验签链 + 真 HTTP + 真建单步序）：
 * AK 凭证种子（六操作真身）→ 三头签名 → POST /api/open/form-data → 断言盖戳四元组落 kx_work_order
 * （channel=API 定值 / source_system / started_by=sys:* / started_by_name）+ 发号 + 默认级联 + 幂等
 * 重放同单不重复建单 + 同键异摘要 40903 + 非法 AK 三态同码 40141 + 缺幂等键 42202 + 详情读占位
 * 验签后 404。intake 组件经 testImplementation 边入测（非域间编译依赖——runtime build 脚本既有登记）。
 */
@SpringBootTest(
    classes = [OpenFaceIT.Cfg::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["kortex.crypto.key=it-crypto-key-7f3a9c41d2"],
)
class OpenFaceIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        init {
            pg.start()
        }

        private const val OPEN_PATH = "/api/open/form-data"
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        // runtime 写面全链（创建步序 + 自动派单 + 接管 + 仓族）
        DocumentSubmitService::class,
        WorkOrderCommandService::class,
        GateService::class,
        WoGateRepository::class,
        OpenFormDataSubmitAdapter::class,
        WriteTakeoverDispatcher::class,
        GatewayBusinessDataWritePort::class,
        TableGroupSchemaLoader::class,
        DynamicTableGateway::class,
        FormDataChangeRecorder::class,
        WorkOrderRepository::class,
        WorkOrderTransitionRepository::class,
        WorkOrderPoolRepository::class,
        FormDataVersionRepository::class,
        RuntimeValidationConfiguration::class,
        BoundScriptEvaluator::class,
        ScriptFunctionRegistry::class,
        // intake 开放面（验签链 + 幂等底座 + 控制器）
        IntakeCredentialService::class,
        IntakeCredentialRepository::class,
        IdempotencyPortImpl::class,
        IntakeIdempotencyRepository::class,
        IntakeAuthConfiguration::class,
        OpenApiController::class,
        // 平台横切（信封 converter + /api 前缀 + 全局异常收口）
        KortexWebConfiguration::class,
        GlobalExceptionHandler::class,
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
        fun snapshots(): FakeSnapshotApi = FakeSnapshotApi()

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
        fun schemaBoot(ds: DataSource): OpenSchemaBoot = OpenSchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = V2/V3/V4/V9 迁移真身 + 业务动态表（主表 wo_it_record——建模声明列形态） */
    class OpenSchemaBoot(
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
                    "V9__intake.sql",
                ).joinToString("\n") {
                    OpenSchemaBoot::class.java.classLoader
                        .getResource(it)!!
                        .readText()
                }
            val business =
                """
                CREATE TABLE wo_it_record (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    business_key VARCHAR(64) NOT NULL,
                    amount NUMERIC(12, 2),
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
            ds.connection.use { conn: Connection ->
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

        override fun onCreated(
            businessKey: String,
            deadlineAt: String?,
            startedAt: String,
            slaKey: String?,
            docStatus: String,
        ) {
            calls += "onCreated"
        }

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

    class FakeOrgPort : OrgMembershipPort {
        override fun isPoolMember(
            poolKey: String,
            actor: String,
        ): Boolean = false

        override fun poolsOf(actor: String): List<String> = emptyList()

        override fun deptSubtreeOf(actor: String): List<String> = emptyList()

        override fun isActive(actor: String): Boolean = true

        override fun superiorOf(actor: String): String? = null

        override fun deptOf(actor: String): DeptRef? = DeptRef("ROOT", "未解析部门")
    }

    class FakeDispatchPort : WorkOrderDispatchPort {
        override fun resolveForWorkOrder(trigger: WorkOrderDispatchTrigger): WorkOrderDispatchOutcome =
            WorkOrderDispatchOutcome(null, null, null, emptyList(), degraded = true, fallbackLevel = "EMPTY")
    }

    class FakeSnapshotApi : FormSnapshotApi {
        val snapshots = mutableMapOf<String, PublishedSnapshot>()

        fun register(formKey: String) {
            snapshots[formKey] =
                PublishedSnapshot(
                    formKey = formKey,
                    version = 1,
                    woTypeCode = "030101",
                    bizPrefix = "IT",
                    fields =
                        listOf(
                            SnapshotFieldView("amount", "金额", "decimal", "number-input"),
                            SnapshotFieldView("note", "备注", "string", "text-input"),
                        ),
                    bindings =
                        listOf(
                            BindingView("amount", "wo_it_record", "amount"),
                            BindingView("note", "wo_it_record", "note"),
                        ),
                    publishConfig = PublishConfigView(),
                )
        }

        override fun publishedSnapshot(formKey: String): PublishedSnapshot = snapshots[formKey] ?: error("测试快照未注册：$formKey")

        override fun snapshotOf(businessKey: String): PublishedSnapshot = snapshots.getValue("it-form")
    }

    // ------------------------------------------------------------------ HTTP 与造数辅助

    @Autowired
    private lateinit var credentialService: IntakeCredentialService

    @Autowired
    private lateinit var dataSource: DataSource

    @Autowired
    private lateinit var snapshots: FakeSnapshotApi

    @LocalServerPort
    private var port: Int = 0

    private data class Resp(
        val status: Int,
        val body: String,
    )

    private fun client(): RestClient = RestClient.builder().baseUrl("http://127.0.0.1:$port").build()

    private fun signedHeaders(
        secret: String,
        appKey: String,
        method: String,
        pathAndQuery: String,
        body: ByteArray,
        idemKey: String?,
    ): Map<String, String> {
        val ts = System.currentTimeMillis().toString()
        val headers =
            mutableMapOf(
                OpenApiSignature.HEADER_ACCESS_KEY to appKey,
                OpenApiSignature.HEADER_TIMESTAMP to ts,
                OpenApiSignature.HEADER_SIGNATURE to OpenApiSignature.sign(secret, method, pathAndQuery, body, ts),
            )
        if (idemKey != null) headers["Idempotency-Key"] = idemKey
        return headers
    }

    private fun postOpen(
        body: ByteArray,
        headers: Map<String, String>,
    ): Resp {
        var spec =
            client()
                .post()
                .uri(OPEN_PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
        headers.forEach { (k, v) -> spec = spec.header(k, v) }
        return spec.exchange { _, response -> Resp(response.statusCode.value(), response.bodyTo(String::class.java).orEmpty()) }
    }

    private fun getOpen(
        path: String,
        headers: Map<String, String>,
    ): Resp {
        var spec = client().get().uri(path)
        headers.forEach { (k, v) -> spec = spec.header(k, v) }
        return spec.exchange { _, response -> Resp(response.statusCode.value(), response.bodyTo(String::class.java).orEmpty()) }
    }

    /** AK 凭证种子（六操作真身签发——channel=API + payloadMapping 锚 it-form） */
    private fun issuedSecret(
        systemKey: String,
        displayName: String = "$systemKey 显示名",
    ): Triple<String, String, String> {
        val issued =
            credentialService.issue(
                IssueCredentialCommand(
                    appName = "open-face-it-$systemKey",
                    systemKey = systemKey,
                    displayName = displayName,
                    channel = "API",
                    payloadMapping =
                        PayloadMappingCarrier(
                            formKey = "it-form",
                            fieldMap = listOf(FieldMappingCarrier(path = "note", from = "$.note")),
                        ),
                    pullConfig = null,
                    dedupWindowSeconds = null,
                    remark = null,
                ),
            )
        return Triple(issued.row.appKey, issued.appSecret, displayName)
    }

    private fun createBody(
        note: String,
        amount: Double = 88.5,
    ): ByteArray =
        """
        {"formKey":"it-form","payload":{"main":{"amount":$amount,"note":"$note"}},"title":"开放建单","priority":"HIGH"}
        """.trimIndent()
            .toByteArray()

    private fun queryOne(
        sql: String,
        column: String,
    ): String? =
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(sql).use { rs ->
                    if (rs.next()) rs.getString(column) else null
                }
            }
        }

    private fun count(sql: String): Int =
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(sql).use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }

    // ------------------------------------------------------------------ 全链主用例

    @Test
    fun `API 通道建单全链（验签→盖戳四元组→发号→默认级联→信封）`() {
        snapshots.register("it-form")
        val (appKey, secret, displayName) = issuedSecret(systemKey = "open-it-main")
        val body = createBody(note = "机器单", amount = 66.5)
        val resp = postOpen(body, signedHeaders(secret, appKey, "POST", OPEN_PATH, body, "open-it-main-1"))
        assertEquals(200, resp.status)
        val envelope = Json.parseToJsonElement(resp.body).jsonObject
        assertEquals(0, envelope["code"]!!.jsonPrimitive.content.toInt())
        val businessKey = envelope["data"]!!.jsonObject["businessKey"]!!.jsonPrimitive.content
        assertTrue(businessKey.startsWith("IT"))
        // 盖戳四元组落 kx_work_order（R5——机器主体 sys:* + 渠道溯源双列）
        assertEquals("API", queryOne("SELECT source_channel FROM kx_work_order WHERE business_key = '$businessKey'", "source_channel"))
        assertEquals(
            "open-it-main",
            queryOne("SELECT source_system FROM kx_work_order WHERE business_key = '$businessKey'", "source_system"),
        )
        assertEquals("sys:open-it-main", queryOne("SELECT started_by FROM kx_work_order WHERE business_key = '$businessKey'", "started_by"))
        assertEquals(
            displayName,
            queryOne("SELECT started_by_name FROM kx_work_order WHERE business_key = '$businessKey'", "started_by_name"),
        )
        // stub 派单空结果 = 保持待分派
        assertEquals("PENDING_DISPATCH", queryOne("SELECT status FROM kx_work_order WHERE business_key = '$businessKey'", "status"))
        // 默认级联：主表业务行已写
        assertEquals("机器单", queryOne("SELECT note FROM wo_it_record WHERE business_key = '$businessKey'", "note"))
    }

    @Test
    fun `幂等重放同单（同键二次调用同 businessKey 不重复建单）`() {
        snapshots.register("it-form")
        val (appKey, secret, _) = issuedSecret(systemKey = "open-it-replay")
        val body = createBody(note = "重放单")
        val headers = signedHeaders(secret, appKey, "POST", OPEN_PATH, body, "open-it-replay-1")
        val first = postOpen(body, headers)
        assertEquals(200, first.status)
        val firstKey =
            Json
                .parseToJsonElement(first.body)
                .jsonObject["data"]!!
                .jsonObject["businessKey"]!!
                .jsonPrimitive.content
        // 同键同体重放：回放首响应
        val replay = postOpen(body, headers)
        assertEquals(200, replay.status)
        val replayKey =
            Json
                .parseToJsonElement(replay.body)
                .jsonObject["data"]!!
                .jsonObject["businessKey"]!!
                .jsonPrimitive.content
        assertEquals(firstKey, replayKey)
        // 不重复建单（行计数 = 1）
        assertEquals(1, count("SELECT count(*) FROM kx_work_order WHERE business_key = '$firstKey'"))
    }

    @Test
    fun `幂等键冲突支路（同键异摘要 40903）`() {
        snapshots.register("it-form")
        val (appKey, secret, _) = issuedSecret(systemKey = "open-it-conflict")
        val first =
            postOpen(
                createBody(note = "首摘要"),
                signedHeaders(secret, appKey, "POST", OPEN_PATH, createBody(note = "首摘要"), "open-it-conflict-1"),
            )
        assertEquals(200, first.status)
        // 同键异体（payload.main 变 → 步序摘要变）→ 40903
        val conflict =
            postOpen(
                createBody(note = "异摘要"),
                signedHeaders(secret, appKey, "POST", OPEN_PATH, createBody(note = "异摘要"), "open-it-conflict-1"),
            )
        assertEquals(409, conflict.status)
        val envelope = Json.parseToJsonElement(conflict.body).jsonObject
        assertEquals(40903, envelope["code"]!!.jsonPrimitive.content.toInt())
        assertEquals("IDEMPOTENCY_DIGEST_MISMATCH", envelope["messageKey"]!!.jsonPrimitive.content)
    }

    @Test
    fun `非法 AK 与停用凭证三态同码 40141（信封线格式一致）`() {
        val body = createBody(note = "拒绝单")
        // 不存在
        run {
            val headers = signedHeaders("whatever-secret", "ak-" + "9".repeat(20), "POST", OPEN_PATH, body, "open-it-invalid-1")
            val resp = postOpen(body, headers)
            assertEquals(401, resp.status)
            val envelope = Json.parseToJsonElement(resp.body).jsonObject
            assertEquals(40141, envelope["code"]!!.jsonPrimitive.content.toInt())
            assertEquals("OPEN_AUTH_KEY_INVALID", envelope["messageKey"]!!.jsonPrimitive.content)
            assertEquals(setOf("code", "message", "messageKey"), envelope.keys)
        }
        // 停用（DISABLED）
        run {
            val (appKey, secret, _) = issuedSecret(systemKey = "open-it-disabled")
            val id =
                credentialService
                    .page(1, 200)
                    .items
                    .last { it.appKey == appKey }
                    .id
            credentialService.disable(id)
            val resp = postOpen(body, signedHeaders(secret, appKey, "POST", OPEN_PATH, body, "open-it-disabled-1"))
            assertEquals(401, resp.status)
            assertEquals(
                40141,
                Json
                    .parseToJsonElement(resp.body)
                    .jsonObject["code"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )
        }
    }

    @Test
    fun `缺幂等键 42202（开放创建面必填）`() {
        snapshots.register("it-form")
        val (appKey, secret, _) = issuedSecret(systemKey = "open-it-nokey")
        val body = createBody(note = "缺键单")
        val resp = postOpen(body, signedHeaders(secret, appKey, "POST", OPEN_PATH, body, idemKey = null))
        assertEquals(422, resp.status)
        val envelope = Json.parseToJsonElement(resp.body).jsonObject
        assertEquals(42202, envelope["code"]!!.jsonPrimitive.content.toInt())
        assertEquals("IDEMPOTENCY_KEY_MISSING", envelope["messageKey"]!!.jsonPrimitive.content)
    }

    @Test
    fun `详情读占位（验签通过后 404——契约占位无实现端点）`() {
        val (appKey, secret, _) = issuedSecret(systemKey = "open-it-get404")
        val path = "/api/open/form-data/IT-NOT-EXIST"
        val resp = getOpen(path, signedHeaders(secret, appKey, "GET", path, ByteArray(0), null))
        // 404 同时承担两面：验签已通过（未过是 401/403，永不为 404）+ 该路径无实现端点。
        // 缺口登记——本断言不区分「无 handler 的 404」与「实现后端按业务缺失返 404」，
        // 真端点落地后此例会静默改义；届时须补信封码/messageKey 才能钉住「占位」语义。
        assertEquals(404, resp.status)
    }
}
