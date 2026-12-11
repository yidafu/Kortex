package dev.yidafu.kortex.design.modeling.form

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.design.api.WORK_ORDER_DISPATCH_NODE_KEY
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.FormDefService
import dev.yidafu.kortex.design.modeling.form.core.FormDraftSaveCmd
import dev.yidafu.kortex.design.modeling.form.core.FormDraftService
import dev.yidafu.kortex.design.modeling.form.core.FormExchangeService
import dev.yidafu.kortex.design.modeling.form.core.FormFieldService
import dev.yidafu.kortex.design.modeling.form.core.FormLayoutService
import dev.yidafu.kortex.design.modeling.form.core.FormPreviewCmd
import dev.yidafu.kortex.design.modeling.form.core.FormPreviewService
import dev.yidafu.kortex.design.modeling.form.core.FormPublishService
import dev.yidafu.kortex.design.modeling.form.core.FormReferenceAnalyzer
import dev.yidafu.kortex.design.modeling.form.core.FormVersionQueryService
import dev.yidafu.kortex.design.modeling.form.core.binding.FieldBindingService
import dev.yidafu.kortex.design.modeling.form.core.flowform.FakeFlowFormPort
import dev.yidafu.kortex.design.modeling.form.core.flowform.FlowFormAssetSourceAdapter
import dev.yidafu.kortex.design.modeling.form.core.flowform.FlowFormListService
import dev.yidafu.kortex.design.modeling.form.core.flowform.FlowFormReadService
import dev.yidafu.kortex.design.modeling.form.core.flowform.FormDraftDirtySourceAdapter
import dev.yidafu.kortex.design.modeling.form.core.flowform.FormReleasePortAdapter
import dev.yidafu.kortex.design.modeling.form.core.flowform.NodeBindingService
import dev.yidafu.kortex.design.modeling.form.core.flowform.NodeDispatchService
import dev.yidafu.kortex.design.modeling.form.core.flowform.PreviewService
import dev.yidafu.kortex.design.modeling.form.core.flowform.TableGroupDraftStoreAdapter
import dev.yidafu.kortex.design.modeling.form.core.flowform.TableGroupOwnerLocker
import dev.yidafu.kortex.design.modeling.form.core.flowform.TableGroupOwnerRegistryAdapter
import dev.yidafu.kortex.design.modeling.form.core.flowform.WorkOrderDispatchService
import dev.yidafu.kortex.design.modeling.form.core.port.QuickJsScriptEvaluatorAdapter
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadAdapter
import dev.yidafu.kortex.design.modeling.form.core.port.WoTypeQueryAdapter
import dev.yidafu.kortex.design.modeling.form.core.port.WoTypeQueryPort
import dev.yidafu.kortex.design.modeling.form.core.publish.Check01Keys
import dev.yidafu.kortex.design.modeling.form.core.publish.Check02Immutability
import dev.yidafu.kortex.design.modeling.form.core.publish.Check03Binding
import dev.yidafu.kortex.design.modeling.form.core.publish.Check05WidgetCompat
import dev.yidafu.kortex.design.modeling.form.core.publish.Check07Subtable
import dev.yidafu.kortex.design.modeling.form.core.publish.Check08Conditions
import dev.yidafu.kortex.design.modeling.form.core.publish.Check09Scripts
import dev.yidafu.kortex.design.modeling.form.core.publish.Check10Deadline
import dev.yidafu.kortex.design.modeling.form.core.publish.Check11SchemaDrift
import dev.yidafu.kortex.design.modeling.form.core.publish.Check12Bindings
import dev.yidafu.kortex.design.modeling.form.core.publish.Check13Blocks
import dev.yidafu.kortex.design.modeling.form.core.publish.Check18NodeBindings
import dev.yidafu.kortex.design.modeling.form.core.publish.Check19NodeDispatch
import dev.yidafu.kortex.design.modeling.form.core.publish.Check20GateKeys
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotAssembler
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotPayload
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldSaveCmd
import dev.yidafu.kortex.design.modeling.form.core.widget.WidgetRegistryService
import dev.yidafu.kortex.design.modeling.form.domain.repository.FieldBindingRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormLayoutRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormTableGroupRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormWidgetRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefTable
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldTable
import dev.yidafu.kortex.design.modeling.form.domain.table.FormLayoutTable
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.modeling.form.domain.table.FormVersionTable
import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetTable
import dev.yidafu.kortex.design.modeling.form.domain.table.TableGroupRole
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import dev.yidafu.kortex.design.modeling.form.infra.bridge.FormBindingLookupAdapter
import dev.yidafu.kortex.design.modeling.form.infra.seed.DesignWidgetSeeder
import dev.yidafu.kortex.design.modeling.table.core.SchemaExecutionService
import dev.yidafu.kortex.design.modeling.table.core.SchemaPlanService
import dev.yidafu.kortex.design.modeling.table.core.SchemaReviewService
import dev.yidafu.kortex.design.modeling.table.core.TableModelService
import dev.yidafu.kortex.design.modeling.table.core.TableRegistryService
import dev.yidafu.kortex.design.modeling.table.domain.repository.DdlChangeLogRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaChangeRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaPlanRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaVersionRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.TableRegistryRepository
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryTable
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.design.modeling.table.infra.ddl.DdlExecutor
import dev.yidafu.kortex.design.modeling.table.infra.ddl.DdlRenderer
import dev.yidafu.kortex.design.modeling.table.infra.introspect.CurrentSchemaReader
import dev.yidafu.kortex.design.wotype.core.WoTypeQueryService
import dev.yidafu.kortex.design.wotype.domain.repository.WoTypeRepository
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeStatus
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeTable
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.dispatch.api.DispatchDslStep
import dev.yidafu.kortex.flow.api.ApprovalTemplateReadPort
import dev.yidafu.kortex.flow.api.ApprovalTemplateRef
import dev.yidafu.kortex.flow.api.CompileIssueValue
import dev.yidafu.kortex.flow.api.FlowFormReleasePort
import dev.yidafu.kortex.flow.api.ProcessBlockModeRef
import dev.yidafu.kortex.flow.api.ProcessNodeBindingRef
import dev.yidafu.kortex.flow.api.ProcessNodeDispatchRef
import dev.yidafu.kortex.flow.api.ProcessNodeRef
import dev.yidafu.kortex.flow.api.ReleaseDetailValue
import dev.yidafu.kortex.flow.api.ReleaseResultValue
import dev.yidafu.kortex.flow.api.ReleaseSummaryValue
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.GateBindingView
import dev.yidafu.kortex.runtime.api.PublishConfigView
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.sql.DataSource
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/*
 * 表单子域全链 IT（Testcontainers 真 PG；A2 验证面）：
 * 种子（24 BUILTIN + 幂等三态）→ 建单（键校验/绑定四守卫）→ 字段（谓词族/废弃/不可变/定稿）
 * → 布局 → 绑定（全量替换/owner 锁）→ 发布（校验链/快照/事件/幂等防呆）→ 版本读面。
 * 建表 = 执行 V1 迁移 SQL 真身（test resources 挂 app migrations 目录，与生产通道 Liquibase 同一文件）。
 */

