package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.design.api.model.TableGroupSave
import dev.yidafu.kortex.design.api.model.TableGroupSaveTablesInner
import dev.yidafu.kortex.design.modeling.form.core.LayoutBlocks
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadAdapter
import dev.yidafu.kortex.design.modeling.form.core.widget.WidgetRegistryService
import dev.yidafu.kortex.design.modeling.form.domain.repository.FieldBindingRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormLayoutRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormTableGroupRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormWidgetRepository
import dev.yidafu.kortex.design.modeling.table.core.TableRegistryService
import dev.yidafu.kortex.design.modeling.table.domain.repository.TableRegistryRepository
import dev.yidafu.kortex.design.modeling.table.infra.introspect.CurrentSchemaReader
import java.time.OffsetDateTime
import javax.sql.DataSource
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterEach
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
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/*
 * 表组写链 IT（R15-2——真 PG + V1/V2/V4/V17/V18 迁移 SQL 真身；仓/适配器/生成器/锁定器全真走查）：
 * 保存落行（版本集体推进）→ 块目录/字段行/绑定行真落库（平台字段绑 ORDER 白名单 + 跨表同名消解 +
 * 系统列排除 + 控件缺位降级——本上下文无组件种子）→ 已存在块目录不覆盖 → CAS 40902 →
 * 锁定器四臂（成功/幂等/抢先 42249/悬空 40423）。
 */

