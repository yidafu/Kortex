package dev.yidafu.kortex.design.modeling

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.SchemaPlanStatus
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.FormDefService
import dev.yidafu.kortex.design.modeling.form.core.FormFieldService
import dev.yidafu.kortex.design.modeling.form.core.FormLayoutService
import dev.yidafu.kortex.design.modeling.form.core.FormPublishService
import dev.yidafu.kortex.design.modeling.form.core.FormVersionQueryService
import dev.yidafu.kortex.design.modeling.form.core.binding.FieldBindingService
import dev.yidafu.kortex.design.modeling.form.core.flowform.FlowFormAssetSourceAdapter
import dev.yidafu.kortex.design.modeling.form.core.flowform.NodeBindingService
import dev.yidafu.kortex.design.modeling.form.core.flowform.NodeDispatchService
import dev.yidafu.kortex.design.modeling.form.core.port.QuickJsScriptEvaluatorAdapter
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadAdapter
import dev.yidafu.kortex.design.modeling.form.core.port.WoTypeQueryAdapter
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
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldSaveCmd
import dev.yidafu.kortex.design.modeling.form.core.widget.WidgetRegistryService
import dev.yidafu.kortex.design.modeling.form.domain.repository.FieldBindingRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormLayoutRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormTableGroupRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormWidgetRepository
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
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.sql.DataSource
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.eq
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
 * P6.2 跨子域联动 IT（表结构子域 × 表单子域全链真库走查；C7 收口核对面）：
 * 正链 = 建模建表 → 草稿加列 → 方案生成/审核/执行（表 ACTIVE）→ 建表单绑列（叶子直绑，主表声明行不存在）
 * → 块目录布局（R13）→ 发布快照锁定 bindings + tableVersions（R6 二元锁定）+ blocks（R13-c）。
 * 负臂 = DRAFT 表绑列（写面 42201 守卫 + 发布 Check12 非 ACTIVE）、绑满后新增字段未同步绑定（Check12）、
 * 表结构 drift（Check11）、平台表拒绑（kx_work_order）。
 * 共享库跨测试方法持久——表名/表单键/类型码按用例参数化唯一，不做清理（参照既有 IT 手法）。
 */