@SpringBootTest(classes = [FormModelingIT.Cfg::class])
class FormModelingIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        private val SHARED_SCRIPT_EVALUATOR =
            QuickJsScriptEvaluatorAdapter(
                BoundScriptEvaluator(
                    ScriptFunctionRegistry(
                        SpiRegistry(
                            PluginStateSource { true },
                        ),
                        emptyList(),
                    ),
                ),
            )

        @JvmStatic
        @BeforeAll
        fun startContainer() {
            pg.start()
        }
    }

    class RecordingOutbox : OutboxPublisher {
        val events = mutableListOf<KEvent>()

        override fun publish(event: KEvent) {
            events += event
        }
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        FormDefService::class,
        FormExchangeService::class,
        FormReferenceAnalyzer::class,
        FormFieldService::class,
        FormLayoutService::class,
        FormDraftService::class,
        FormPreviewService::class,
        FormPublishService::class,
        WorkOrderDispatchService::class,
        FlowFormAssetSourceAdapter::class,
        FlowFormReadService::class,
        FormDraftDirtySourceAdapter::class,
        FlowFormListService::class,
        FormReleasePortAdapter::class,
        TableGroupDraftStoreAdapter::class,
        TableGroupOwnerRegistryAdapter::class,
        TableGroupOwnerLocker::class,
        PreviewService::class,
        NodeBindingService::class,
        NodeDispatchService::class,
        FormVersionQueryService::class,
        WidgetRegistryService::class,
        FieldBindingService::class,
        TableRegistryReadAdapter::class,
        WoTypeQueryAdapter::class,
        WoTypeQueryService::class,
        FormDefRepository::class,
        FormFieldRepository::class,
        FormLayoutRepository::class,
        FormTableGroupRepository::class,
        FormVersionRepository::class,
        FormWidgetRepository::class,
        FieldBindingRepository::class,
        WoTypeRepository::class,
        TableModelService::class,
        FormBindingLookupAdapter::class,
        SchemaPlanService::class,
        SchemaReviewService::class,
        SchemaExecutionService::class,
        TableRegistryService::class,
        TableRegistryRepository::class,
        SchemaPlanRepository::class,
        SchemaChangeRepository::class,
        SchemaVersionRepository::class,
        DdlChangeLogRepository::class,
        CurrentSchemaReader::class,
        DdlExecutor::class,
        Check01KeysBean::class,
        Check02Bean::class,
        Check03Bean::class,
        Check05Bean::class,
        Check07Bean::class,
        Check08Bean::class,
        Check10Bean::class,
        Check11Bean::class,
        Check12Bean::class,
        Check13Bean::class,
        Check09Bean::class,
        Check18Bean::class,
        Check19Bean::class,
        Check20GateKeys::class,
        DesignWidgetSeeder::class,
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
        fun ddlRenderer(): DdlRenderer = DdlRenderer

        @Bean
        fun outbox(): RecordingOutbox = RecordingOutbox()

        @Bean
        fun auditRecorder(): AuditRecorder = NoOpAuditRecorder

        /** 流程草稿轴端口契约 fake（发布链 userTaskRefs 上下文供源——桥真身归 app 侧 IT/E2E） */
        @Bean
        fun flowFormAssetReadPort(): FakeFlowFormPort = FakeFlowFormPort()

        /** 发布基线端口契约 fake（清单 PUBLISHED 投影供源——台账真身归 flow IT/app） */
        @Bean
        fun flowFormReleasePort(): FakeFlowFormReleasePort = FakeFlowFormReleasePort()

        @Bean
        fun approvalTemplates(): ApprovalTemplateReadPort =
            object : ApprovalTemplateReadPort {
                override fun templateRefOf(defKey: String): ApprovalTemplateRef? =
                    if (defKey == "std-approval") ApprovalTemplateRef(defKey, "PUBLISHED", false) else null
            }

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = 执行 V1 迁移 SQL 真身 */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val sql =
                listOf(
                    "V1__design_modeling.sql",
                    "V3__runtime_work_order.sql",
                    "V9__flow.sql",
                ).joinToString("\n") {
                    SchemaBoot::class.java.classLoader
                        .getResource(it)!!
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
                conn.createStatement().use { stmt -> statements.forEach { stmt.execute(it) } }
            }
        }
    }

    // 校验链 bean（@Component 扫描在切片上下文不生效——显式装配；#13 块归属随 C7 P6.3）
    class Check01KeysBean : Check01Keys()

    class Check02Bean : Check02Immutability()

    class Check03Bean : Check03Binding()

    class Check05Bean : Check05WidgetCompat()

    class Check07Bean : Check07Subtable()

    class Check08Bean : Check08Conditions()

    class Check10Bean : Check10Deadline()

    class Check11Bean : Check11SchemaDrift()

    class Check12Bean : Check12Bindings()

    class Check13Bean : Check13Blocks()

    class Check09Bean : Check09Scripts(SHARED_SCRIPT_EVALUATOR)

    class Check18Bean : Check18NodeBindings()

    class Check19Bean : Check19NodeDispatch(SHARED_SCRIPT_EVALUATOR, null)

    @Autowired lateinit var defService: FormDefService

    @Autowired lateinit var fieldService: FormFieldService

    @Autowired lateinit var layoutService: FormLayoutService

    @Autowired lateinit var draftService: FormDraftService

    @Autowired lateinit var formPreviewService: FormPreviewService

    @Autowired lateinit var publishService: FormPublishService

    @Autowired lateinit var workOrderDispatch: WorkOrderDispatchService

    @Autowired lateinit var flowFormRead: FlowFormReadService

    @Autowired lateinit var versionQueryService: FormVersionQueryService

    @Autowired lateinit var widgetRegistry: WidgetRegistryService

    @Autowired lateinit var bindingService: FieldBindingService

    @Autowired lateinit var woTypeQuery: WoTypeQueryService

    @Autowired lateinit var tableModelService: TableModelService

    @Autowired lateinit var planService: SchemaPlanService

    @Autowired lateinit var reviewService: SchemaReviewService

    @Autowired lateinit var executionService: SchemaExecutionService

    @Autowired lateinit var tableRegistryService: TableRegistryService

    @Autowired lateinit var registryRepo: TableRegistryRepository

    @Autowired lateinit var defRepo: FormDefRepository

    @Autowired lateinit var fieldRepo: FormFieldRepository

    @Autowired lateinit var bindingRepo: FieldBindingRepository

    @Autowired lateinit var formVersionRepo: FormVersionRepository

    @Autowired lateinit var widgetRepo: FormWidgetRepository

    @Autowired lateinit var woTypeRepo: WoTypeRepository

    @Autowired lateinit var groupRepo: FormTableGroupRepository

    @Autowired lateinit var flowPort: FakeFlowFormPort

    @Autowired lateinit var fakeReleasePort: FakeFlowFormReleasePort

    @Autowired lateinit var releasePortAdapter: FormReleasePortAdapter

    @Autowired lateinit var listService: FlowFormListService

    @Autowired lateinit var previewService: PreviewService

    @Autowired lateinit var outbox: RecordingOutbox

    @Autowired lateinit var seeder: DesignWidgetSeeder

    @Autowired lateinit var woTypePort: WoTypeQueryPort

    @Autowired lateinit var txTemplate: TransactionTemplate

    @Autowired lateinit var exchangeService: FormExchangeService

    @Autowired lateinit var referenceAnalyzer: FormReferenceAnalyzer

    private fun <T> tx(block: () -> T): T = txTemplate.execute { block() }!!

    @BeforeEach
    fun actor() {
        ActorContext.set(ActorSnapshot(username = "it-actor"))
    }

    @AfterEach
    fun clearActor() {
        ActorContext.clear()
    }

    private fun woType(
        code: String,
        name: String,
        level: Int,
        parent: String,
        prefix: String?,
        status: WoTypeStatus = WoTypeStatus.ENABLED,
    ) {
        tx {
            WoTypeTable.insert {
                it[typeCode] = code
                it[WoTypeTable.name] = name
                it[WoTypeTable.level] = level
                it[parentCode] = parent
                it[WoTypeTable.prefix] = prefix
                it[WoTypeTable.status] = status.name
                it[createBy] = "it"
                it[createTime] = OffsetDateTime.now(ZoneOffset.UTC)
                it[updateBy] = "it"
                it[updateTime] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
    }

    private fun cmd(
        key: String,
        dataType: String = "string",
        widget: String = "input",
        parent: String? = null,
        semanticRole: String? = null,
        label: String = key,
        extJson: JsonElement? = null,
        sortNo: Int = 0,
        groupName: String? = null,
    ): FieldSaveCmd =
        FieldSaveCmd(
            key,
            parent,
            label,
            dataType,
            widget,
            false,
            false,
            false,
            null,
            true,
            semanticRole,
            "NONE",
            sortNo,
            groupName,
            extJson,
        )

    /** 块目录布局（R13：layout blocks 段平铺目录；发布 Check13 / 快照 blocks 消费） */
    private fun blocksLayout(vararg keys: String): JsonObject =
        buildJsonObject {
            put(
                "blocks",
                buildJsonArray {
                    keys.forEachIndexed { i, key ->
                        add(
                            buildJsonObject {
                                put("blockKey", key)
                                put("title", "区块-$key")
                                put("sortNo", i + 1)
                            },
                        )
                    }
                },
            )
        }

    private fun activeTable(
        tableName: String,
        vararg cols: ColumnDef,
    ) {
        tableModelService.createTable(TableModelService.CreateCmd(tableName, "IT 表", TableRole.MAIN, TableStructure(cols.toList())))
        val plan = planService.generate(tableName)
        reviewService.approve(plan.id)
        executionService.execute(plan.id)
    }

    @Test
    fun `种子幂等三态与查询门面`() {
        seeder.ensureSeeded() // 首轮已在 ApplicationReadyEvent 插入；此处显式再走一轮断言幂等
        assertTrue(widgetRegistry.list(1, 200, null, null, null, null).second >= 24) // 收口轮 CUSTOM 组件可能先行入库

        // CUSTOM 占位行不动 + BUILTIN 行结构刷新（第二轮幂等）
        tx {
            FormWidgetTable.update({ FormWidgetTable.widgetKey eq "geolocation" }) { it[assetSource] = WidgetSource.CUSTOM.name }
        }
        seeder.ensureSeeded()
        assertEquals("定位", widgetRegistry.get("geolocation").name)

        // 默认解析：精确作用域优先、NULL 通用兜底
        assertEquals("input", widgetRegistry.resolveDefault("string", null)?.widgetKey)
        assertEquals("select", widgetRegistry.resolveDefault("enum", null)?.widgetKey)
        assertEquals("select", widgetRegistry.resolveDefault("enum", "FLAT")?.widgetKey)
        assertEquals("tree-select", widgetRegistry.resolveDefault("enum", "TREE")?.widgetKey)
        assertEquals(null, widgetRegistry.resolveDefault("no_such", null))

        // 过滤面（非法枚举过滤值的 42201 收口在 web 控制器层——kover 排除面，不入 IT）
        assertEquals(23, widgetRegistry.list(1, 200, WidgetSource.BUILTIN, null, null, null).second) // geolocation 已转 CUSTOM 占位
        assertContains(widgetRegistry.list(1, 200, null, null, null, "金额").first.map { it.widgetKey }, "amount-input")

        val missing = assertFailsWith<KortexException> { widgetRegistry.get("nope") }
        assertEquals(40427, missing.errorCode.code)
        assertEquals(0, widgetRegistry.detail("rich-editor").second.size) // 无人引用的组件（input 已被前序测试字段引用）
    }

    @Test
    fun `wotype 查询与 isLaunchable 组合谓词`() {
        woType("020000", "巡检", 1, "", null)
        woType("020200", "管网巡检", 2, "020000", "XJ01")
        woType("020203", "漏损巡检", 3, "020200", "XJ03")
        woType("020300", "停用类", 2, "020000", "TD01", status = WoTypeStatus.DISABLED)
        woType("020301", "停用子类", 3, "020300", "TD03")
        woType("020400", "无前缀类", 2, "020000", null)

        assertTrue(woTypeQuery.isLaunchable("020203"))
        assertFalse(woTypeQuery.isLaunchable("020000")) // 一级
        assertFalse(woTypeQuery.isLaunchable("020301")) // 祖先停用
        assertFalse(woTypeQuery.isLaunchable("020400")) // 无前缀
        assertFalse(woTypeQuery.isLaunchable("999999")) // 不存在
        assertEquals(null, woTypeQuery.get("888888"))
    }

    @Test
    fun `建单键校验与绑定四守卫`() {
        woType("030000", "营帐", 1, "", null)
        woType("030100", "营帐一类", 2, "030000", "YZ01")

        val created =
            defService.create(FormDefService.CreateCmd("it-form-guard", "表单A", "cat-a", null, "030100"))
        assertEquals(FormStatus.DRAFT, created.status)
        assertEquals("YZ01", defService.getDetail("it-form-guard").bizPrefix)

        // 键/名校验
        assertFormError(42201) { defService.create(FormDefService.CreateCmd("it-form-guard", "重复键", null, null, null)) }
        assertFormError(42201) { defService.create(FormDefService.CreateCmd("Bad_Key", "非法键", null, null, null)) }
        assertFormError(42201) { defService.create(FormDefService.CreateCmd("it-form-blank", " ", null, null, null)) }
        // 绑定候选守卫（40422 族 + 40428）
        assertFormError(40422) { defService.create(FormDefService.CreateCmd("it-form-l1", "一级绑定", null, null, "030000")) }
        assertFormError(40428) { defService.create(FormDefService.CreateCmd("it-form-miss", "缺失节点", null, null, "999999")) }
        assertFormError(40422) { defService.create(FormDefService.CreateCmd("it-form-occ", "占用", null, null, "030100")) }

        // 清单与过滤
        defService.create(FormDefService.CreateCmd("it-form-b", "表单B", "cat-b", null, null))
        assertEquals(1, defService.list(1, 20, "cat-a", null).second)
        assertEquals(1, defService.list(1, 20, "cat-b", null).second)
        // 状态过滤读回（cat-a / cat-b 为本用例自有类目、各仅 1 行——键集合与 total 同条件可钉）
        val draftCatA = defService.list(1, 20, "cat-a", "DRAFT")
        assertEquals(listOf("it-form-guard"), draftCatA.first.map { it.formKey })
        assertEquals(1L, draftCatA.second)
        assertEquals(0L, defService.list(1, 20, "cat-a", "PUBLISHED").second)
        assertEquals(0L, defService.list(1, 20, "cat-a", "DISABLED").second)
        val draftCatB = defService.list(1, 20, "cat-b", "DRAFT")
        assertEquals(listOf("it-form-b"), draftCatB.first.map { it.formKey })
        assertEquals(1L, draftCatB.second)
        assertEquals(0L, defService.list(1, 20, "cat-b", "PUBLISHED").second)
        assertEquals(0L, defService.list(1, 20, "cat-b", "DISABLED").second)
        assertFormError(42201) { defService.list(1, 20, null, "NOT_A_STATUS") }

        // 元信息更新（CAS + 空名）
        val updated = defService.updateMeta("it-form-b", FormDefService.MetaUpdateCmd("表单B2", null, null, createdVersion("it-form-b")))
        assertEquals("表单B2", updated.name)
        assertFormError(42201) { defService.updateMeta("it-form-b", FormDefService.MetaUpdateCmd(" ", null, null, updated.versionNo)) }
        assertFormError(40922) { defService.updateMeta("it-form-b", FormDefService.MetaUpdateCmd("陈旧", null, null, 0)) }
        assertFormError(40425) { defService.updateMeta("missing-form", FormDefService.MetaUpdateCmd("x", null, null, 0)) }

        // 换绑/解绑环：占用拦截 → 解绑（DRAFT）→ 换绑成功 → 目标缺失 40428
        assertFormError(40422) { defService.changeBinding("it-form-b", "030100") }
        val unbound = defService.changeBinding("it-form-guard", null)
        assertEquals(null, unbound.woTypeCode)
        assertEquals(null, defService.getDetail("it-form-guard").bizPrefix)
        val rebound = defService.changeBinding("it-form-b", "030100")
        assertEquals("030100", rebound.woTypeCode)
        assertEquals("YZ01", defService.getDetail("it-form-b").bizPrefix)
        assertFormError(40428) { defService.changeBinding("it-form-b", "999999") }
    }

    @Test
    fun `字段谓词族废弃与不可变`() {
        defService.create(FormDefService.CreateCmd("it-fields", "字段面", null, null, null))

        // 键校验 → 42201；截止标记 → 42246
        assertFormError(42201) { fieldService.saveFields("it-fields", listOf(cmd("Bad"))) }
        // dataType 封闭集 → 42201（2026-12-06 批保存期即拦；app 面 EnvelopeWireIT 同锚，design 模块内补真链探针）
        assertFormError(42201) { fieldService.saveFields("it-fields", listOf(cmd("bad_dt", dataType = "json"))) }
        fieldService.saveFields("it-fields", listOf(cmd("ok_dt", dataType = "geo_point", widget = "geolocation")))
        assertFormError(42246) { fieldService.saveFields("it-fields", listOf(cmd("dl", dataType = "string", semanticRole = "deadline"))) }
        assertFormError(42246) {
            fieldService.saveFields(
                "it-fields",
                listOf(
                    cmd("dl1", dataType = "datetime", semanticRole = "deadline"),
                    cmd("dl2", dataType = "datetime", semanticRole = "deadline"),
                ),
            )
        }
        assertFormError(40425) { fieldService.saveFields("missing", listOf(cmd("a"))) }

        // 正常保存（含子表）+ 定稿
        fieldService.saveFields(
            "it-fields",
            listOf(
                cmd("title"),
                cmd("items", dataType = "subtable", widget = "table-editor"),
                cmd("items.qty", dataType = "decimal", widget = "number-input", parent = "items"),
            ),
        )
        defService.create(FormDefService.CreateCmd("it-empty-fin", "空字段", null, null, null))
        assertFormError(42201) { fieldService.finalizeFields("it-empty-fin") }
        fieldService.finalizeFields("it-fields")
        assertTrue(defService.require("it-fields").fieldsFinalized)
        assertEquals(1, outbox.events.count { it.eventType == "design.form.field.finalized" })

        // 再保存复位 finalized；缺席行废弃 + 键复用拦截
        fieldService.saveFields("it-fields", listOf(cmd("title")))
        assertFalse(defService.require("it-fields").fieldsFinalized)
        assertEquals(true, fieldService.listFieldRows("it-fields").first { it.fieldKey == "items.qty" }.deprecated)
        assertFormError(42201) { fieldService.saveFields("it-fields", listOf(cmd("items.qty", dataType = "decimal", parent = "items"))) }
    }

    @Test
    fun `布局读写与上限`() {
        defService.create(FormDefService.CreateCmd("it-layout", "布局面", null, null, null))
        assertEquals(0, (layoutService.getLayout("it-layout") as JsonObject).size)
        assertFormError(40425) { layoutService.getLayout("missing") }

        val tree = buildJsonObject { put("type", "container") }
        layoutService.saveLayout("it-layout", tree)
        val savedLayout = layoutService.getLayout("it-layout") as JsonObject
        assertEquals("container", (savedLayout["type"] as JsonPrimitive).content)

        // 块目录形态守卫（R13：42201 聚检——草稿拦一次，发布 Check13 兜底存量）
        assertFormError(42201) { layoutService.saveLayout("it-layout", buildJsonObject { put("blocks", 1) }) }
        assertFormError(42201) { layoutService.saveLayout("it-layout", blocksLayout("dup", "dup")) }
        assertFormError(42201) {
            layoutService.saveLayout(
                "it-layout",
                buildJsonObject {
                    put(
                        "blocks",
                        buildJsonArray {
                            add(buildJsonObject { put("blockKey", "no-title") }) // title 缺失
                        },
                    )
                },
            )
        }
        assertFormError(42201) {
            val overflow = (1..33).map { "b$it" }.toTypedArray()
            layoutService.saveLayout("it-layout", blocksLayout(*overflow))
        }
        layoutService.saveLayout("it-layout", blocksLayout("main")) // 合法目录放行
        val blocksView = layoutService.getLayout("it-layout") as JsonObject
        assertEquals(
            "main",
            (((blocksView["blocks"] as JsonArray).first() as JsonObject)["blockKey"] as JsonPrimitive).content,
        )

        // 上限（> 2000 节点：2001 键扁平对象）
        val huge = JsonObject((1..2001).associateBy({ "k$it" }, { JsonPrimitive(it) }))
        assertFormError(42201) { layoutService.saveLayout("it-layout", huge) }
    }

    @Test
    fun `绑定写面全量替换与 owner 锁`() {
        tableRegistryService.ensureSeeded() // 平台表 kx_work_order / 示例 wo_alarm_record
        activeTable(
            "wo_it_bind",
            ColumnDef("col_str", PgColumnType.VARCHAR, length = 64),
            ColumnDef("col_dt", PgColumnType.TIMESTAMPTZ),
        )
        tableModelService.createTable(
            TableModelService.CreateCmd("wo_it_draft", "草稿表", TableRole.MAIN, TableStructure(listOf(ColumnDef("c1", PgColumnType.TEXT)))),
        )
        defService.create(FormDefService.CreateCmd("it-bind", "绑定面", null, null, null))
        fieldService.saveFields("it-bind", listOf(cmd("f_str"), cmd("f_dt", dataType = "datetime", widget = "datetime-picker")))

        val binding = { field: String, table: String, col: String -> FieldBindingService.BindingCmd(field, table, col) }

        // 校验面（全 42201 聚合）
        assertFormError(42201) { bindingService.saveBindings("it-bind", listOf(binding("missing", "wo_it_bind", "col_str"))) }
        assertFormError(42201) { bindingService.saveBindings("it-bind", listOf(binding("f_str", "wo_it_bind", "nope"))) }
        assertFormError(42201) { bindingService.saveBindings("it-bind", listOf(binding("f_str", "unregistered", "c"))) }
        assertFormError(42201) { bindingService.saveBindings("it-bind", listOf(binding("f_str", "wo_it_draft", "c1"))) }
        assertFormError(42201) { bindingService.saveBindings("it-bind", listOf(binding("f_dt", "wo_it_bind", "col_str"))) } // 类型不相容
        assertFormError(42201) { bindingService.saveBindings("it-bind", listOf(binding("f_str", "kx_work_order", "id"))) } // 平台表拒绑
        assertFormError(42201) {
            bindingService.saveBindings(
                "it-bind",
                listOf(binding("f_str", "wo_it_bind", "col_str"), binding("f_str", "wo_it_bind", "col_str")),
            )
        } // 重复
        assertFormError(40425) { bindingService.saveBindings("missing", emptyList()) }

        // happy：绑定 + owner 锁
        bindingService.saveBindings("it-bind", listOf(binding("f_str", "wo_it_bind", "col_str"), binding("f_dt", "wo_it_bind", "col_dt")))
        assertEquals("it-bind", tx { registryRepo.findByName("wo_it_bind") }!!.ownerFormKey)
        assertEquals(2, bindingService.getBindings("it-bind").size)
        assertTrue(bindingService.impactOf("wo_it_bind").isNotEmpty())

        // 跨 form_key 共表 42249
        defService.create(FormDefService.CreateCmd("it-bind2", "绑定面2", null, null, null))
        fieldService.saveFields("it-bind2", listOf(cmd("g_str")))
        assertFormError(42249) { bindingService.saveBindings("it-bind2", listOf(binding("g_str", "wo_it_bind", "col_str"))) }

        // owner 锁竞态分支（直调：预置 owner 后 claim false）与释放
        assertTrue(tableRegistryService.claimOwnerForForm("wo_it_draft", "it-bind", "it", OffsetDateTime.now(ZoneOffset.UTC)))
        assertFalse(tableRegistryService.claimOwnerForForm("wo_it_draft", "it-bind", "it", OffsetDateTime.now(ZoneOffset.UTC)))
        assertFormError(
            40423,
        ) { tableRegistryService.claimOwnerForForm("unregistered", "it-bind", "it", OffsetDateTime.now(ZoneOffset.UTC)) }
        tableRegistryService.releaseOwnerForForm("unregistered", "it-bind", "it", OffsetDateTime.now(ZoneOffset.UTC)) // 缺失 no-op
        bindingService.saveBindings("it-bind", listOf(binding("f_str", "wo_it_bind", "col_str"))) // 全量替换（f_dt 移除）
        assertEquals(1, bindingService.getBindings("it-bind").size)

        // 解绑即释放：整组换表后旧表 owner 归空，他族随后绑旧表放行
        // （写面先占是早告警面，锁随绑定存续——独占的定案点在联合发布事务 CAS）
        activeTable("wo_it_bind2", ColumnDef("col_str", PgColumnType.VARCHAR, length = 64))
        bindingService.saveBindings("it-bind", listOf(binding("f_str", "wo_it_bind2", "col_str")))
        assertEquals(null, tx { registryRepo.findByName("wo_it_bind") }!!.ownerFormKey, "解绑释放旧表 owner")
        assertEquals("it-bind", tx { registryRepo.findByName("wo_it_bind2") }!!.ownerFormKey, "新表先占")
        bindingService.saveBindings("it-bind2", listOf(binding("g_str", "wo_it_bind", "col_str"))) // 释放后可被他族先占
    }

    @Test
    fun `草稿单事务保存——声明行落库与整批回滚`() {
        activeTable(
            "wo_it_draft_main",
            ColumnDef("col_str", PgColumnType.VARCHAR, length = 64),
        )
        activeTable(
            "wo_it_draft_sub",
            ColumnDef("col_qty", PgColumnType.INT),
        )
        defService.create(FormDefService.CreateCmd("it-draft", "草稿保存", null, null, null))

        val mainDecl = FieldBindingService.BindingCmd("", "wo_it_draft_main", "")
        val containerDecl = FieldBindingService.BindingCmd("items", "wo_it_draft_sub", "")
        val leaf = FieldBindingService.BindingCmd("f_str", "wo_it_draft_main", "col_str")
        val subLeaf = FieldBindingService.BindingCmd("qty", "wo_it_draft_sub", "col_qty")
        val fields =
            listOf(
                cmd("f_str", groupName = "main"),
                cmd("items", dataType = "subtable", widget = "subtable", sortNo = 2),
                cmd("qty", dataType = "integer", widget = "number-input", parent = "items", sortNo = 1),
            )

        // 声明行形态负例（主表带列 / 非容器空列 / 容器带列 / 声明表重复 / 主表声明重复）
        assertFormError(42201) {
            draftService.save(
                "it-draft",
                FormDraftSaveCmd(fields, null, listOf(FieldBindingService.BindingCmd("", "wo_it_draft_main", "col_str"))),
            )
        }
        assertFormError(42201) {
            draftService.save(
                "it-draft",
                FormDraftSaveCmd(fields, null, listOf(FieldBindingService.BindingCmd("f_str", "wo_it_draft_main", ""))),
            )
        }
        assertFormError(42201) {
            draftService.save(
                "it-draft",
                FormDraftSaveCmd(fields, null, listOf(FieldBindingService.BindingCmd("items", "wo_it_draft_sub", "col_qty"))),
            )
        }
        assertFormError(42201) {
            draftService.save(
                "it-draft",
                FormDraftSaveCmd(fields, null, listOf(mainDecl, FieldBindingService.BindingCmd("items", "wo_it_draft_main", ""))),
            )
        }
        assertFormError(42201) { draftService.save("it-draft", FormDraftSaveCmd(fields, null, listOf(mainDecl, mainDecl))) }

        val before = defService.require("it-draft")
        draftService.save("it-draft", FormDraftSaveCmd(fields, blocksLayout("main"), listOf(mainDecl, containerDecl, leaf, subLeaf)))
        val after = defService.require("it-draft")
        assertEquals(before.versionNo + 1, after.versionNo)
        assertEquals(3, fieldService.listFieldRows("it-draft").size)
        val savedBindings = bindingService.getBindings("it-draft")
        assertEquals(4, savedBindings.size)
        assertEquals(2, savedBindings.count { it.isDeclaration })
        assertEquals("it-draft", tx { registryRepo.findByName("wo_it_draft_main") }!!.ownerFormKey)
        assertEquals("it-draft", tx { registryRepo.findByName("wo_it_draft_sub") }!!.ownerFormKey)
        val savedLayout = layoutService.getLayout("it-draft") as JsonObject
        assertEquals("main", (((savedLayout["blocks"] as JsonArray).first() as JsonObject)["blockKey"] as JsonPrimitive).content)

        // 定稿后失败：字段/布局/绑定/版本/定稿标记全部回滚（原子性核心断言）
        // 直接置位定稿列（不走 finalizeFields——避免向共享 RecordingOutbox 追加事件影响其它用例的计数断言）
        tx {
            FormDefTable.update({ FormDefTable.formKey eq "it-draft" }) { it[fieldsFinalized] = true }
        }
        val finalized = defService.require("it-draft")
        assertTrue(finalized.fieldsFinalized)
        assertFormError(42201) {
            draftService.save(
                "it-draft",
                FormDraftSaveCmd(
                    listOf(cmd("f_str", label = "不该落库", groupName = "main")),
                    blocksLayout("other"),
                    listOf(mainDecl, FieldBindingService.BindingCmd("f_str", "wo_it_draft_main", "nope")),
                ),
            )
        }
        val rolledBack = defService.require("it-draft")
        assertEquals(finalized.versionNo, rolledBack.versionNo)
        assertTrue(rolledBack.fieldsFinalized)
        assertEquals("f_str", fieldService.listFieldRows("it-draft").first { it.fieldKey == "f_str" }.label)
        assertEquals(
            savedBindings.map { it.fieldKey to it.columnName },
            bindingService.getBindings("it-draft").map { it.fieldKey to it.columnName },
        )
        assertEquals(savedLayout, layoutService.getLayout("it-draft"))

        // layout/bindings 缺省 = 保持不变（两个 null 分支）
        draftService.save(
            "it-draft",
            FormDraftSaveCmd(
                fields.map {
                    if (it.fieldKey ==
                        "f_str"
                    ) {
                        it.copy(label = "只改字段")
                    } else {
                        it
                    }
                },
                null,
                null,
            ),
        )
        assertEquals(4, bindingService.getBindings("it-draft").size)
        assertEquals(savedLayout, layoutService.getLayout("it-draft"))
        assertEquals("只改字段", fieldService.listFieldRows("it-draft").first { it.fieldKey == "f_str" }.label)

        // DISABLED 拒写 40927 + 表单不存在 40425
        tx {
            FormDefTable.update({ FormDefTable.formKey eq "it-draft" }) { it[status] = FormStatus.DISABLED.name }
        }
        assertFormError(40927) { draftService.save("it-draft", FormDraftSaveCmd(fields, null, null)) }
        assertFormError(40425) { draftService.save("missing-draft", FormDraftSaveCmd(fields, null, null)) }
    }

    @Test
    fun `发布校验链快照与版本读面`() {
        woType("040000", "告警", 1, "", null)
        woType("040100", "一网统管", 2, "040000", "GJ01")
        activeTable(
            "wo_it_pub",
            ColumnDef("col_str", PgColumnType.VARCHAR, length = 64),
        )
        defService.create(FormDefService.CreateCmd("it-pub", "发布面", null, null, "040100"))

        // 未绑定/无字段/未绑定列 → issues 聚合（HTTP 200 语义）
        fieldService.saveFields("it-pub", listOf(cmd("f_str", groupName = "main")))
        val unbound = publishService.publish("it-pub")
        assertFalse(unbound.published)
        assertContains(unbound.issues.map { it.checkId }, "12")

        // 绑定后发布成功（附带主表声明行——声明行不得进快照 bindings）
        bindingService.saveBindings(
            "it-pub",
            listOf(
                FieldBindingService.BindingCmd("", "wo_it_pub", ""),
                FieldBindingService.BindingCmd("f_str", "wo_it_pub", "col_str"),
            ),
        )
        layoutService.saveLayout("it-pub", blocksLayout("main"))
        val result = publishService.publish("it-pub")
        assertTrue(result.published, "issues=${result.issues}")
        assertEquals(1, result.version)
        assertContains(outbox.events.map { it.eventType }, "design.form.published")
        val published = outbox.events.last { it.eventType == "design.form.published" }
        assertEquals("GJ01", (published.payload!!["bizPrefix"] as JsonPrimitive).content)

        // 快照断言：绑定 + 表结构版本集 + 布局（R6 二元锁定）+ 块目录（R13 随快照冻结）
        val snapshotJson = versionQueryService.getVersionSnapshot("it-pub", "1") as JsonObject
        assertEquals(1, (snapshotJson["tableVersions"] as JsonObject).size)
        assertEquals(1, (snapshotJson["bindings"] as JsonArray).size) // 主表声明行被过滤出 bindings
        assertEquals(1, (snapshotJson["declarations"] as JsonArray).size) // 声明行单独段落（脏稿判定/交换回读）
        val firstBinding = (snapshotJson["bindings"] as JsonArray).first() as JsonObject
        assertEquals("col_str", (firstBinding["columnName"] as JsonPrimitive).content)
        assertEquals(
            "main",
            (((snapshotJson["blocks"] as JsonArray).first() as JsonObject)["blockKey"] as JsonPrimitive).content,
        )
        val firstField = (snapshotJson["fields"] as JsonArray).first() as JsonObject
        assertEquals("main", (firstField["groupName"] as JsonPrimitive).content)

        // 幂等防呆：无草稿变更再发布 → 40927
        assertFormError(40927) { publishService.publish("it-pub") }

        // 修字段 → v2；删字段 → v3 deprecatedKeys
        fieldService.saveFields("it-pub", listOf(cmd("f_str", label = "改标", groupName = "main"), cmd("f_new", groupName = "main")))
        bindingService.saveBindings(
            "it-pub",
            listOf(
                FieldBindingService.BindingCmd("f_str", "wo_it_pub", "col_str"),
                FieldBindingService.BindingCmd("f_new", "wo_it_pub", "col_str"),
            ),
        )
        assertEquals(2, publishService.publish("it-pub").version)
        fieldService.saveFields("it-pub", listOf(cmd("f_new", groupName = "main")))
        bindingService.saveBindings("it-pub", listOf(FieldBindingService.BindingCmd("f_new", "wo_it_pub", "col_str")))
        assertEquals(3, publishService.publish("it-pub").version)
        assertContains(tx { formVersionRepo.findByVersion("it-pub", 3) }!!.deprecatedKeys.orEmpty(), "f_str")

        // 已发布 dataType 不可变（42242）
        assertFormError(42242) { fieldService.saveFields("it-pub", listOf(cmd("f_new", dataType = "integer", widget = "number-input"))) }

        // 快照损坏防呆：直改 v3 snapshot 为非法 JSON → 再发布放行（previousFields 降级 null）
        tx {
            FormVersionTable.update({
                (FormVersionTable.formKey eq "it-pub") and
                    (FormVersionTable.version eq 3)
            }) { it[snapshot] = JsonPrimitive("corrupt") }
        }
        fieldService.saveFields("it-pub", listOf(cmd("f_new", label = "再改", groupName = "main")))
        assertEquals(4, publishService.publish("it-pub").version)

        // 已发布解绑拒（40927）+ 绑定缺失目标 40428
        assertFormError(40927) { defService.changeBinding("it-pub", null) }
        assertFormError(40428) { defService.changeBinding("it-pub", "999999") }

        // 启停环 + DISABLED 拒写
        publishService.disable("it-pub")
        assertEquals(FormStatus.DISABLED, defService.require("it-pub").status)
        assertFormError(40927) { fieldService.saveFields("it-pub", listOf(cmd("f_new"))) }
        assertFormError(40927) { publishService.publish("it-pub") }
        publishService.enable("it-pub")
        assertEquals(FormStatus.PUBLISHED, defService.require("it-pub").status)

        // 版本读面
        val versions = versionQueryService.listVersions("it-pub")
        assertEquals(listOf(4, 3, 2, 1), versions.map { it.version })
        assertEquals(1, versions.last().fieldCount)
        assertFormError(40426) { versionQueryService.getVersionSnapshot("it-pub", "abc") }
        assertFormError(40426) { versionQueryService.getVersionSnapshot("it-pub", "99") }
        assertFormError(40425) { versionQueryService.listVersions("missing") }

        // schemaReady 投影 + 详情
        assertTrue(defService.getDetail("it-pub").schemaReady)
        fieldService.saveFields("it-pub", listOf(cmd("f_new"), cmd("f_unbound")))
        assertFalse(defService.getDetail("it-pub").schemaReady)

        // 废弃限 DRAFT（已发布 → 40927）；发布组件缺失面（#5）
        assertFormError(40927) { defService.discard("it-pub") }
        woType("040101", "组件缺失类", 2, "040000", "GJ02")
        defService.create(FormDefService.CreateCmd("it-pub5", "组件缺失", null, null, "040101"))
        fieldService.saveFields("it-pub5", listOf(cmd("f_x", widget = "ghost-widget")))
        val ghost = publishService.publish("it-pub5")
        assertFalse(ghost.published)
        assertContains(ghost.issues.map { it.checkId }, "5")
        // 前缀缺失面（#3）
        woType("040200", "无前缀二级", 2, "040000", null)
        defService.create(FormDefService.CreateCmd("it-pub3", "前缀缺失", null, null, "040200"))
        fieldService.saveFields("it-pub3", listOf(cmd("f_y")))
        val noPrefix = publishService.publish("it-pub3")
        assertContains(noPrefix.issues.map { it.checkId }, "3")

        // 脚本三键面（#9）：合法通过 / 破损拦截 / 旧键退役拦截
        activeTable("wo_it_pub9", ColumnDef("col_s", PgColumnType.DECIMAL, precision = 20, scale = 6))
        woType("040102", "脚本二级", 2, "040000", "GJ03")
        defService.create(FormDefService.CreateCmd("it-pub9a", "脚本合法", null, null, "040102"))
        fieldService.saveFields(
            "it-pub9a",
            listOf(
                cmd(
                    "f_s",
                    dataType = "decimal",
                    widget = "number-input",
                    groupName = "main",
                    extJson =
                        buildJsonObject {
                            put("computeScript", "function evaluate(ctx){ return ctx.f_s > 100 ? 2 : 1 }")
                        },
                ),
            ),
        )
        layoutService.saveLayout("it-pub9a", blocksLayout("main"))
        bindingService.saveBindings("it-pub9a", listOf(FieldBindingService.BindingCmd("f_s", "wo_it_pub9", "col_s")))
        val scriptOk = publishService.publish("it-pub9a")
        assertTrue(scriptOk.published, "issues=${scriptOk.issues}")

        defService.create(FormDefService.CreateCmd("it-pub9b", "脚本破损", null, null, null))
        fieldService.saveFields(
            "it-pub9b",
            listOf(
                cmd(
                    "f_b",
                    dataType = "decimal",
                    widget = "number-input",
                    extJson =
                        buildJsonObject {
                            put("computeScript", "function evaluate(ctx){ while(true){} }")
                        },
                ),
            ),
        )
        assertContains(publishService.publish("it-pub9b").issues.map { it.checkId }, "9")

        defService.create(FormDefService.CreateCmd("it-pub9c", "旧键残留", null, null, null))
        fieldService.saveFields(
            "it-pub9c",
            listOf(
                cmd("f_l", dataType = "decimal", widget = "number-input", extJson = buildJsonObject { put("computeRule", "f_l * 0.13") }),
            ),
        )
        val legacy = publishService.publish("it-pub9c")
        assertContains(legacy.issues.map { it.checkId }, "9")
        assertTrue(
            legacy.issues
                .first { it.checkId == "9" }
                .message
                .contains("computeRule"),
        )
    }

    @Test
    fun `草稿预览 dry-run——服务端组装渲染包与校验明细`() {
        defService.create(FormDefService.CreateCmd("it-preview", "预览", null, null, null))
        val fields =
            listOf(
                cmd("title", groupName = "main", sortNo = 1),
                cmd("items", dataType = "subtable", widget = "table-editor", groupName = "sub", sortNo = 2),
                cmd("qty", parent = "items", sortNo = 1),
            )
        val layout =
            buildJsonObject {
                put(
                    "blocks",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("blockKey", "main")
                                put("title", "主区")
                                put("sortNo", 1)
                                put("columns", 2)
                            },
                        )
                        add(
                            buildJsonObject {
                                put("blockKey", "sub")
                                put("title", "明细")
                                put("sortNo", 2)
                            },
                        )
                    },
                )
                put("fieldSpans", buildJsonObject { put("title", 2) })
            }
        val valid = formPreviewService.preview("it-preview", FormPreviewCmd(fields, layout))
        assertTrue(valid.issues.isEmpty())
        val pkg = valid.renderPackage as JsonObject
        assertEquals(
            "designer-preview",
            ((pkg["bindingRef"] as JsonObject)["processDefKey"] as JsonPrimitive).content,
        )
        assertEquals("START", ((pkg["nodeContext"] as JsonObject)["viewMode"] as JsonPrimitive).content)
        val form = pkg["form"] as JsonObject
        val previewFields = form["fields"] as JsonArray
        val title = previewFields.map { it as JsonObject }.first { (it["fieldKey"] as JsonPrimitive).content == "title" }
        assertEquals(2, (title["span"] as JsonPrimitive).content.toInt())
        val items = previewFields.map { it as JsonObject }.first { (it["fieldKey"] as JsonPrimitive).content == "items" }
        assertTrue((items["children"] as JsonArray).size == 1)
        assertEquals(
            2,
            (((form["blocks"] as JsonArray).first() as JsonObject)["columns"] as JsonPrimitive).content.toInt(),
        )
        val editable = (pkg["nodeContext"] as JsonObject)["editableFields"] as JsonArray
        assertContains(editable.map { (it as JsonPrimitive).content }, "items.qty")

        // 字段键非法：issues 返回 + 渲染包仍下发（dry-run 不中断预览）
        val invalid = formPreviewService.preview("it-preview", FormPreviewCmd(listOf(cmd("Bad")), null))
        assertTrue(invalid.issues.isNotEmpty())
        assertEquals("Bad", invalid.issues.first().field)
        assertNotNull(invalid.renderPackage)

        // 布局形态非法：issues 定位 layout.blocks
        val badLayout =
            buildJsonObject {
                put(
                    "blocks",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("blockKey", "b")
                                put("title", "x")
                                put("columns", 9)
                            },
                        )
                    },
                )
            }
        val bad = formPreviewService.preview("it-preview", FormPreviewCmd(fields, badLayout))
        assertTrue(bad.issues.any { it.field.startsWith("layout.blocks") })

        assertFormError(40425) { formPreviewService.preview("missing-preview", FormPreviewCmd(emptyList(), null)) }
    }

    @Test
    fun `草稿脏稿判定——布局绑定声明行表组与类型重绑`() {
        woType("090000", "脏稿根", 1, "", null)
        woType("090100", "脏稿一", 2, "090000", "DG01")
        woType("090200", "脏稿二", 2, "090000", "DG02")
        activeTable(
            "wo_it_dirty",
            ColumnDef("col_a", PgColumnType.VARCHAR, length = 64),
            ColumnDef("col_b", PgColumnType.VARCHAR, length = 64),
        )
        activeTable("wo_it_dirty_sub", ColumnDef("col_c", PgColumnType.VARCHAR, length = 64))
        defService.create(FormDefService.CreateCmd("it-dirty", "脏稿", null, null, "090100"))
        fieldService.saveFields(
            "it-dirty",
            listOf(
                cmd("f_a", groupName = "main", sortNo = 1),
                cmd("items", dataType = "subtable", widget = "table-editor", groupName = "sub_items", sortNo = 2),
                cmd("qty", parent = "items", sortNo = 1),
            ),
        )

        fun layoutOf(mainTitle: String): JsonObject =
            buildJsonObject {
                put(
                    "blocks",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("blockKey", "main")
                                put("title", mainTitle)
                                put("sortNo", 1)
                            },
                        )
                        add(
                            buildJsonObject {
                                put("blockKey", "sub_items")
                                put("title", "子表")
                                put("sortNo", 2)
                            },
                        )
                    },
                )
            }
        bindingService.saveBindings(
            "it-dirty",
            listOf(
                FieldBindingService.BindingCmd("f_a", "wo_it_dirty", "col_a"),
                FieldBindingService.BindingCmd("qty", "wo_it_dirty_sub", "col_c"),
            ),
        )
        layoutService.saveLayout("it-dirty", layoutOf("主区"))
        val firstDirtyPublish = publishService.publish("it-dirty")
        assertTrue(firstDirtyPublish.published, "issues=${firstDirtyPublish.issues}")
        // 快照字段保留 parentFieldKey（子表列不得被扁平成主表字段——指纹比对与运行态同源）
        val dirtyPayload =
            tx {
                SnapshotAssembler.parse(assertNotNull(formVersionRepo.findByVersion("it-dirty", 1)).snapshot)
            }
        assertTrue(SnapshotAssembler.fieldsOf(dirtyPayload).any { it.fieldKey == "qty" && it.parentFieldKey == "items" })
        assertFalse(publishService.hasDraftChanges("it-dirty"))

        // 仅布局（块标题）变更 → 脏；发布后清零
        layoutService.saveLayout("it-dirty", layoutOf("主区改名"))
        assertTrue(publishService.hasDraftChanges("it-dirty"))
        assertEquals(2, publishService.publish("it-dirty").version)
        assertFalse(publishService.hasDraftChanges("it-dirty"))

        // 仅叶子绑定（列）变更 → 脏；发布后清零
        bindingService.saveBindings(
            "it-dirty",
            listOf(
                FieldBindingService.BindingCmd("f_a", "wo_it_dirty", "col_b"),
                FieldBindingService.BindingCmd("qty", "wo_it_dirty_sub", "col_c"),
            ),
        )
        assertTrue(publishService.hasDraftChanges("it-dirty"))
        assertEquals(3, publishService.publish("it-dirty").version)
        assertFalse(publishService.hasDraftChanges("it-dirty"))

        // 仅声明行变更（主表 + 容器）→ 脏；发布后清零
        bindingService.saveBindings(
            "it-dirty",
            listOf(
                FieldBindingService.BindingCmd("", "wo_it_dirty", ""),
                FieldBindingService.BindingCmd("items", "wo_it_dirty_sub", ""),
                FieldBindingService.BindingCmd("f_a", "wo_it_dirty", "col_b"),
                FieldBindingService.BindingCmd("qty", "wo_it_dirty_sub", "col_c"),
            ),
        )
        assertTrue(publishService.hasDraftChanges("it-dirty"))
        assertEquals(4, publishService.publish("it-dirty").version)
        assertFalse(publishService.hasDraftChanges("it-dirty"))

        // 类型重绑 → 脏；发布后清零
        defService.changeBinding("it-dirty", "090200")
        assertTrue(publishService.hasDraftChanges("it-dirty"))
        assertEquals(5, publishService.publish("it-dirty").version)
        assertFalse(publishService.hasDraftChanges("it-dirty"))

        // 表组变更 → 脏（只判脏不发布：表组会引入 #16/#17 约束）
        tx {
            groupRepo.insert(
                "it-dirty",
                "wo_it_dirty",
                TableGroupRole.MAIN,
                null,
                null,
                "主表",
                0,
                0,
                "it",
                OffsetDateTime.now(ZoneOffset.UTC),
            )
        }
        assertTrue(publishService.hasDraftChanges("it-dirty"))
        tx { groupRepo.deleteByFormKey("it-dirty") }

        // 布局行被绕过写入口删除 → 与快照 layout 不等，同样判脏（防御臂）
        tx {
            FormLayoutTable.deleteWhere { FormLayoutTable.formKey eq "it-dirty" }
        }
        assertTrue(publishService.hasDraftChanges("it-dirty"))
    }

    @Test
    fun `布局列数与跨列随发布快照冻结`() {
        woType("120000", "栅格根", 1, "", null)
        woType("120100", "栅格子", 2, "120000", "GG01")
        activeTable(
            "wo_it_grid",
            ColumnDef("col_a", PgColumnType.VARCHAR, length = 64),
            ColumnDef("col_b", PgColumnType.VARCHAR, length = 64),
        )
        defService.create(FormDefService.CreateCmd("it-grid", "栅格", null, null, "120100"))
        fieldService.saveFields(
            "it-grid",
            listOf(
                cmd("f_a", groupName = "main", sortNo = 1),
                cmd("f_b", groupName = "main", sortNo = 2),
            ),
        )
        bindingService.saveBindings(
            "it-grid",
            listOf(
                FieldBindingService.BindingCmd("f_a", "wo_it_grid", "col_a"),
                FieldBindingService.BindingCmd("f_b", "wo_it_grid", "col_b"),
            ),
        )
        layoutService.saveLayout(
            "it-grid",
            buildJsonObject {
                put(
                    "blocks",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("blockKey", "main")
                                put("title", "主区")
                                put("sortNo", 1)
                                put("columns", 2)
                            },
                        )
                    },
                )
                put("fieldSpans", buildJsonObject { put("f_a", 2) })
            },
        )
        assertTrue(publishService.publish("it-grid").published)
        val snapshot = versionQueryService.getVersionSnapshot("it-grid", "1") as JsonObject
        val block = (snapshot["blocks"] as JsonArray).first() as JsonObject
        assertEquals(2, (block["columns"] as JsonPrimitive).content.toInt())
        val fields = (snapshot["fields"] as JsonArray).map { it as JsonObject }
        assertEquals(2, (fields.first { (it["fieldKey"] as JsonPrimitive).content == "f_a" }["span"] as JsonPrimitive).content.toInt())
        assertNull(fields.first { (it["fieldKey"] as JsonPrimitive).content == "f_b" }["span"]) // 缺省 span=1 不落键
    }

    @Test
    fun `publish 携 publishConfig——声明锁定落库与沿用库现值分支`() {
        woType("070000", "声明锁定", 1, "", null)
        woType("070100", "声明锁定子", 2, "070000", "PB01")
        activeTable(
            "wo_it_pubcfg",
            ColumnDef("col_str", PgColumnType.VARCHAR, length = 64),
        )
        defService.create(FormDefService.CreateCmd("it-pubcfg", "声明锁定", null, null, "070100"))
        fieldService.saveFields("it-pubcfg", listOf(cmd("f_str", groupName = "main")))
        bindingService.saveBindings("it-pubcfg", listOf(FieldBindingService.BindingCmd("f_str", "wo_it_pubcfg", "col_str")))
        layoutService.saveLayout("it-pubcfg", blocksLayout("main"))
        val completionGate = GateBindingView("COMPLETION", "std-approval")
        val config = PublishConfigView(slaKey = "sla-declared-pubcfg", approvalKey = "std-approval", approvalGates = listOf(completionGate))
        val declared = publishService.publish("it-pubcfg", config)
        assertTrue(declared.published, "issues=${declared.issues}")
        val before = defService.getDetail("it-pubcfg").row
        assertEquals(config, before.publishConfig)
        assertFormError(40927) { publishService.publish("it-pubcfg") }

        // 移除已有办结闸并提交非法报备闸：失败返回后，不得改定义头或创建版本。
        val invalid = config.copy(approvalGates = listOf(GateBindingView("REPORT", "missing-template")))
        val denied = publishService.publish("it-pubcfg", invalid)
        assertFalse(denied.published)
        assertContains(denied.issues.map { it.checkId }, "20")
        val after = defService.getDetail("it-pubcfg").row
        assertEquals(config, after.publishConfig)
        assertEquals(before.versionNo, after.versionNo)
        assertEquals(1, after.currentVersion)

        val next = config.copy(approvalGates = emptyList())
        assertEquals(2, publishService.publish("it-pubcfg", next).version)
        assertEquals(next, defService.getDetail("it-pubcfg").row.publishConfig)
        val frozen =
            tx {
                (1..2).map { version ->
                    val row = assertNotNull(formVersionRepo.findByVersion("it-pubcfg", version))
                    SnapshotAssembler.parse(row.snapshot).publishConfig
                }
            }
        assertEquals(listOf(config, next), frozen)
    }

    @Test
    fun `流程表单发布——表组段随快照冻结（R15 三元锁定扩员）`() {
        woType("051000", "流程表单", 1, "", null)
        woType("051100", "流程表单子", 2, "051000", "FF01")
        activeTable(
            "wo_it_ffgrp",
            ColumnDef("col_str", PgColumnType.VARCHAR, length = 64),
        )
        defService.create(FormDefService.CreateCmd("it-ffgrp", "表组快照", null, null, "051100"))
        fieldService.saveFields("it-ffgrp", listOf(cmd("f_str", groupName = "basic")))
        bindingService.saveBindings("it-ffgrp", listOf(FieldBindingService.BindingCmd("f_str", "wo_it_ffgrp", "col_str")))
        layoutService.saveLayout("it-ffgrp", blocksLayout("basic"))
        tx {
            groupRepo.insert(
                "it-ffgrp",
                "wo_it_ffgrp",
                TableGroupRole.MAIN,
                null,
                null,
                "主表",
                0,
                0,
                "it",
                OffsetDateTime.now(ZoneOffset.UTC),
            )
        }
        val result = publishService.publish("it-ffgrp")
        assertTrue(result.published, "issues=${result.issues}")
        val snapshotJson = versionQueryService.getVersionSnapshot("it-ffgrp", "1") as JsonObject
        // 表组段：结构拷贝 + 发布时结构版本冻结（tableVersions 优先表组取——R15-2 版本集口径）
        val group = snapshotJson["tableGroup"] as JsonArray
        assertEquals(1, group.size)
        val entry = group.first() as JsonObject
        assertEquals("wo_it_ffgrp", (entry["tableName"] as JsonPrimitive).content)
        assertEquals("MAIN", (entry["role"] as JsonPrimitive).content)
        assertEquals("主表", (entry["displayName"] as JsonPrimitive).content)
        assertEquals("1", (entry["structureVersion"] as JsonPrimitive).content)
        assertEquals(1, (snapshotJson["tableVersions"] as JsonObject).size)
    }

    @Test
    fun `发布链节点上下文——绑定流程草稿节点集随发布上下文携带`() {
        woType("072000", "发布链节点", 1, "", null)
        woType("072100", "发布链节点二级", 2, "072000", "FB02")
        activeTable("wo_it_ffnode", ColumnDef("col_str", PgColumnType.VARCHAR, length = 64))
        defService.create(FormDefService.CreateCmd("it-ffnode", "发布链节点", null, null, "072100"))
        fieldService.saveFields("it-ffnode", listOf(cmd("f_str", groupName = "basic")))
        bindingService.saveBindings("it-ffnode", listOf(FieldBindingService.BindingCmd("f_str", "wo_it_ffnode", "col_str")))
        layoutService.saveLayout("it-ffnode", blocksLayout("basic"))
        tx {
            groupRepo.insert(
                "it-ffnode",
                "wo_it_ffnode",
                TableGroupRole.MAIN,
                null,
                null,
                "主表",
                0,
                0,
                "it",
                OffsetDateTime.now(ZoneOffset.UTC),
            )
        }
        flowPort.draft(
            "std-ffnode-flow",
            listOf(
                ProcessNodeRef("n1", "审批"),
            ),
        )
        // Check18/Check19 消费面：n1 绑 basic×EDIT + 分派配置（草稿扩展集——mergeForTest 直写；
        // 缺分派 = #19 ERROR 拦发布）
        flowPort.mergeForTest(
            "std-ffnode-flow",
            bindings =
                listOf(
                    ProcessNodeBindingRef(
                        "n1",
                        "it-ffnode",
                        0,
                        listOf(
                            ProcessBlockModeRef("basic", "EDIT"),
                        ),
                    ),
                ),
            dispatches =
                listOf(
                    ProcessNodeDispatchRef(
                        "n1",
                        """{"nodeKey":"n1","steps":[{"dispatcher":"PERSON","config":{"user":"a"}}],"fallbackChain":["SUPERIOR"]}""",
                    ),
                ),
        )
        tx {
            defRepo.updatePublishConfig(
                tx { defRepo.findByKey("it-ffnode") }!!.id,
                PublishConfigView(approvalKey = "std-ffnode-flow"),
                "it",
                OffsetDateTime.now(ZoneOffset.UTC),
            )
        }
        val result = publishService.publish("it-ffnode")
        assertTrue(result.published, "issues=${result.issues}")
        assertEquals(1, result.version)
    }

    @Test
    fun `草稿废弃环`() {
        defService.create(FormDefService.CreateCmd("it-discard", "废弃", null, null, null))
        defService.discard("it-discard")
        assertTrue(tx { defRepo.findByKey("it-discard") == null })
        assertNotNull(tx { defRepo.findByKey("it-discard", includeDeleted = true) })
        assertFormError(40425) { defService.require("it-discard") }
        assertFormError(40425) { defService.discard("it-discard") }
        // 废弃键不复用
        assertFormError(42201) { defService.create(FormDefService.CreateCmd("it-discard", "复用废弃键", null, null, null)) }
    }

    @Test
    fun `覆盖收口轮（缺失面降级面幂等分支）`() {
        woType("060000", "收口", 1, "", null)
        woType("060100", "收口二级", 2, "060000", "SG01")
        woType("060200", "停用二级", 2, "060000", "SG02", status = WoTypeStatus.DISABLED)
        woType("060301", "断链三级", 3, "060300", "SG03") // 060300 不存在——ancestry 中段断链

        // wotype 查询缺口：首跳缺失 / 中段断链 / 端口适配器直调
        assertFalse(woTypeQuery.ancestryEnabled("999999"))
        assertFalse(woTypeQuery.ancestryEnabled("060301"))
        assertTrue(woTypePort.isLaunchable("060100"))
        assertFalse(woTypePort.isLaunchable("060200"))

        // 缺失表单 40425 族（各服务入口 elvis 抛出侧）
        assertFormError(40425) { fieldService.listFieldRows("missing") }
        assertFormError(40425) { fieldService.finalizeFields("missing") }
        assertFormError(40425) { layoutService.saveLayout("missing", buildJsonObject { }) }
        assertFormError(40425) { versionQueryService.getVersionSnapshot("missing", "1") }
        assertFormError(40425) { publishService.publish("missing") }
        assertFormError(40425) { publishService.disable("missing") }
        assertFormError(40425) { publishService.enable("missing") }

        // create：长度单坏键 + 停用节点守卫
        assertFormError(42201) { defService.create(FormDefService.CreateCmd("a", "过短", null, null, null)) }
        assertFormError(40422) { defService.create(FormDefService.CreateCmd("it-cov-disabled", "停用目标", null, null, "060200")) }

        // 未绑定发布（#4 未绑定 + woTypeCode 空侧）
        defService.create(FormDefService.CreateCmd("it-cov-unbound", "未绑定", "cov", null, null))
        fieldService.saveFields("it-cov-unbound", listOf(cmd("u1")))
        assertEquals(
            "4",
            publishService
                .publish("it-cov-unbound")
                .issues
                .first()
                .checkId,
        )

        // 块目录齐备发布成功（快照 blocks 成员；assemble layout 空侧由 SnapshotAssemblerTest 直测承载）
        activeTable("wo_it_cov", ColumnDef("c1", PgColumnType.VARCHAR, length = 64))
        defService.create(FormDefService.CreateCmd("it-cov-nolayout", "无布局", "cov", null, "060100"))
        fieldService.saveFields("it-cov-nolayout", listOf(cmd("n1", dataType = "text", widget = "textarea", groupName = "main")))
        bindingService.saveBindings("it-cov-nolayout", listOf(FieldBindingService.BindingCmd("n1", "wo_it_cov", "c1")))
        layoutService.saveLayout("it-cov-nolayout", blocksLayout("main"))
        assertTrue(publishService.publish("it-cov-nolayout").published)
        // 同 form 重绑同类型（holder==self 放行侧）
        defService.changeBinding("it-cov-nolayout", "060100")

        // 停用组件（findEnabled false 侧 + #5 + 状态复原）
        tx { FormWidgetTable.update({ FormWidgetTable.widgetKey eq "textarea" }) { it[status] = WidgetStatus.DISABLED.name } }
        defService.create(FormDefService.CreateCmd("it-cov-wd", "停用组件", "cov", null, null))
        fieldService.saveFields("it-cov-wd", listOf(cmd("w1", dataType = "text", widget = "textarea")))
        assertContains(publishService.publish("it-cov-wd").issues.map { it.checkId }, "5")
        assertEquals(null, widgetRegistry.findEnabled("textarea"))
        tx { FormWidgetTable.update({ FormWidgetTable.widgetKey eq "textarea" }) { it[status] = WidgetStatus.ENABLED.name } }

        // 默认解析 fallback 假臂：插入 TREE 作用域 CUSTOM 默认组件后按 FLAT 解析（非空作用域先扫到）
        tx {
            FormWidgetTable.insert {
                it[widgetKey] = "cov-tree-multi"
                it[name] = "树多选自定义"
                it[sortNo] = 0
                it[dataTypes] = listOf("enum_multi")
                it[defaultFor] = listOf("enum_multi")
                it[dictStructure] = "TREE"
                it[assetSource] = WidgetSource.CUSTOM.name
                it[createBy] = "it"
                it[createTime] = OffsetDateTime.now(ZoneOffset.UTC)
                it[updateBy] = "it"
                it[updateTime] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
        assertEquals("multi-select", widgetRegistry.resolveDefault("enum_multi", "FLAX")?.widgetKey)

        // 绑定无前缀类型的详情（bizPrefix 前缀空臂）
        woType("060400", "无前缀二级", 2, "060000", null)
        defService.create(FormDefService.CreateCmd("it-cov-noprefix", "无前缀", "cov", null, "060400"))
        assertEquals(null, defService.getDetail("it-cov-noprefix").bizPrefix)
        // 绑定类型行被删（get 空臂——防御位）
        tx { WoTypeTable.deleteWhere { WoTypeTable.typeCode eq "060400" } }
        assertEquals(null, defService.getDetail("it-cov-noprefix").bizPrefix)

        // 元信息三字段全量覆写（非空保持臂）
        val metaForm = defService.require("it-cov-noprefix")
        defService.updateMeta("it-cov-noprefix", FormDefService.MetaUpdateCmd("改名", "描述", "cov2", metaForm.versionNo))
        val renamed = defService.require("it-cov-noprefix")
        assertEquals("改名", renamed.name)
        assertEquals("描述", renamed.description)
        assertEquals("cov2", renamed.category)

        // getDetail 引用表行缺失臂（绑定存在、注册行被删——防御位；独立表避免与本轮 cov2 互扰）
        activeTable("wo_it_cov3", ColumnDef("c1", PgColumnType.VARCHAR, length = 64))
        fieldService.saveFields("it-cov-noprefix", listOf(cmd("np1")))
        bindingService.saveBindings("it-cov-noprefix", listOf(FieldBindingService.BindingCmd("np1", "wo_it_cov3", "c1")))
        assertEquals(true, defService.getDetail("it-cov-noprefix").schemaReady)
        tx {
            TableRegistryTable.deleteWhere {
                TableRegistryTable.dataTable eq
                    "wo_it_cov3"
            }
        }
        assertEquals(false, defService.getDetail("it-cov-noprefix").schemaReady)

        // 分页钳制 / 空 keyword 边界：page<1 钳到首页（WidgetRegistryService.kt:33 / FormDefService.kt:110）
        // + 空白 keyword 视作无过滤（FormWidgetRepository.kt:51 takeIf isNotBlank 假臂）——与显式首页同结果即判别
        val widgetPageZero = widgetRegistry.list(0, 5, null, null, null, " ")
        val widgetPageOne = widgetRegistry.list(1, 5, null, null, null, null)
        assertEquals(widgetPageOne.first.map { it.widgetKey }, widgetPageZero.first.map { it.widgetKey })
        assertEquals(widgetPageOne.second, widgetPageZero.second)
        assertEquals(5, widgetPageZero.first.size) // 种子 ≥24 行 ⇒ size=5 首页必满
        val defPageZero = defService.list(0, 5, null, null)
        val defPageOne = defService.list(1, 5, null, null)
        assertEquals(defPageOne.first.map { it.formKey }, defPageZero.first.map { it.formKey })
        assertEquals(defPageOne.second, defPageZero.second)
        assertTrue(defPageZero.first.isNotEmpty()) // 本用例已建表单 ⇒ 钳位生效而非空页

        // updateMeta null 保持侧 + 未绑定详情 bizPrefix 空侧
        val before = defService.require("it-cov-unbound")
        defService.updateMeta("it-cov-unbound", FormDefService.MetaUpdateCmd(null, null, null, before.versionNo))
        assertEquals(null, defService.getDetail("it-cov-unbound").bizPrefix)

        // getDetail：subtable 过滤侧 + 绑定后 ACTIVE 真 + 注册状态降级假（独立表避免 owner 锁）
        activeTable("wo_it_cov2", ColumnDef("c1", PgColumnType.VARCHAR, length = 64))
        fieldService.saveFields("it-cov-unbound", listOf(cmd("u1"), cmd("sub1", dataType = "subtable", widget = "table-editor")))
        bindingService.saveBindings("it-cov-unbound", listOf(FieldBindingService.BindingCmd("u1", "wo_it_cov2", "c1")))
        assertEquals(true, defService.getDetail("it-cov-unbound").schemaReady)
        tx {
            TableRegistryTable.update({
                TableRegistryTable.dataTable eq
                    "wo_it_cov2"
            }) { it[status] = TableStatus.DRAFT.name }
        }
        assertEquals(false, defService.getDetail("it-cov-unbound").schemaReady)
        tx {
            TableRegistryTable.update({
                TableRegistryTable.dataTable eq
                    "wo_it_cov2"
            }) { it[status] = TableStatus.ACTIVE.name }
        }

        // 子表字段列绑定拒
        assertFormError(
            42201,
        ) { bindingService.saveBindings("it-cov-unbound", listOf(FieldBindingService.BindingCmd("sub1", "wo_it_cov2", "c1"))) }

        // 空全量替换 = 解绑全部 + owner 释放环
        bindingService.saveBindings("it-cov-unbound", emptyList())
        assertTrue(bindingService.getBindings("it-cov-unbound").isEmpty())
        assertEquals(null, tx { registryRepo.findByName("wo_it_cov2") }!!.ownerFormKey)

        // finalize 前直改 deadline（string 字段）→ 42246 兜底
        tx {
            FormFieldTable.update({
                (FormFieldTable.formKey eq "it-cov-unbound") and
                    (FormFieldTable.fieldKey eq "u1")
            }) { it[semanticRole] = "deadline" }
        }
        assertFormError(42246) { fieldService.finalizeFields("it-cov-unbound") }

        // 废弃键复用真命中（顶层字段废弃后单独重加——不经 keyIssues 父存在性路径）
        defService.create(FormDefService.CreateCmd("it-cov-reuse", "复用", "cov", null, null))
        fieldService.saveFields("it-cov-reuse", listOf(cmd("k1")))
        fieldService.saveFields("it-cov-reuse", emptyList())
        assertFormError(42201) { fieldService.saveFields("it-cov-reuse", listOf(cmd("k1"))) }

        // current_version 指空（快照行缺失）→ 不可变校验降级 + hasDraftChanges 保守放行；
        // 同时清 owner（#12 ownerFormKey 空臂——绑定校验段保证的 owner 在发布期可为空）
        tx {
            FormDefTable.update({ FormDefTable.formKey eq "it-cov-nolayout" }) { it[FormDefTable.currentVersion] = 99 }
            TableRegistryTable.update({
                TableRegistryTable.dataTable eq "wo_it_cov"
            }) { it[ownerFormKey] = null }
        }
        fieldService.saveFields(
            "it-cov-nolayout",
            listOf(cmd("n1", dataType = "text", widget = "textarea", label = "改标", groupName = "main")),
        )
        assertEquals(100, publishService.publish("it-cov-nolayout").version)

        // 上版载荷可解析但字段结构不可解码 → hasDraftChanges 保守放行（decodedFields 降级臂）
        tx {
            formVersionRepo.insert(
                "it-cov-nolayout",
                101,
                run {
                    val base = SnapshotAssembler.parse(assertNotNull(formVersionRepo.findByVersion("it-cov-nolayout", 100)).snapshot)
                    val badJson =
                        JsonObject(
                            base.json + ("fields" to JsonPrimitive("not-an-array")),
                        )
                    KJson.default.encodeToJsonElement(
                        SnapshotPayload.serializer(),
                        SnapshotPayload(
                            badJson,
                            base.dictKeys,
                            base.deprecatedKeys,
                            base.publishConfig,
                        ),
                    )
                },
                emptyList(),
                emptyList(),
                "t",
                OffsetDateTime.now(),
            )
            FormDefTable.update({ FormDefTable.formKey eq "it-cov-nolayout" }) { it[FormDefTable.currentVersion] = 101 }
        }
        assertTrue(publishService.hasDraftChanges("it-cov-nolayout"), "上版结构不可解码 = 保守视为有改动")
        assertEquals(102, publishService.publish("it-cov-nolayout").version)

        // 布局二次保存（update 路径）
        layoutService.saveLayout("it-cov-unbound", buildJsonObject { put("v", 1) })
        layoutService.saveLayout("it-cov-unbound", buildJsonObject { put("v", 2) })
        val layoutView = layoutService.getLayout("it-cov-unbound") as JsonObject
        assertEquals(2, (layoutView["v"] as JsonPrimitive).content.toInt())
    }

    private fun seedExchangeType(
        code: String,
        prefix: String,
    ) {
        // WoTypeCodes.parentOf 推导规则：二级码父 = code.take(2)+"0000"（030000 恒为 03 族一级锚）
        val l1 = code.take(2) + "0000"
        if (woTypePort.get(code) == null) {
            if (woTypePort.get(l1) == null) {
                woType(l1, "交换L1-$prefix", 1, "", null)
            }
            woType(code, "交换L2-$prefix", 2, l1, prefix)
        }
    }

    private fun exchangeForm(
        formKey: String,
        typeName: String,
        table: String,
        typeCode: String,
    ) {
        seedExchangeType(typeCode, typeName)
        activeTable(
            table,
            ColumnDef("col_title", PgColumnType.VARCHAR, length = 64),
            ColumnDef("col_dec", PgColumnType.DECIMAL, precision = 20, scale = 6),
        )
        defService.create(FormDefService.CreateCmd(formKey, "交换测试表单", null, null, typeCode))
        fieldService.saveFields(
            formKey,
            listOf(
                cmd("title", sortNo = 1),
                cmd("items", dataType = "subtable", widget = "subtable", sortNo = 2),
                cmd("items.qty", dataType = "decimal", widget = "number", parent = "items", sortNo = 1),
            ),
        )
        bindingService.saveBindings(
            formKey,
            listOf(
                FieldBindingService.BindingCmd("title", table, "col_title"),
                FieldBindingService.BindingCmd("items.qty", table, "col_dec"),
            ),
        )
        layoutService.saveLayout(
            formKey,
            buildJsonObject {
                put("rows", 1)
                put(
                    "blocks",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("blockKey", "main")
                                put("title", "主区")
                                put("sortNo", 1)
                            },
                        )
                    },
                )
            },
        )
    }

    @Test
    fun `交换面——另存不继承绑定与版本快照`() {
        exchangeForm("it-ex-src", "EX", "wo_it_ex_src", "050100")
        val copied = exchangeService.copy("it-ex-src")
        assertEquals("it-ex-src-copy", copied.formKey)
        val view = defService.getDetail(copied.formKey)
        // 不继承 wo_type 绑定与版本快照
        assertNull(view.row.woTypeCode)
        assertNull(view.bizPrefix)
        assertEquals(0, view.row.currentVersion)
        assertEquals(3, fieldService.listFieldRows(copied.formKey).size)
        assertEquals(0, bindingService.getBindings(copied.formKey).size)
        // R13-c：块目录随布局复制保留（copy 布局行整体拷贝）
        val copyLayout = layoutService.getLayout(copied.formKey) as JsonObject
        assertEquals(
            "main",
            (((copyLayout["blocks"] as JsonArray).first() as JsonObject)["blockKey"] as JsonPrimitive).content,
        )
        // 键查重递增（kebab）：再复制一份 → -copy-2
        assertEquals("it-ex-src-copy-2", exchangeService.copy("it-ex-src").formKey)
    }

    @Test
    fun `交换面——导出 R6 成员与导入剥离`() {
        exchangeForm("it-ex-io", "EI", "wo_it_ex_io", "050200")
        // 主表声明行：导出快照只携带叶子列绑定（声明行不随交换面外溢）
        bindingService.saveBindings(
            "it-ex-io",
            listOf(
                FieldBindingService.BindingCmd("", "wo_it_ex_io", ""),
                FieldBindingService.BindingCmd("title", "wo_it_ex_io", "col_title"),
                FieldBindingService.BindingCmd("items.qty", "wo_it_ex_io", "col_dec"),
            ),
        )
        val exported = exchangeService.export("it-ex-io")
        // R6 增补成员：绑定清单 + 每引用表结构版本号 + bizPrefix 只读派生（二元锁定）
        assertEquals("050200", (exported["woTypeCode"] as JsonPrimitive).content)
        val firstBinding = exported["bindings"] as JsonArray
        assertEquals(2, firstBinding.size)
        assertEquals(1, (exported["declarations"] as JsonArray).size)
        assertEquals("wo_it_ex_io", ((firstBinding.first() as JsonObject)["tableName"] as JsonPrimitive).content)
        assertEquals(1, (exported["tableVersions"] as JsonObject).size)
        // R13-c：块目录随导出快照整体携带
        assertEquals(
            "main",
            (((exported["blocks"] as JsonArray).first() as JsonObject)["blockKey"] as JsonPrimitive).content,
        )
        // 导入剥离：绑定与前缀语义不落新键；布局与块目录随载荷落新键（剥绑定不剥块）
        exchangeService.import(exported, formKey = "it-ex-io-in")
        assertNull(defService.getDetail("it-ex-io-in").row.woTypeCode)
        assertEquals(3, fieldService.listFieldRows("it-ex-io-in").size)
        assertEquals("items", fieldService.listFieldRows("it-ex-io-in").first { it.fieldKey == "items.qty" }.parentFieldKey)
        assertEquals(0, bindingService.getBindings("it-ex-io-in").size)
        val importedLayout = layoutService.getLayout("it-ex-io-in") as JsonObject
        assertEquals(
            "main",
            (((importedLayout["blocks"] as JsonArray).first() as JsonObject)["blockKey"] as JsonPrimitive)
                .content,
        )
        // 同键导入拒（含已废弃行查重口径）+ 载荷非法 42281
        assertFormError(42201) { exchangeService.import(exported, formKey = "it-ex-io") }
        assertFormError(42281) { exchangeService.import(buildJsonObject { put("fields", 1) }, formKey = "it-ex-bad") }
        // formKey 缺省 → 载荷 formKey 承载目标键（buildSnapshot 无类型臂顺带覆盖：export 类型无关表单）
        val bare =
            buildJsonObject {
                put("formKey", "it-ex-nullkey")
                put("version", 0)
                put(
                    "fields",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("fieldKey", "n1")
                                put("label", "n1")
                                put("dataType", "string")
                                put("widget", "input")
                                put("sortNo", 1)
                            },
                        )
                    },
                )
            }
        exchangeService.import(bare, formKey = null)
        assertEquals("it-ex-nullkey", defService.getDetail("it-ex-nullkey").row.formKey)
        assertEquals(1, fieldService.listFieldRows("it-ex-nullkey").size)
        val exportedBare = exchangeService.export("it-ref-b")
        assertNull(exportedBare["woTypeCode"])
    }

    @Test
    fun `版本 diff——键集增删改与投影变更`() {
        activeTable(
            "wo_it_ex_diff",
            ColumnDef("col_a", PgColumnType.VARCHAR, length = 64),
            ColumnDef("col_b", PgColumnType.VARCHAR, length = 64),
            ColumnDef("col_c", PgColumnType.VARCHAR, length = 64),
        )
        seedExchangeType("050300", "DF")
        val key = "it-ex-diff"
        defService.create(FormDefService.CreateCmd(key, "diff 表单", null, null, "050300"))
        layoutService.saveLayout(key, blocksLayout("main"))
        fieldService.saveFields(key, listOf(cmd("a", groupName = "main"), cmd("b", groupName = "main")))
        bindingService.saveBindings(
            key,
            listOf(
                FieldBindingService.BindingCmd("a", "wo_it_ex_diff", "col_a"),
                FieldBindingService.BindingCmd("b", "wo_it_ex_diff", "col_b"),
            ),
        )
        val r1 = publishService.publish(key)
        println("DIFF-PUB-V1: published=${r1.published} issues=${r1.issues}")
        val v1 = r1.version
        assertNotNull(v1)
        fieldService.saveFields(key, listOf(cmd("a", label = "改标", groupName = "main"), cmd("c", groupName = "main")))
        bindingService.saveBindings(
            key,
            listOf(
                FieldBindingService.BindingCmd("a", "wo_it_ex_diff", "col_a"),
                FieldBindingService.BindingCmd("c", "wo_it_ex_diff", "col_c"),
            ),
        )
        val v2 = publishService.publish(key).version
        assertNotNull(v2)
        val report = versionQueryService.diff(key, v1.toString(), v2.toString())
        val byChange = report.entries.groupBy { it.change }
        assertEquals(listOf("a"), byChange["MODIFIED"]?.map { it.path })
        assertEquals(listOf("b"), byChange["REMOVED"]?.map { it.path })
        assertEquals(listOf("c"), byChange["ADDED"]?.map { it.path })
        // 结构化属性明细：label 一行 before/after + 字段名投影
        val modified = byChange.getValue("MODIFIED").single()
        assertEquals("改标", modified.label)
        val labelChange = modified.changes.single { it.property == "label" }
        assertEquals("a", labelChange.before)
        assertEquals("改标", labelChange.after)
        assertEquals("b", byChange.getValue("REMOVED").single().label)
        // 无变更投影 → 空报告
        val same = versionQueryService.diff(key, v2.toString(), v2.toString())
        assertTrue(same.entries.isEmpty())
        assertFormError(40426) { versionQueryService.diff(key, "9", v2.toString()) }
        assertFormError(40425) { versionQueryService.diff("it-ex-missing", "1", "2") }
    }

    @Test
    fun `引用分析——草稿与发布双通道与空过滤防全表扫`() {
        activeTable(
            "wo_it_ex_ref",
            ColumnDef("col_title", PgColumnType.VARCHAR, length = 64),
        )
        seedExchangeType("050400", "RF")
        val a = "it-ref-a"
        val b = "it-ref-b"
        defService.create(FormDefService.CreateCmd(a, "引用A", null, null, "050400"))
        defService.create(FormDefService.CreateCmd(b, "引用B", null, null, null))
        fieldService.saveFields(a, listOf(cmd("dept", widget = "select", label = "部门", groupName = "main")))
        fieldService.saveFields(b, listOf(cmd("dept2", widget = "select", label = "部门2")))
        bindingService.saveBindings(a, listOf(FieldBindingService.BindingCmd("dept", "wo_it_ex_ref", "col_title")))
        layoutService.saveLayout(a, blocksLayout("main"))
        val ra = publishService.publish(a)
        println("REFS-PUB: published=${ra.published} issues=${ra.issues}")
        // 损坏快照行（publishedHits runCatching 失败降级臂——解析失败不阻断扫描）
        // 多版本取最新（publishedHits 最大版本臂）：B 旧版 6 = A 的合法快照、最新版 7 = 损坏行 → 最新者胜
        val validSnapshot = tx { formVersionRepo.listByFormKey(a).first().snapshot }
        listOf(
            6 to validSnapshot,
            7 to JsonPrimitive("junk-not-a-payload"),
        ).forEach { (no, payload) ->
            tx {
                FormVersionTable.insert {
                    it[FormVersionTable.formKey] = b
                    it[version] = no
                    it[snapshot] = payload
                    it[dictKeys] = null
                    it[deprecatedKeys] = null
                    it[FormVersionTable.updateBy] = "it"
                    it[FormVersionTable.updateTime] = OffsetDateTime.now(ZoneOffset.UTC)
                    it[createBy] = "it"
                    it[createTime] = OffsetDateTime.now(ZoneOffset.UTC)
                }
            }
        }
        val hits = referenceAnalyzer.references(dictKey = null, dataType = null, fieldKey = null, widget = "select", sensitiveLevel = null)
        val byState = hits.groupBy { it.state }
        // 草稿通道：A 草稿行（发布后保留）+ B 草稿行；发布通道：A 最新版快照
        assertTrue(byState.getValue("DRAFT").map { it.formKey }.containsAll(listOf(a, b)))
        assertTrue(byState.getValue("PUBLISHED").map { it.formKey }.contains(a))
        // B 最新版（7）损坏 → 发布通道零命中（旧版 6 的合法快照不被回退采用）
        assertTrue(byState.getValue("PUBLISHED").none { it.formKey == b })
        // formName / widget 投影消费（草稿 A 命中行 + 发布通道行全字段读取）
        val draftA = byState.getValue("DRAFT").first { it.formKey == a }
        assertEquals("引用A", draftA.formName)
        assertEquals("select", draftA.widget)
        val publishedA = byState.getValue("PUBLISHED").first { it.formKey == a }
        assertEquals(a, publishedA.formKey)
        assertEquals("dept", publishedA.fieldKey)
        assertEquals("select", publishedA.widget)
        assertEquals("PUBLISHED", publishedA.state)
        // 五维全空 → 防全表扫空集
        assertTrue(referenceAnalyzer.references(null, null, null, null, null).isEmpty())
    }

    @Test
    fun `交换面——缺失表单 40425 与无布局另存 悬空类型导出 缺省序号回填`() {
        assertFormError(40425) { exchangeService.copy("it-ex-absent") }
        assertFormError(40425) { exchangeService.export("it-ex-absent") }
        // 载荷字段不带 sortNo（缺省 0）→ 同级序回填 index+1
        val field = { key: String ->
            buildJsonObject {
                put("fieldKey", key)
                put("label", key)
                put("dataType", "string")
                put("widget", "input")
            }
        }
        val payload =
            buildJsonObject {
                put("formKey", "it-ex-nosort")
                put("version", 0)
                put(
                    "fields",
                    buildJsonArray {
                        add(field("s1"))
                        add(field("s2"))
                    },
                )
            }
        exchangeService.import(payload, formKey = null)
        val imported = fieldService.listFieldRows("it-ex-nosort").associate { it.fieldKey to it.sortNo }
        assertEquals(mapOf("s1" to 1, "s2" to 2), imported)
        // 无布局表单另存：字段照搬、布局仍缺失
        val copied = exchangeService.copy("it-ex-nosort")
        assertEquals("it-ex-nosort-copy", copied.formKey)
        assertEquals(2, fieldService.listFieldRows(copied.formKey).size)
        // 无布局表单另存后布局仍缺失（getLayout 缺失读空对象语义）
        assertEquals(0, (layoutService.getLayout(copied.formKey) as JsonObject).size)
        // 悬空类型码（类型行不存在）→ 导出保留 woTypeCode、bizPrefix 派生为空
        tx { FormDefTable.update({ FormDefTable.formKey eq "it-ex-nosort" }) { it[FormDefTable.woTypeCode] = "059999" } }
        val exported = exchangeService.export("it-ex-nosort")
        assertEquals("059999", (exported["woTypeCode"] as JsonPrimitive).content)
        val prefix = exported["bizPrefix"]
        assertTrue(prefix == null || prefix is JsonNull)
    }

    private fun createdVersion(formKey: String): Long = defService.require(formKey).versionNo

    private fun assertFormError(
        code: Int,
        block: () -> Unit,
    ) {
        val ex = assertFailsWith<KortexException> { block() }
        assertEquals(code, ex.errorCode.code)
    }

    @Test
    fun `发布端口适配——脏稿发布产物段拷贝与无脏稿复用`() {
        relportFixture("it-relport", "075000", "075100", "wo_it_relport", "FP04")
        // 适配器 MANDATORY 语义（零自开事务）——测试面以 tx{} 模拟 flow 编排调用方事务
        val artifact = tx { releasePortAdapter.publishForRelease("it-relport", "it", OffsetDateTime.now(ZoneOffset.UTC)) }
        assertEquals(1, artifact.formVersion)
        assertEquals(false, artifact.reused)
        assertEquals(mapOf("wo_it_relport" to 1), artifact.tableVersions)
        assertTrue(artifact.tableGroup.toString().contains("wo_it_relport"))
        assertTrue(artifact.blocks.toString().contains("basic"))
        assertEquals(null, artifact.processDefKey, "未绑流程 = null 投影（40412 收口归 flow 侧）")
        // 无脏稿复用（同版本二调）
        val again = tx { releasePortAdapter.publishForRelease("it-relport", "it", OffsetDateTime.now(ZoneOffset.UTC)) }
        assertEquals(1, again.formVersion)
        assertEquals(true, again.reused)
        // 校验只读面：validate 前后 form_version 行数与 def 的 currentVersion/versionNo 全不变（FormPublishService.kt:151 readOnly）
        val versionsBefore = tx { formVersionRepo.listByFormKey("it-relport") }.map { it.version }
        val defBefore = defService.require("it-relport")
        assertEquals(listOf(1), versionsBefore)
        assertTrue(publishService.validate("it-relport").isEmpty())
        assertEquals(versionsBefore, tx { formVersionRepo.listByFormKey("it-relport") }.map { it.version })
        val defAfterValidate = defService.require("it-relport")
        assertEquals(defBefore.currentVersion, defAfterValidate.currentVersion)
        assertEquals(defBefore.versionNo, defAfterValidate.versionNo)
        // validate 后再调：仍无脏稿 ⇒ 复用 v1（FormReleasePortAdapter.kt:49-62 reused 臂）
        val afterValidate = tx { releasePortAdapter.publishForRelease("it-relport", "it", OffsetDateTime.now(ZoneOffset.UTC)) }
        assertEquals(1, afterValidate.formVersion)
        assertEquals(true, afterValidate.reused)
        // R15-4 校验/脏稿读面 40425 同错误语义（自包含——查无此行）
        assertFormError(40425) { publishService.validate("it-ghost") }
        assertFormError(40425) { publishService.hasDraftChanges("it-ghost") }
    }

    @Test
    fun `工单族草稿使用表单 CAS 并在复用版本时重新校验`() {
        val formKey = "it-wo-dispatch"
        relportFixture(formKey, "084000", "084100", "wo_it_wo_dispatch", "FP84")
        val spec =
            DispatchDslSpec(
                WORK_ORDER_DISPATCH_NODE_KEY,
                steps = listOf(DispatchDslStep("ACTIVE")),
                fallbackChain = listOf("DISPATCH_CENTER"),
            )
        val version = createdVersion(formKey)
        assertFormError(40439) { workOrderDispatch.save("it-dispatch-missing", version, spec) }
        assertFormError(40412) { workOrderDispatch.save(formKey, version, spec) }
        val processKey = "it-wo-dispatch-process"
        tx {
            val def = requireNotNull(defRepo.findByKey(formKey))
            defRepo.updatePublishConfig(def.id, def.publishConfig.copy(approvalKey = processKey), "it", OffsetDateTime.now())
        }
        val bad = spec.copy(condition = buildJsonObject { put("script", "return form.childOnly > 1") })
        assertFormError(42201) { workOrderDispatch.save(formKey, version, bad) }
        val savedVersion = workOrderDispatch.save(formKey, version, spec)
        assertEquals(version + 1, savedVersion)
        assertEquals(spec, flowFormRead.getDetail(formKey).def.woDispatchSpec)
        assertFormError(40922) { workOrderDispatch.save(formKey, version, null) }
        val artifact = tx { releasePortAdapter.publishForRelease(formKey, "it", OffsetDateTime.now()) }
        assertFalse(artifact.reused)
        assertEquals(spec, artifact.woDispatchSpec)
        val releasedVersion = createdVersion(formKey)
        val reusedWithRule = tx { releasePortAdapter.publishForRelease(formKey, "it", OffsetDateTime.now()) }
        assertTrue(reusedWithRule.reused)
        assertEquals(spec, reusedWithRule.woDispatchSpec)
        tx {
            FormDefTable.update({ FormDefTable.formKey eq formKey }) { it[woDispatchSpec] = bad }
        }
        val issue = assertFailsWith<KortexException> { tx { releasePortAdapter.publishForRelease(formKey, "it", OffsetDateTime.now()) } }
        assertEquals(42271, issue.errorCode.code)
        assertTrue(issue.issues.orEmpty().isNotEmpty())
        assertTrue(issue.issues.orEmpty().all { it.field == "19" })
        assertEquals(releasedVersion + 1, workOrderDispatch.save(formKey, releasedVersion, null))
        assertNull(flowFormRead.getDetail(formKey).def.woDispatchSpec)
        val reused = tx { releasePortAdapter.publishForRelease(formKey, "it", OffsetDateTime.now()) }
        assertTrue(reused.reused)
        assertEquals(artifact.formVersion, reused.formVersion)
        assertNull(reused.woDispatchSpec)
        publishService.disable(formKey)
        assertFormError(40927) { workOrderDispatch.save(formKey, createdVersion(formKey), spec) }
    }

    @Test
    fun `发布端口适配——校验失败 42271 携 issues 与表单查无 40425`() {
        woType("076000", "发布端口负", 1, "", null)
        woType("076100", "发布端口负二级", 2, "076000", "FP02")
        activeTable("wo_it_relbad", ColumnDef("col_str", PgColumnType.VARCHAR, length = 64))
        defService.create(FormDefService.CreateCmd("it-relbad", "发布端口负", null, null, "076100"))
        fieldService.saveFields("it-relbad", listOf(cmd("f_str", groupName = "basic")))
        // 只落字段不落绑定 → 校验链 #12 ERROR → 42271 携 issues（MANDATORY 语义——tx{} 模拟调用方事务）
        val ex =
            assertFailsWith<KortexException> {
                tx { releasePortAdapter.publishForRelease("it-relbad", "it", OffsetDateTime.now(ZoneOffset.UTC)) }
            }
        assertEquals(42271, ex.errorCode.code)
        assertTrue(ex.issues.orEmpty().isNotEmpty())
        assertTrue(ex.issues.orEmpty().any { it.field == "12" }, "issues 携 checkId：${ex.issues}")
        // 查无 40425
        assertFormError(40425) { tx { releasePortAdapter.publishForRelease("it-ghost", "it", OffsetDateTime.now(ZoneOffset.UTC)) } }
    }

    @Test
    fun `WARN 放行与 ERROR 拦发——Check18 接线发布链`() {
        // ERROR 臂：userTasks n1+n2 只绑 n1 → Check18 ① ERROR → 42271
        relportFixture("it-relerr", "077000", "077100", "wo_it_relerr", "FP05")
        flowPort.draft(
            "std-relerr-flow",
            listOf(
                ProcessNodeRef("n1", "审批"),
                ProcessNodeRef("n2", "复核"),
            ),
        )
        flowPort.mergeForTest(
            "std-relerr-flow",
            bindings =
                listOf(
                    ProcessNodeBindingRef(
                        "n1",
                        "it-relerr",
                        0,
                        listOf(
                            ProcessBlockModeRef("basic", "EDIT"),
                        ),
                    ),
                ),
        )
        tx {
            defRepo.updatePublishConfig(
                tx { defRepo.findByKey("it-relerr") }!!.id,
                PublishConfigView(approvalKey = "std-relerr-flow"),
                "it",
                OffsetDateTime.now(ZoneOffset.UTC),
            )
        }
        assertFormError(42271) { tx { releasePortAdapter.publishForRelease("it-relerr", "it", OffsetDateTime.now(ZoneOffset.UTC)) } }

        // WARN 臂：仅 n1 + 绑 basic + 块目录 basic+detail → detail 未绑 WARN 放行进产物
        relportFixture("it-relwarn", "078000", "078100", "wo_it_relwarn", "FP06")
        layoutService.saveLayout("it-relwarn", blocksLayout("basic", "detail"))
        flowPort.draft(
            "std-relwarn-flow",
            listOf(
                ProcessNodeRef("n1", "审批"),
            ),
        )
        flowPort.mergeForTest(
            "std-relwarn-flow",
            bindings =
                listOf(
                    ProcessNodeBindingRef(
                        "n1",
                        "it-relwarn",
                        0,
                        listOf(
                            ProcessBlockModeRef("basic", "EDIT"),
                        ),
                    ),
                ),
            dispatches =
                listOf(
                    ProcessNodeDispatchRef(
                        "n1",
                        """{"nodeKey":"n1","steps":[{"dispatcher":"PERSON","config":{"user":"a"}}],"fallbackChain":["SUPERIOR"]}""",
                    ),
                ),
        )
        tx {
            defRepo.updatePublishConfig(
                tx { defRepo.findByKey("it-relwarn") }!!.id,
                PublishConfigView(approvalKey = "std-relwarn-flow"),
                "it",
                OffsetDateTime.now(ZoneOffset.UTC),
            )
        }
        val artifact = tx { releasePortAdapter.publishForRelease("it-relwarn", "it", OffsetDateTime.now(ZoneOffset.UTC)) }
        assertTrue(artifact.warnings.any { it.contains("detail") }, "WARN 进产物：${artifact.warnings}")
        // 复用臂同样过链（无脏稿 = 复用 v1，WARN 照样随行——脏稿判据不含块目录/节点绑定）
        val reuseWarn = tx { releasePortAdapter.publishForRelease("it-relwarn", "it", OffsetDateTime.now(ZoneOffset.UTC)) }
        assertTrue(reuseWarn.reused, "无脏稿 = 复用版本")
        assertTrue(reuseWarn.warnings.any { it.contains("detail") }, "复用臂 WARN 进产物：${reuseWarn.warnings}")
    }

    @Test
    fun `复用臂同事务重跑校验链——表单无脏稿但节点绑定悬空拦发`() {
        // 场景 = 「校验后改稿」窗口：表单侧六段快照全同（故走复用臂），脏的只有流程草稿的节点绑定，
        // 绑到块目录里没有的块。复用臂不跑链 = 未校验发布直接落台账（本用例钉住的正是这个洞）。
        // 触发面取流程草稿而非表单布局：本仓脏稿判据已含布局（块目录改动会走脏稿臂），
        // 只有流程草稿面的改动才留在判据之外，能真正把复用臂这条路走通
        relportFixture("it-relreuse", "081000", "081100", "wo_it_relreuse", "FP10")
        flowPort.draft("std-relreuse-flow", listOf(ProcessNodeRef("n1", "审批")))
        flowPort.mergeForTest(
            "std-relreuse-flow",
            bindings =
                listOf(
                    ProcessNodeBindingRef(
                        "n1",
                        "it-relreuse",
                        0,
                        listOf(ProcessBlockModeRef("basic", "EDIT")),
                    ),
                ),
            dispatches =
                listOf(
                    ProcessNodeDispatchRef(
                        "n1",
                        """{"nodeKey":"n1","steps":[{"dispatcher":"PERSON","config":{"user":"a"}}],"fallbackChain":["SUPERIOR"]}""",
                    ),
                ),
        )
        tx {
            defRepo.updatePublishConfig(
                tx { defRepo.findByKey("it-relreuse") }!!.id,
                PublishConfigView(approvalKey = "std-relreuse-flow"),
                "it",
                OffsetDateTime.now(ZoneOffset.UTC),
            )
        }
        // 首发过闸（v1）
        val first = tx { releasePortAdapter.publishForRelease("it-relreuse", "it", OffsetDateTime.now(ZoneOffset.UTC)) }
        assertEquals(1, first.formVersion)
        // 只改流程草稿的节点绑定：n1 改指不在块目录的 ghost（Check18 ② ERROR）。表单侧判据全同
        // （字段 / 布局含块目录 / 绑定 / 声明行 / 表组 / 类型绑定 / 发布配置均未动）⇒ 仍判「无脏稿」走复用臂，
        // 故这条拦发只可能来自复用臂的链，不是脏稿臂顺带跑的
        flowPort.mergeForTest(
            "std-relreuse-flow",
            bindings =
                listOf(
                    ProcessNodeBindingRef("n1", "it-relreuse", 0, listOf(ProcessBlockModeRef("ghost", "EDIT"))),
                ),
            dispatches =
                listOf(
                    ProcessNodeDispatchRef(
                        "n1",
                        """{"nodeKey":"n1","steps":[{"dispatcher":"PERSON","config":{"user":"a"}}],"fallbackChain":["SUPERIOR"]}""",
                    ),
                ),
        )
        assertFalse(publishService.hasDraftChanges("it-relreuse"), "流程草稿改动不入表单脏稿判据")
        val ex =
            assertFailsWith<KortexException> {
                tx { releasePortAdapter.publishForRelease("it-relreuse", "it", OffsetDateTime.now(ZoneOffset.UTC)) }
            }
        assertEquals(42271, ex.errorCode.code)
        assertTrue(ex.issues.orEmpty().any { it.field == "18" }, "复用臂携 Check18 issues：${ex.issues}")
        // 复用臂零写面：拦发后 currentVersion 仍为 1
        assertEquals(1, defService.require("it-relreuse").currentVersion)
        // 绑定声明读面（flow 侧首发校验锚）：绑定在 = 声明键；未绑 / 查无 = null（MANDATORY 读面——事务内调）
        val bound =
            tx {
                Triple(
                    releasePortAdapter.boundProcessDefKey("it-relreuse"),
                    releasePortAdapter.boundProcessDefKey("it-relport"),
                    releasePortAdapter.boundProcessDefKey("it-ghost"),
                )
            }
        assertEquals(Triple("std-relreuse-flow", null, null), bound)
    }

    @Test
    fun `联合发布独占定案——发布臂落 owner 锁与他族抢表拦发`() {
        // 一表一次（裁定②四类全独占）的权威落点 = 联合发布事务：表组生成器直插的绑定行不占锁、
        // 字段绑定写面的先占声明随解绑释放，只有发布臂 CAS 定案（否则两张从未落锁的表单可双双发布同表）
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        activeTable("wo_it_owner", ColumnDef("col_str", PgColumnType.VARCHAR, length = 64))
        // woType 码取 AABBCC 路径码（#4 的祖先链由码推导，不是 parent_code——一级须 AA0000 形态）
        ownerFixture("it-own-a", "210000", "211100", "wo_it_owner", "FP21")
        assertEquals(null, tx { registryRepo.findByName("wo_it_owner") }!!.ownerFormKey, "生成器绑定行不占锁")

        tx { releasePortAdapter.publishForRelease("it-own-a", "it", now) }
        assertEquals("it-own-a", tx { registryRepo.findByName("wo_it_owner") }!!.ownerFormKey, "发布臂 CAS 独占")

        // 他族抢同表：发布校验拦（42271 携跨族明细），owner 锁不动、零新版本
        ownerFixture("it-own-b", "220000", "221100", "wo_it_owner", "FP22")
        val ex =
            assertFailsWith<KortexException> {
                tx { releasePortAdapter.publishForRelease("it-own-b", "it", now) }
            }
        assertEquals(42271, ex.errorCode.code)
        // 跨族明细按引用面出闸：绑定行引用 = #12，表组行引用 = #16（本上下文只挂 #12——
        // #16/#17 归表组 IT 与校验单测，两臂同码同处置）
        assertTrue(ex.issues.orEmpty().any { it.field == "12" || it.field == "16" }, "他族占用进跨族明细：${ex.issues}")
        assertEquals("it-own-a", tx { registryRepo.findByName("wo_it_owner") }!!.ownerFormKey)
        assertEquals(0, defService.require("it-own-b").currentVersion)

        // 幂等重放：同 form 再发一次不撞自己的锁
        fieldService.saveFields("it-own-a", listOf(cmd("f_str", groupName = "basic"), cmd("f_str2", groupName = "basic")))
        tx { bindingRepo.insert("it-own-a", "f_str2", "wo_it_owner", "col_str", "it", now) }
        val again = tx { releasePortAdapter.publishForRelease("it-own-a", "it", now) }
        assertEquals(2, again.formVersion)
        assertFalse(again.reused)
    }

    @Test
    fun `流程表单清单——status 三态投影与 woType 或 status 筛选`() {
        // 自包含夹具（JUnit 无序执行——不依赖其他测试的资产）
        relportFixture("it-rellist", "079000", "079100", "wo_it_rellist", "FP07")
        fakeReleasePort.releases["it-rellist"] = 1 // PUBLISHED 基线
        // READY 形：前六步全就绪（④ 绑流程草稿 + ⑤ 节点绑块 + ⑥ 节点分派）
        relportFixture("it-relready", "079400", "079500", "wo_it_relready", "FP08")
        tx {
            defRepo.updatePublishConfig(
                tx { defRepo.findByKey("it-relready") }!!.id,
                PublishConfigView(approvalKey = "std-relready-flow"),
                "it",
                OffsetDateTime.now(ZoneOffset.UTC),
            )
        }
        flowPort.draft(
            "std-relready-flow",
            listOf(
                ProcessNodeRef("n1", "审批"),
            ),
        )
        flowPort.mergeForTest(
            "std-relready-flow",
            bindings =
                listOf(
                    ProcessNodeBindingRef(
                        "n1",
                        "it-relready",
                        0,
                        listOf(
                            ProcessBlockModeRef("basic", "EDIT"),
                        ),
                    ),
                ),
            dispatches =
                listOf(
                    ProcessNodeDispatchRef(
                        "n1",
                        """{"nodeKey":"n1","steps":[{"dispatcher":"PERSON","config":{"user":"a"}}],"fallbackChain":["SUPERIOR"]}""",
                    ),
                ),
        )
        // DRAFT 形：只建定义（无字段无绑定无表组）→ 前六步未就绪
        woType("079200", "发布端口清单", 1, "", null)
        woType("079300", "发布端口清单二级", 2, "079200", "FP03")
        defService.create(FormDefService.CreateCmd("it-rellist2", "发布端口清单", null, null, "079300"))
        val all = listService.list(1, 50, null, null)
        val byKey = all.items.associateBy { it.formKey }
        assertEquals("PUBLISHED", byKey.getValue("it-rellist").status)
        assertEquals(1, byKey.getValue("it-rellist").latestReleaseVersion)
        assertEquals("READY", byKey.getValue("it-relready").status)
        assertEquals("std-relready-flow", byKey.getValue("it-relready").processDefKey)
        assertEquals("DRAFT", byKey.getValue("it-rellist2").status)
        // 投影 getter 面（formName / updatedAt / 分页面）
        assertEquals("发布端口", byKey.getValue("it-rellist").name)
        assertNotNull(byKey.getValue("it-rellist").updatedAt)
        assertEquals(1, all.page)
        assertEquals(50, all.size)
        assertTrue(all.total >= 3)
        assertTrue(all.totalPages >= 1)
        // status 筛选：过滤失效返回空集时 all/none 同真，故命中锚必配（谓词 = FlowFormListService.kt:59）
        // 命中锚 it-rellist = PUBLISHED（:1788 同方法钉态）；排除锚 = 本用例 READY / DRAFT 两形
        val publishedOnly = listService.list(1, 50, "PUBLISHED", null)
        val publishedKeys = publishedOnly.items.map { it.formKey }
        assertTrue(publishedKeys.contains("it-rellist"), "PUBLISHED 臂须命中 it-rellist：$publishedKeys")
        assertTrue(publishedOnly.items.all { it.status == "PUBLISHED" })
        assertTrue(publishedKeys.none { it == "it-relready" }, "READY 形不入 PUBLISHED 臂：$publishedKeys")
        assertTrue(publishedKeys.none { it == "it-rellist2" }, "DRAFT 形不入 PUBLISHED 臂：$publishedKeys")
        // woType 筛选
        val byType = listService.list(1, 50, null, "079100")
        assertTrue(byType.items.all { it.woTypeCode == "079100" })
        assertTrue(byType.items.any { it.formKey == "it-rellist" })
    }

    @Test
    fun `按节点预览——START 与 TASK 与 HISTORY 三态裁剪`() {
        // 自包含夹具（JUnit 无序执行）：块 basic+detail，n1 绑 basic×EDIT + detail×VIEW（editable 过滤供源）；
        // 字段 f_str/f_det 归块 + f_free 无归属（schema 裁剪过滤臂供源）
        relportFixture("it-relprev", "080000", "080100", "wo_it_relprev", "FP09")
        layoutService.saveLayout("it-relprev", blocksLayout("basic", "detail"))
        fieldService.saveFields(
            "it-relprev",
            listOf(cmd("f_str", groupName = "basic"), cmd("f_det", groupName = "detail"), cmd("f_free")),
        )
        flowPort.draft(
            "std-relprev-flow",
            listOf(
                ProcessNodeRef("n1", "审批"),
            ),
        )
        flowPort.mergeForTest(
            "std-relprev-flow",
            bindings =
                listOf(
                    ProcessNodeBindingRef(
                        "n1",
                        "it-relprev",
                        0,
                        listOf(
                            ProcessBlockModeRef("basic", "EDIT"),
                            ProcessBlockModeRef("detail", "VIEW"),
                        ),
                    ),
                ),
        )
        // 绑定投影读通道锚 = publishConfig.approvalKey（缺省 = 读恒空）——预览前先绑流程
        tx {
            defRepo.updatePublishConfig(
                tx { defRepo.findByKey("it-relprev") }!!.id,
                PublishConfigView(approvalKey = "std-relprev-flow"),
                "it",
                OffsetDateTime.now(ZoneOffset.UTC),
            )
        }
        val start = previewService.preview("it-relprev", null, null)
        assertEquals(2, start.visibleBlocks.size)
        assertEquals(listOf("basic", "detail"), start.editableBlockKeys)
        // 投影 getter 面（formKey/nodeKey/viewMode/sampleData——发起态 = nodeKey null / START 语义）
        assertEquals("it-relprev", start.formKey)
        assertNull(start.nodeKey)
        assertEquals("START", start.viewMode)
        assertEquals(JsonObject(emptyMap()), start.sampleData)
        val task = previewService.preview("it-relprev", "n1", "TASK")
        assertEquals(listOf("basic", "detail"), task.visibleBlocks.map { it.blockKey })
        assertEquals(listOf("basic"), task.editableBlockKeys)
        assertTrue(task.schema.toString().contains("f_str"), "结构段裁剪：${task.schema}")
        assertEquals("TASK", task.viewMode)
        val ghost = previewService.preview("it-relprev", "n9", "TASK")
        assertTrue(ghost.visibleBlocks.isEmpty())
        assertTrue(ghost.editableBlockKeys.isEmpty())
        val history = previewService.preview("it-relprev", "n1", "HISTORY")
        assertEquals(2, history.visibleBlocks.size)
        assertTrue(history.editableBlockKeys.isEmpty())
        assertEquals("HISTORY", history.viewMode)
        // 未知词 = START 发起语义兜底
        assertEquals(2, previewService.preview("it-relprev", null, "WEIRD").visibleBlocks.size)
    }

    /** 发布端口负例/正例共用 fixture（表组 + 绑定 + 布局 + 字段定稿——块目录缺省 basic；woType 名随 defKey 派生 + prefix 逐夹具显式——uk_wo_type_parent_name / uk_wo_type_prefix 双唯一约束禁跨夹具撞键） */
    private fun relportFixture(
        defKey: String,
        woType: String,
        woTypeParent: String,
        table: String,
        prefix: String,
    ) {
        woType(woType, "发布端口·$defKey", 1, "", null)
        woType(woTypeParent, "发布端口二级·$defKey", 2, woType, prefix)
        activeTable(table, ColumnDef("col_str", PgColumnType.VARCHAR, length = 64))
        defService.create(FormDefService.CreateCmd(defKey, "发布端口", null, null, woTypeParent))
        fieldService.saveFields(defKey, listOf(cmd("f_str", groupName = "basic")))
        bindingService.saveBindings(defKey, listOf(FieldBindingService.BindingCmd("f_str", table, "col_str")))
        layoutService.saveLayout(defKey, blocksLayout("basic"))
        tx {
            groupRepo.insert(defKey, table, TableGroupRole.MAIN, null, null, "主表", 0, 0, "it", OffsetDateTime.now(ZoneOffset.UTC))
        }
    }

    /** 独占定案夹具（与 relportFixture 同形，唯一差别 = 绑定行走仓直插 = 表组生成器同路径，不经字段绑定写面 ⇒ owner 锁缺位） */
    private fun ownerFixture(
        formKey: String,
        woType: String,
        woTypeParent: String,
        table: String,
        prefix: String,
    ) {
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        woType(woType, "独占·$formKey", 1, "", null)
        woType(woTypeParent, "独占二级·$formKey", 2, woType, prefix)
        defService.create(FormDefService.CreateCmd(formKey, "独占定案", null, null, woTypeParent))
        fieldService.saveFields(formKey, listOf(cmd("f_str", groupName = "basic")))
        layoutService.saveLayout(formKey, blocksLayout("basic"))
        tx {
            groupRepo.insert(formKey, table, TableGroupRole.MAIN, null, null, "主表", 0, 0, "it", now)
            bindingRepo.insert(formKey, "f_str", table, "col_str", "it", now)
        }
    }
}

// ============================================================ R15-4 联合发布面（发布端口适配 / 清单 / 预览 / WARN 放行）

/** 发布基线端口契约 fake（内存台账——PUBLISHED 投影供源；release 编排真身归 flow IT/app 桥 IT） */
class FakeFlowFormReleasePort : FlowFormReleasePort {
    val releases = mutableMapOf<String, Int>()

    override fun release(
        formKey: String,
        idempotencyKey: String?,
        actor: String,
    ): ReleaseResultValue = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "设计模块测试面不触发布编排")

    override fun listReleases(
        formKey: String,
        page: Int,
        size: Int,
    ): Pair<List<ReleaseSummaryValue>, Long> =
        releases[formKey]
            ?.let { v ->
                listOf(
                    ReleaseSummaryValue(v, 1, 1, "hash-it", "manifest-it", "it", OffsetDateTime.now(ZoneOffset.UTC)),
                ) to 1L
            }
            ?: (emptyList<ReleaseSummaryValue>() to 0L)

    override fun releaseDetail(
        formKey: String,
        releaseVersion: Int,
    ): ReleaseDetailValue? = null

    override fun validateForRelease(formKey: String): List<CompileIssueValue> = emptyList()
}