@Testcontainers
@SpringBootTest(classes = [FlowFormTableGroupIT.Cfg::class])
class FlowFormTableGroupIT {
    companion object {
        private const val FORM_KEY = "ff_tg_it"

        @Container
        val pg = PostgreSQLContainer("postgres:19-alpine")
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        FormDefRepository::class,
        FormFieldRepository::class,
        FormLayoutRepository::class,
        FormTableGroupRepository::class,
        FieldBindingRepository::class,
        FormWidgetRepository::class,
        WidgetRegistryService::class,
        TableRegistryRepository::class,
        CurrentSchemaReader::class,
        TableRegistryService::class,
        TableRegistryReadAdapter::class,
        FlowFormAssetSourceAdapter::class,
        TableGroupDraftStoreAdapter::class,
        FlowFormBlockGenerator::class,
        TableGroupService::class,
        TableGroupOwnerRegistryAdapter::class,
        TableGroupOwnerLocker::class,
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
        fun auditRecorder(): AuditRecorder = NoOpAuditRecorder

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = 执行 V1+V2+V4+V17+V18 迁移 SQL 真身（FlowFormReadIT 同款清单） */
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

    @Autowired
    lateinit var ds: DataSource

    @Autowired
    lateinit var txTemplate: TransactionTemplate

    @Autowired
    lateinit var service: TableGroupService

    @Autowired
    lateinit var locker: TableGroupOwnerLocker

    @Autowired
    lateinit var fieldRepo: FormFieldRepository

    @Autowired
    lateinit var bindingRepo: FieldBindingRepository

    @Autowired
    lateinit var layoutRepo: FormLayoutRepository

    @Autowired
    lateinit var groupRepo: FormTableGroupRepository

    @BeforeEach
    fun seed() {
        ActorContext.set(ActorSnapshot(username = "it-actor"))
        if (ds.connection.use { conn ->
                conn
                    .createStatement()
                    .use { st ->
                        st.executeQuery("SELECT count(*) FROM kx_form_def WHERE form_key = '$FORM_KEY'").use { rs ->
                            rs.next()
                            rs.getInt(1)
                        }
                    }
            } == 0
        ) {
            sql(
                "INSERT INTO kx_form_def (form_key, name, status, current_version, fields_finalized, deleted, source, version_no, create_by, create_time, update_by, update_time) VALUES ('$FORM_KEY', '表组 IT 表单', 'DRAFT', 0, FALSE, FALSE, 'CUSTOM', 0, 'it', now(), 'it', now())",
            )
        }
        // 注册中心两表（幂等）：MAIN 双业务列（device_no 与子表同名——消解断言供源）+ 子表 join 列
        upsertTable(
            "wo_it_main",
            """
            [
              {"columnName":"business_key","columnType":"varchar","length":64,"nullable":false},
              {"columnName":"device_no","columnType":"varchar","length":64,"nullable":true,"comment":"设备编号"},
              {"columnName":"alarm_time","columnType":"timestamptz","nullable":true}
            ]
            """.trimIndent(),
        )
        upsertTable(
            "wo_it_sub",
            """
            [
              {"columnName":"business_key","columnType":"varchar","length":64,"nullable":false},
              {"columnName":"device_no","columnType":"varchar","length":64,"nullable":true},
              {"columnName":"raw_payload","columnType":"jsonb","nullable":true}
            ]
            """.trimIndent(),
        )
    }

    @AfterEach
    fun cleanup() {
        sql("DELETE FROM kx_form_field_binding WHERE form_key = '$FORM_KEY'")
        sql("DELETE FROM kx_form_field WHERE form_key = '$FORM_KEY'")
        sql("DELETE FROM kx_form_layout WHERE form_key = '$FORM_KEY'")
        sql("DELETE FROM kx_form_table_group WHERE form_key = '$FORM_KEY'")
        sql("UPDATE kx_table_registry SET owner_form_key = NULL WHERE table_name IN ('wo_it_main', 'wo_it_sub')")
        ActorContext.clear()
    }

    private fun mainEntry(sortNo: Int = 0) =
        TableGroupSaveTablesInner(
            tableName = "wo_it_main",
            role = "MAIN",
            sortNo = sortNo,
            displayName = "主表",
        )

    private fun subEntry(sortNo: Int = 1) =
        TableGroupSaveTablesInner(
            tableName = "wo_it_sub",
            role = "SUB",
            sortNo = sortNo,
            parentTableName = "wo_it_main",
            joinColumn = "business_key",
            displayName = "子表明细",
        )

    @Test
    fun `保存真链——表组行落库版本 +1 块目录字段绑定全落库`() {
        service.save(FORM_KEY, TableGroupSave(tables = listOf(mainEntry(), subEntry()), versionNo = 0))
        val rows = tx { groupRepo.listByFormKey(FORM_KEY) }
        assertEquals(2, rows.size)
        assertEquals(1L, rows[0].versionNo)
        assertEquals("MAIN", rows[0].role.name)
        assertEquals("wo_it_sub", rows[1].tableName)

        // 块目录：basic + sub_wo_it_sub 落 layout_tree blocks 段
        val blocks = tx { LayoutBlocks.parse(layoutRepo.findByKey(FORM_KEY)?.layoutTree) }
        assertEquals(listOf("basic", "sub_wo_it_sub"), blocks.map { it.blockKey })
        assertEquals("子表明细", blocks[1].title)

        // 字段行：平台 6 + 容器 1 + MAIN 业务列 2 + 子表业务列 2 = 11；系统列零生成
        val fields = tx { fieldRepo.listByFormKey(FORM_KEY, includeDeprecated = true) }
        val fieldKeys = fields.map { it.fieldKey }
        // 平台字段族逐 key 钉死字面量（PlatformOrderFields.PLATFORM_FIELDS 实数 6，BlockPlanner 消费同源
        // 常量——断言不引常量自证）：词表增删/错位生成即红
        assertEquals(6, fields.count { f -> PLATFORM_FIELDS.any { it.fieldKey == f.fieldKey } })
        for (platformKey in listOf("title", "description", "priority", "deadline_at", "started_by", "dept_code")) {
            assertContains(fieldKeys, platformKey)
        }
        assertEquals(11, fields.size) // 总数同上注构成（BlockPlanner 生成面全量落库，无系统列行）
        val systemGenerated = fields.filter { TABLE_SYSTEM_COLUMNS.contains(it.fieldKey) && it.parentFieldKey == null }
        assertTrue(systemGenerated.isEmpty(), "系统列不得自动生成字段行（默认隐藏可补入）：${systemGenerated.map { it.fieldKey }}")
        // 跨表同名列消解：MAIN.device_no 保持原名；子表列回退 wo_it_sub_device_no
        assertTrue(fields.any { it.fieldKey == "device_no" && it.groupName == "basic" && it.parentFieldKey == null })
        assertTrue(fields.any { it.fieldKey == "wo_it_sub_device_no" && it.parentFieldKey == "wo_it_sub" })
        // dataType 由列类型映射（TIMESTAMPTZ → datetime；JSONB → enum_multi）
        assertEquals("datetime", fields.first { it.fieldKey == "alarm_time" }.dataType)
        assertEquals("enum_multi", fields.first { it.fieldKey == "raw_payload" }.dataType)
        // 控件注册表空缺位降级（本上下文无组件种子）
        assertEquals("input", fields.first { it.fieldKey == "alarm_time" }.widget)
        assertEquals("input", fields.first { it.fieldKey == "wo_it_sub" }.widget)

        // 绑定行：平台字段 → kx_work_order 白名单列；业务列 → 表组列
        val bindings = tx { bindingRepo.listByFormKey(FORM_KEY) }
        // 容器字段（subtable）整表绑定无列绑定行——绑定数 = 非容器字段数
        assertEquals(fields.count { it.dataType != "subtable" }, bindings.size)
        assertTrue(bindings.any { it.fieldKey == "title" && it.tableName == "kx_work_order" && it.columnName == "title" })
        assertTrue(bindings.any { it.fieldKey == "dept_code" && it.tableName == "kx_work_order" && it.columnName == "dept_code" })
        assertTrue(bindings.any { it.fieldKey == "device_no" && it.tableName == "wo_it_main" && it.columnName == "device_no" })
        assertTrue(bindings.any { it.fieldKey == "raw_payload" && it.tableName == "wo_it_sub" && it.columnName == "raw_payload" })
    }

    @Test
    fun `控件注册表在场——默认组件解析（resolveDefault 非空臂，用后即清）`() {
        // 种三组件（string/datetime/subtable 默认）——先前用例均为空注册表面（fallback 臂已覆盖）
        val widgetSeeds =
            listOf(
                Triple("winput", "单行文本", "string"),
                Triple("wdatetime", "日期时间", "datetime"),
                Triple("wtable", "子表编辑", "subtable"),
            )
        for ((key, label, dataType) in widgetSeeds) {
            sql(
                "INSERT INTO kx_form_widget (widget_key, name, sort_no, data_types, default_for, status, source," +
                    " version_no, create_by, create_time, update_by, update_time) " +
                    "VALUES ('$key', '$label', 1, '[\"$dataType\"]', '[\"$dataType\"]', 'ENABLED', 'BUILTIN'," +
                    " 0, 'it', now(), 'it', now())",
            )
        }
        try {
            service.save(FORM_KEY, TableGroupSave(tables = listOf(mainEntry(), subEntry()), versionNo = 0))
            val fields = tx { fieldRepo.listByFormKey(FORM_KEY, includeDeprecated = true) }
            assertEquals("winput", fields.first { it.fieldKey == "device_no" }.widget) // string 默认组件
            assertEquals("wdatetime", fields.first { it.fieldKey == "alarm_time" }.widget) // datetime 默认组件
            assertEquals("wtable", fields.first { it.fieldKey == "wo_it_sub" }.widget) // subtable 默认组件
        } finally {
            sql("DELETE FROM kx_form_widget WHERE widget_key IN ('winput', 'wdatetime', 'wtable')")
        }
    }

    @Test
    fun `已存在块目录不覆盖——预置布局再保存仅落表组（幂等初始值语义）`() {
        sql(
            "INSERT INTO kx_form_layout (form_key, layout_tree, create_by, create_time, update_by, update_time) VALUES " +
                "('$FORM_KEY', '{\"blocks\":[{\"blockKey\":\"custom\",\"title\":\"自定义块\",\"sortNo\":0}]}', 'it', now(), 'it', now())",
        )
        service.save(FORM_KEY, TableGroupSave(tables = listOf(mainEntry()), versionNo = 0))
        val blocks = tx { LayoutBlocks.parse(layoutRepo.findByKey(FORM_KEY)?.layoutTree) }
        assertEquals(listOf("custom"), blocks.map { it.blockKey }) // 生成跳过——用户目录为准
        assertTrue(tx { fieldRepo.listByFormKey(FORM_KEY, includeDeprecated = true) }.isEmpty())
        assertTrue(tx { bindingRepo.listByFormKey(FORM_KEY) }.isEmpty())
        assertEquals(1, tx { groupRepo.listByFormKey(FORM_KEY) }.size)
    }

    @Test
    fun `再保存幂等重放——块目录在场字段行不重复（fieldKey 让位）`() {
        service.save(FORM_KEY, TableGroupSave(tables = listOf(mainEntry()), versionNo = 0))
        val first = tx { fieldRepo.listByFormKey(FORM_KEY, includeDeprecated = true) }.map { it.fieldKey }.toSet()
        // 清空 blocks 段模拟「用户删目录再存」——字段行让位不重复插（uk 含废弃行防线）
        sql("UPDATE kx_form_layout SET layout_tree = '{\"blocks\":[]}' WHERE form_key = '$FORM_KEY'")
        service.save(FORM_KEY, TableGroupSave(tables = listOf(mainEntry()), versionNo = 1))
        val second = tx { fieldRepo.listByFormKey(FORM_KEY, includeDeprecated = true) }.map { it.fieldKey }.toSet()
        assertEquals(first, second)
        assertEquals(first.size, tx { fieldRepo.listByFormKey(FORM_KEY, includeDeprecated = true) }.size)
    }

    @Test
    fun `CAS 失配——版本不符 40902（真库既有行版本面）`() {
        service.save(FORM_KEY, TableGroupSave(tables = listOf(mainEntry()), versionNo = 0))
        val ex = assertFailsWith<KortexException> { service.save(FORM_KEY, TableGroupSave(tables = listOf(mainEntry()), versionNo = 0)) }
        assertEquals(40902, ex.errorCode.code)
        val view = service.save(FORM_KEY, TableGroupSave(tables = listOf(mainEntry(), subEntry()), versionNo = 1))
        assertEquals(2, view.size)
        assertEquals(2L, view[0].row.versionNo)
    }

    @Test
    fun `锁定器真库——锁定成功与幂等重锁与读侧抢先 42249 与悬空 40423`() {
        service.save(FORM_KEY, TableGroupSave(tables = listOf(mainEntry(), subEntry()), versionNo = 0))
        val now = OffsetDateTime.now()
        tx { locker.lockOwners(FORM_KEY, "it-actor", now) }
        assertEquals(FORM_KEY, ownerOf("wo_it_main"))
        assertEquals(FORM_KEY, ownerOf("wo_it_sub"))
        tx { locker.lockOwners(FORM_KEY, "it-actor", now) } // 幂等重锁
        // 他族抢先：另一表单组引用同表（草稿行落他 form 后锁定）
        sql(
            "INSERT INTO kx_form_def (form_key, name, status, current_version, fields_finalized, deleted, source, version_no, create_by, create_time, update_by, update_time) VALUES ('ff_racer', '竞态表单', 'DRAFT', 0, FALSE, FALSE, 'CUSTOM', 0, 'it', now(), 'it', now()) ON CONFLICT DO NOTHING",
        )
        sql("DELETE FROM kx_form_table_group WHERE form_key = 'ff_racer'")
        sql(
            "INSERT INTO kx_form_table_group " +
                "(form_key, table_name, role, parent_table_name, join_column, display_name, sort_no, version_no, " +
                "create_by, create_time, update_by, update_time) " +
                "VALUES ('ff_racer', 'wo_it_main', 'ASSOC', NULL, NULL, '占用', 0, 0, " +
                "'it', now(), 'it', now())",
        )
        val raced =
            assertFailsWith<KortexException> { tx { locker.lockOwners("ff_racer", "it-actor", now) } }
        assertEquals(42249, raced.errorCode.code)
        assertTrue(raced.message!!.contains("四类全独占"))
        // 悬空引用：草稿行指向查无表
        sql("DELETE FROM kx_form_table_group WHERE form_key = 'ff_racer'")
        sql(
            "INSERT INTO kx_form_table_group " +
                "(form_key, table_name, role, parent_table_name, join_column, display_name, sort_no, version_no, " +
                "create_by, create_time, update_by, update_time) " +
                "VALUES ('ff_racer', 'wo_ghost', 'MAIN', NULL, NULL, '悬空', 0, 0, " +
                "'it', now(), 'it', now())",
        )
        val dangling =
            assertFailsWith<KortexException> { tx { locker.lockOwners("ff_racer", "it-actor", now) } }
        assertEquals(40423, dangling.errorCode.code)
    }

    @Test
    fun `保存期硬闸真库——他族锁定表禁选（42249 四类全独占）`() {
        sql("UPDATE kx_table_registry SET owner_form_key = 'ff_other' WHERE table_name = 'wo_it_main'")
        val ex =
            assertFailsWith<KortexException> {
                service.save(FORM_KEY, TableGroupSave(tables = listOf(mainEntry()), versionNo = 0))
            }
        assertEquals(42249, ex.errorCode.code)
        assertFalse(ex.message.isNullOrBlank())
    }

    // ------------------------------------------------------------ 走查辅助

    /** 事务模板窄包装（checkNotNull 消平台型 —— 直接读仓须在 Exposed 事务上下文内执行） */
    private fun <T> tx(block: () -> T): T = checkNotNull(txTemplate.execute { block() })

    private fun ownerOf(tableName: String): String? =
        ds.connection.use { conn ->
            conn
                .createStatement()
                .use { st ->
                    st.executeQuery("SELECT owner_form_key FROM kx_table_registry WHERE table_name = '$tableName'").use { rs ->
                        rs.next()
                        rs.getString(1)
                    }
                }
        }

    /** 注册中心幂等 upsert（structure_def jsonb 直写——列集走查供源） */
    private fun upsertTable(
        tableName: String,
        columnsJson: String,
    ) {
        sql("DELETE FROM kx_table_registry WHERE table_name = '$tableName'")
        sql(
            "INSERT INTO kx_table_registry " +
                "(table_name, display_name, status, role, platform, current_structure_version, owner_form_key, " +
                "structure_def, drift_status, version_no, create_by, create_time, update_by, update_time) " +
                "VALUES ('$tableName', '$tableName', 'ACTIVE', 'MAIN', FALSE, 3, NULL, " +
                "'{\"columns\":$columnsJson,\"indexes\":[]}', 'NOT_CHECKED', 0, 'it', now(), 'it', now())",
        )
    }

    private fun sql(statement: String) {
        ds.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { it.execute(statement) }
        }
    }
}