@SpringBootTest(classes = [FormTableLinkIT.Cfg::class])
class FormTableLinkIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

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
        FormFieldService::class,
        FormLayoutService::class,
        FormPublishService::class,
        FlowFormAssetSourceAdapter::class,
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
        Check01Bean::class,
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

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = 执行 V1+V2 迁移 SQL 真身（与 FormModelingIT 同款；test resources 挂 app migrations 目录） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val sql =
                listOf(
                    "V1__design_modeling_table.sql",
                    "V2__design_modeling_form.sql",
                    "V4__runtime_work_order.sql",
                    "V17__flow_core_tables.sql",
                    "V18__flow_form_release.sql",
                    "V29__design_work_order_dispatch.sql",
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

    // 校验链 bean（@Component 扫描在切片上下文不生效——显式装配十三条）
    class Check01Bean : Check01Keys()

    class Check02Bean : Check02Immutability()

    class Check03Bean : Check03Binding()

    class Check05Bean : Check05WidgetCompat()

    class Check07Bean : Check07Subtable()

    class Check08Bean : Check08Conditions()

    class Check09Bean :
        Check09Scripts(
            QuickJsScriptEvaluatorAdapter(
                BoundScriptEvaluator(
                    ScriptFunctionRegistry(
                        SpiRegistry(
                            PluginStateSource {
                                true
                            },
                        ),
                        emptyList(),
                    ),
                ),
            ),
        )

    class Check10Bean : Check10Deadline()

    class Check11Bean : Check11SchemaDrift()

    class Check12Bean : Check12Bindings()

    class Check13Bean : Check13Blocks()

    @Autowired
    lateinit var defService: FormDefService

    @Autowired
    lateinit var fieldService: FormFieldService

    @Autowired
    lateinit var layoutService: FormLayoutService

    @Autowired
    lateinit var publishService: FormPublishService

    @Autowired
    lateinit var versionQueryService: FormVersionQueryService

    @Autowired
    lateinit var bindingService: FieldBindingService

    @Autowired
    lateinit var modelService: TableModelService

    @Autowired
    lateinit var planService: SchemaPlanService

    @Autowired
    lateinit var reviewService: SchemaReviewService

    @Autowired
    lateinit var executionService: SchemaExecutionService

    @Autowired
    lateinit var registryService: TableRegistryService

    @Autowired
    lateinit var registryRepo: TableRegistryRepository

    @Autowired
    lateinit var outbox: RecordingOutbox

    @Autowired
    lateinit var txTemplate: TransactionTemplate

    @Autowired
    lateinit var ds: DataSource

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
        label: String = key,
        groupName: String? = null,
    ): FieldSaveCmd = FieldSaveCmd(key, null, label, dataType, widget, false, false, false, null, true, null, "NONE", 0, groupName, null)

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

    /** 建模建表直通 ACTIVE（方案 → 审核 → 执行，登记三件套 v1） */
    private fun activeTableChain(
        tableName: String,
        vararg cols: ColumnDef,
    ) {
        modelService.createTable(TableModelService.CreateCmd(tableName, null, TableRole.MAIN, TableStructure(cols.toList())))
        val plan = planService.generate(tableName)
        reviewService.approve(plan.id)
        assertEquals(SchemaPlanStatus.SUCCESS, executionService.execute(plan.id).status)
        assertEquals(TableStatus.ACTIVE, tx { registryRepo.findByName(tableName) }!!.status)
    }

    private fun blockKeyOf(snapshot: JsonObject): String =
        (((snapshot["blocks"] as JsonArray).first() as JsonObject)["blockKey"] as JsonPrimitive).content

    @Test
    fun `正链——建表加列执行到表单绑定发布快照锁定`() {
        // ── 表结构子域：建模 → 草稿加列 → 方案 → 审核 → 执行（表 ACTIVE v1）──
        modelService.createTable(
            TableModelService.CreateCmd(
                "wo_link_pos",
                "联动正链表",
                TableRole.MAIN,
                TableStructure(listOf(ColumnDef("col_title", PgColumnType.VARCHAR, length = 64))),
            ),
        )
        val draftRow = tx { registryRepo.findByName("wo_link_pos")!! }
        assertEquals(TableStatus.DRAFT, draftRow.status)
        assertEquals(0, draftRow.currentStructureVersion)
        // 草稿期编辑加列（DRAFT 自由编辑——演进白名单只对已执行结构生效）
        modelService.updateTable(
            "wo_link_pos",
            TableModelService.UpdateCmd(
                null,
                TableStructure(
                    listOf(
                        ColumnDef("col_title", PgColumnType.VARCHAR, length = 64),
                        ColumnDef("col_note", PgColumnType.VARCHAR, length = 255),
                    ),
                ),
                draftRow.versionNo,
            ),
        )
        val plan = planService.generate("wo_link_pos")
        assertEquals(SchemaPlanStatus.PENDING_REVIEW, plan.status)
        assertContains(
            planService
                .detail(plan.id)
                .changes
                .single()
                .ddlText,
            "CREATE TABLE",
        )
        reviewService.approve(plan.id)
        assertEquals(SchemaPlanStatus.SUCCESS, executionService.execute(plan.id).status)
        val activeRow = tx { registryRepo.findByName("wo_link_pos")!! }
        assertEquals(TableStatus.ACTIVE, activeRow.status)
        assertEquals(1, activeRow.currentStructureVersion)

        // ── 表单子域：建表单 → 字段（块归属）→ 布局块目录 → 叶子直绑列 ──
        woType("070000", "联动", 1, "", null)
        woType("070001", "联动正链二级", 2, "070000", "LK01")
        defService.create(FormDefService.CreateCmd("it-link-pos", "联动正链表单", null, null, "070001"))
        fieldService.saveFields(
            "it-link-pos",
            listOf(
                cmd("f_title", groupName = "apply"),
                cmd("f_note", dataType = "text", widget = "textarea", groupName = "apply"),
            ),
        )
        layoutService.saveLayout("it-link-pos", blocksLayout("apply"))
        bindingService.saveBindings(
            "it-link-pos",
            listOf(
                FieldBindingService.BindingCmd("f_title", "wo_link_pos", "col_title"),
                FieldBindingService.BindingCmd("f_note", "wo_link_pos", "col_note"),
            ),
        )

        // ── 发布：快照锁定 bindings + tableVersions（含该表 schema 版本）+ blocks ──
        val result = publishService.publish("it-link-pos")
        assertTrue(result.published, "issues=${result.issues}")
        assertEquals(1, result.version)
        assertContains(outbox.events.map { it.eventType }, "design.form.published")
        assertEquals("it-link-pos", tx { registryRepo.findByName("wo_link_pos") }!!.ownerFormKey) // owner 首绑锁定
        val snapshot = versionQueryService.getVersionSnapshot("it-link-pos", "1") as JsonObject
        val bindingsJson = snapshot["bindings"] as JsonArray
        val bindingsByField =
            bindingsJson.associate {
                ((it as JsonObject)["fieldKey"] as JsonPrimitive).content to
                    ((it["columnName"] as JsonPrimitive).content to (it["tableName"] as JsonPrimitive).content)
            }
        assertEquals("col_title" to "wo_link_pos", bindingsByField.getValue("f_title"))
        assertEquals("col_note" to "wo_link_pos", bindingsByField.getValue("f_note"))
        assertEquals(1, ((snapshot["tableVersions"] as JsonObject)["wo_link_pos"] as JsonPrimitive).content.toInt())
        assertEquals("apply", blockKeyOf(snapshot))
    }

    @Test
    fun `负臂——草稿表绑列守卫与发布期非 ACTIVE 与未同步绑定`() {
        // ① 写面守卫：DRAFT 表（未生成方案未执行）绑列 → 42201 聚检（绑定表非 ACTIVE）
        modelService.createTable(
            TableModelService.CreateCmd(
                "wo_link_neg_draft",
                null,
                TableRole.MAIN,
                TableStructure(listOf(ColumnDef("c1", PgColumnType.TEXT))),
            ),
        )
        defService.create(FormDefService.CreateCmd("it-link-neg1", "草稿绑列", null, null, null))
        fieldService.saveFields("it-link-neg1", listOf(cmd("f_a")))
        val draftBind =
            assertFailsWith<KortexException> {
                bindingService.saveBindings(
                    "it-link-neg1",
                    listOf(FieldBindingService.BindingCmd("f_a", "wo_link_neg_draft", "c1")),
                )
            }
        assertEquals(42201, draftBind.errorCode.code)

        // ② 发布期 Check12 非 ACTIVE 臂（写面守卫在先，正常链不可达——注册行直降 DRAFT 构造存量态）
        activeTableChain("wo_link_neg2", ColumnDef("col_a", PgColumnType.VARCHAR, length = 64))
        defService.create(FormDefService.CreateCmd("it-link-neg2", "降档绑定", null, null, null))
        fieldService.saveFields("it-link-neg2", listOf(cmd("f_x", groupName = "main")))
        layoutService.saveLayout("it-link-neg2", blocksLayout("main"))
        bindingService.saveBindings("it-link-neg2", listOf(FieldBindingService.BindingCmd("f_x", "wo_link_neg2", "col_a")))
        tx {
            TableRegistryTable.update({ TableRegistryTable.dataTable eq "wo_link_neg2" }) {
                it[TableRegistryTable.status] = TableStatus.DRAFT.name
            }
        }
        val stale = publishService.publish("it-link-neg2")
        assertFalse(stale.published)
        assertContains(stale.issues.first { it.checkId == "12" }.message, "绑定表非 ACTIVE")
        tx {
            TableRegistryTable.update({ TableRegistryTable.dataTable eq "wo_link_neg2" }) {
                it[TableRegistryTable.status] = TableStatus.ACTIVE.name
            }
        }

        // ③ 绑满后新增字段未同步绑定 → Check12「字段未绑定列」
        fieldService.saveFields("it-link-neg2", listOf(cmd("f_x", groupName = "main"), cmd("f_y", groupName = "main")))
        val unboundField = publishService.publish("it-link-neg2")
        assertFalse(unboundField.published)
        assertEquals("字段未绑定列：f_y（强制全绑定，R6）", unboundField.issues.first { it.checkId == "12" }.message)
    }

    @Test
    fun `负臂——表结构漂移发布阻断与平台表拒绑`() {
        activeTableChain("wo_link_drift", ColumnDef("col_d", PgColumnType.VARCHAR, length = 64))
        woType("070100", "漂移二级", 2, "070000", "LK02")
        defService.create(FormDefService.CreateCmd("it-link-drift", "漂移表单", null, null, "070100"))
        fieldService.saveFields("it-link-drift", listOf(cmd("f_d", groupName = "main")))
        layoutService.saveLayout("it-link-drift", blocksLayout("main"))
        bindingService.saveBindings("it-link-drift", listOf(FieldBindingService.BindingCmd("f_d", "wo_link_drift", "col_d")))
        assertTrue(publishService.publish("it-link-drift").published)

        // 外部直改 live 库 → drift-check → DRIFT_DETECTED
        ds.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { it.execute("ALTER TABLE wo_link_drift ADD COLUMN stray bigint") }
        }
        assertTrue(registryService.driftCheck("wo_link_drift").differences.isNotEmpty())
        assertEquals(DriftStatus.DRIFT_DETECTED, tx { registryRepo.findByName("wo_link_drift") }!!.driftStatus)

        // 草稿变更解锁再发布 → Check11 拒（引用表结构漂移未复核）
        fieldService.saveFields("it-link-drift", listOf(cmd("f_d", label = "改标", groupName = "main")))
        val drifted = publishService.publish("it-link-drift")
        assertFalse(drifted.published)
        assertContains(drifted.issues.first { it.checkId == "11" }.message, "漂移")

        // 平台表拒绑：绑定表恒为建模器新建表（kx_work_order 平台资产不可绑）
        registryService.ensureSeeded()
        defService.create(FormDefService.CreateCmd("it-link-platform", "平台拒绑", null, null, null))
        fieldService.saveFields("it-link-platform", listOf(cmd("f_p")))
        val platform =
            assertFailsWith<KortexException> {
                bindingService.saveBindings(
                    "it-link-platform",
                    listOf(FieldBindingService.BindingCmd("f_p", "kx_work_order", "id")),
                )
            }
        assertEquals(42201, platform.errorCode.code)
    }
}
