package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadAdapter
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormLayoutRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormTableGroupRepository
import dev.yidafu.kortex.design.modeling.table.core.TableRegistryService
import dev.yidafu.kortex.design.modeling.table.domain.repository.TableRegistryRepository
import dev.yidafu.kortex.design.modeling.table.infra.introspect.CurrentSchemaReader
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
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
 * 流程表单聚合读 IT（R15-1 起底、R15-3 扩展服务装配——真 PG + V1/V2/V4/V17/V18 迁移 SQL 真身；
 * 适配器/仓读链/registry 富化真库走查——单测 fake 面之外的事务面）。flow 端口（FlowFormAssetReadPort）
 * 本上下文不装——缺位降级臂即 prod 独立 design 运行面同形；装配桥真判据（④⑤⑥ 真值 + 扩展投影）
 * 由 FlowFormNodeIT（端口契约 fake 在场）+ kortex-app 侧 IT/冒烟承载。
 */

@Testcontainers
@SpringBootTest(classes = [FlowFormReadIT.Cfg::class])
class FlowFormReadIT {
    companion object {
        private const val FORM_KEY = "ff_read_it"

        @Container
        val pg = PostgreSQLContainer("postgres:19-alpine")
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        FormDefRepository::class,
        FormLayoutRepository::class,
        FormTableGroupRepository::class,
        TableRegistryRepository::class,
        CurrentSchemaReader::class,
        TableRegistryService::class,
        TableRegistryReadAdapter::class,
        FlowFormAssetSourceAdapter::class,
        NodeBindingService::class,
        NodeDispatchService::class,
        FlowFormReadService::class,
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

        /** flow 端口缺位上下文（prod 独立 design 运行面同形——空防降级臂 IT 走查；在场装配真判据归 FlowFormNodeIT） */
        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = 执行 V1+V2+V17+V18 迁移 SQL 真身（test resources 挂 app migrations 目录——零双源；FormModelingIT 同款；V4 供 kx_form_def.publish_config 列基座、V17 供 V18 的 execution 增列基座） */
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
    lateinit var service: FlowFormReadService

    @Autowired
    lateinit var txTemplate: TransactionTemplate

    @BeforeEach
    fun seedForm() {
        val exists =
            ds.connection.use { conn ->
                conn
                    .createStatement()
                    .use { st ->
                        st.executeQuery("SELECT count(*) FROM kx_form_def WHERE form_key = '$FORM_KEY'").use { rs ->
                            rs.next()
                            rs.getInt(1)
                        }
                    }
            } > 0
        if (!exists) {
            sql(
                "INSERT INTO kx_form_def (form_key, name, status, current_version, fields_finalized, deleted, source, version_no, create_by, create_time, update_by, update_time) VALUES ('$FORM_KEY', '聚合读 IT 表单', 'DRAFT', 0, FALSE, FALSE, 'CUSTOM', 0, 'it', now(), 'it', now())",
            )
        }
        // 步① 判据源：注册中心 ACTIVE 行自种（幂等）——TableSeedCatalog 走 ApplicationReadyEvent，
        // 本最小装配上下文不触发事件面，readiness 步① 不能依赖 seeder（DevSeedBootIT 才有全装配）
        sql(
            "INSERT INTO kx_table_registry (table_name, display_name, status, role, platform, " +
                "current_structure_version, owner_form_key, structure_def, drift_status, version_no, " +
                "create_by, create_time, update_by, update_time) " +
                "SELECT 'wo_seed_active', '种子 ACTIVE 表', 'ACTIVE', 'MAIN', FALSE, 1, NULL, " +
                "'{\"columns\":[],\"indexes\":[]}', 'NOT_CHECKED', 0, 'it', now(), 'it', now() " +
                "WHERE NOT EXISTS (SELECT 1 FROM kx_table_registry WHERE table_name = 'wo_seed_active')",
        )
    }

    /** 用例互不依赖顺序：表组/布局草稿行用后即清（「表组草稿行聚合」fixture 不外泄给空表单用例） */
    @AfterEach
    fun cleanupDraftRows() {
        sql("DELETE FROM kx_form_table_group WHERE form_key = '$FORM_KEY'")
        sql("DELETE FROM kx_form_layout WHERE form_key = '$FORM_KEY'")
    }

    @Test
    fun `formKey 不存在——40439 权威拒绝`() {
        val ex = assertFailsWith<KortexException> { service.getDetail("ff_ghost") }
        assertEquals(40439, ex.errorCode.code)
    }

    @Test
    fun `空表单聚合——flow 端口缺位 processDraft null + readiness 种子面真判据`() {
        val agg = service.getDetail(FORM_KEY)
        assertNull(agg.processDefKey)
        assertNull(agg.processDraft)
        assertNull(agg.latestReleaseVersion)
        assertTrue(agg.tableGroup.isEmpty())
        assertTrue(agg.blocks.isEmpty())
        // 步① ACTIVE ≥1 = @BeforeEach 自种注册行真判据 true；②③ 未配置 false；
        // ④–⑦ 批次解锁恒 false（诚实降级）
        assertTrue(agg.readiness[0].ready)
        assertTrue(agg.readiness[1].reason.contains("表组为空"))
        assertTrue(service.getTableGroup(FORM_KEY).isEmpty())
    }

    @Test
    fun `表组草稿行聚合——registry 富化与悬空投影 + blocks 解析 + ①②③ true`() {
        // fixture：注册中心行（ACTIVE + owner 锁定 + 结构版本 7）/ 表组三行（MAIN/SUB/悬空 ASSOC）/
        // 布局 blocks 目录一段（幂等可重入——前置清理后插入）
        sql("DELETE FROM kx_form_table_group WHERE form_key = '$FORM_KEY'")
        sql("DELETE FROM kx_form_layout WHERE form_key = '$FORM_KEY'")
        sql("DELETE FROM kx_table_registry WHERE table_name = 'wo_read_it'")
        sql(
            "INSERT INTO kx_table_registry (table_name, display_name, status, role, platform, current_structure_version, owner_form_key, structure_def, drift_status, version_no, create_by, create_time, update_by, update_time) VALUES ('wo_read_it', '读 IT 主表', 'ACTIVE', 'MAIN', FALSE, 7, '$FORM_KEY', '{\"columns\":[],\"indexes\":[]}', 'NOT_CHECKED', 0, 'it', now(), 'it', now())",
        )
        sql(
            "INSERT INTO kx_form_table_group (form_key, table_name, role, parent_table_name, join_column, display_name, sort_no, version_no, create_by, create_time, update_by, update_time) VALUES ('$FORM_KEY', 'wo_read_it', 'MAIN', NULL, NULL, '读 IT 主表', 0, 0, 'it', now(), 'it', now())",
        )
        sql(
            "INSERT INTO kx_form_table_group (form_key, table_name, role, parent_table_name, join_column, display_name, sort_no, version_no, create_by, create_time, update_by, update_time) VALUES ('$FORM_KEY', 'wo_read_it_item', 'SUB', 'wo_read_it', 'business_key', '读 IT 子表', 1, 0, 'it', now(), 'it', now())",
        )
        sql(
            "INSERT INTO kx_form_table_group (form_key, table_name, role, parent_table_name, join_column, display_name, sort_no, version_no, create_by, create_time, update_by, update_time) VALUES ('$FORM_KEY', 'wo_ghost_assoc', 'ASSOC', NULL, NULL, '悬空引用', 2, 0, 'it', now(), 'it', now())",
        )
        sql(
            "INSERT INTO kx_form_layout (form_key, layout_tree, create_by, create_time, update_by, update_time) VALUES " +
                "('$FORM_KEY', '{\"blocks\":[{\"blockKey\":\"basic\",\"title\":\"基本信息\",\"sortNo\":0},{\"blockKey\":\"items\",\"title\":\"明细\",\"sortNo\":1}]}', 'it', now(), 'it', now())",
        )

        val group = service.getTableGroup(FORM_KEY)
        assertEquals(3, group.size)
        val main = group[0]
        assertEquals("wo_read_it", main.row.tableName)
        assertEquals("ACTIVE", main.registry?.status?.name)
        assertEquals(FORM_KEY, main.registry?.ownerFormKey)
        assertEquals(7, main.registry?.currentStructureVersion)
        assertEquals("wo_read_it", group[1].row.parentTableName)
        assertNull(group[2].registry)

        val agg = service.getDetail(FORM_KEY)
        assertEquals(2, agg.blocks.size)
        assertEquals("basic", agg.blocks[0].blockKey)
        assertEquals(listOf(true, true, true, false, false, false, false), agg.readiness.map { it.ready })
    }

    private fun sql(statement: String) {
        ds.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { it.execute(statement) }
        }
    }
}
