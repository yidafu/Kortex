package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.design.api.model.NodeBindingSave
import dev.yidafu.kortex.design.api.model.NodeDispatchSave
import dev.yidafu.kortex.design.api.model.ProcessLinkRequest
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadAdapter
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormLayoutRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormTableGroupRepository
import dev.yidafu.kortex.design.modeling.table.core.TableRegistryService
import dev.yidafu.kortex.design.modeling.table.domain.repository.TableRegistryRepository
import dev.yidafu.kortex.design.modeling.table.infra.introspect.CurrentSchemaReader
import dev.yidafu.kortex.flow.api.ProcessNodeRef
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
 * 节点绑定/分派写链 IT（R15-3——真 PG + V1/V2/V4/V17/V18 迁移 SQL 真身；design 侧仓读链真走查 +
 * 端口契约 fake 承载草稿轴）。flow 桥真身（XML 级）归 kortex-flow 自测 + kortex-app IT/E2E 承载
 * （模块边界——design 测试不可依赖 flow 本体），本 IT 钉 design↔port 契约面：绑定/分派全量替换
 * CAS 推进 + 读回投影 + 40439/40980 + 聚合详情 readiness ④⑤⑥ 真判据 + 分派族跨保存零扰动。
 */

@Testcontainers
@SpringBootTest(classes = [FlowFormNodeIT.Cfg::class])
class FlowFormNodeIT {
    companion object {
        private const val FORM_KEY = "ff_node_it"
        private const val DEF_KEY = "std-node-it"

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
        ProcessLinkService::class,
        PublishConfigStoreAdapter::class,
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

        /** 草稿轴端口契约 fake（内存态族替换 + CAS——桥真身归 app 侧 IT/E2E） */
        @Bean
        fun flowFormAssetReadPort(): FakeFlowFormPort = FakeFlowFormPort()

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = 执行 V1+V2+V4+V17+V18 迁移 SQL 真身（FlowFormTableGroupIT 同款清单） */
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
    lateinit var bindings: NodeBindingService

    @Autowired
    lateinit var dispatchers: NodeDispatchService

    @Autowired
    lateinit var read: FlowFormReadService

    @Autowired
    lateinit var links: ProcessLinkService

    @Autowired
    lateinit var port: FakeFlowFormPort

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
                "INSERT INTO kx_form_def (form_key, name, status, current_version, fields_finalized, deleted, source, version_no, create_by, create_time, update_by, update_time) VALUES ('$FORM_KEY', '节点 IT 表单', 'DRAFT', 0, FALSE, FALSE, 'CUSTOM', 0, 'it', now(), 'it', now())",
            )
        }
        port.draft(DEF_KEY, listOf(ProcessNodeRef("n1", "组长审批"), ProcessNodeRef("n2", "主管审批")))
    }

    @AfterEach
    fun cleanup() {
        sql("UPDATE kx_form_def SET publish_config = NULL WHERE form_key = '$FORM_KEY'")
        sql("DELETE FROM kx_form_layout WHERE form_key = '$FORM_KEY'")
        ActorContext.clear()
    }

    private fun linkProcess() {
        sql("UPDATE kx_form_def SET publish_config = '{\"approvalKey\":\"$DEF_KEY\"}'::jsonb WHERE form_key = '$FORM_KEY'")
    }

    private fun layoutBlocks() {
        sql(
            "INSERT INTO kx_form_layout (form_key, layout_tree, create_by, create_time, update_by, update_time) VALUES " +
                "('$FORM_KEY', '{\"blocks\":[{\"blockKey\":\"basic\",\"title\":\"基本信息\",\"sortNo\":0},{\"blockKey\":\"detail\",\"title\":\"明细\",\"sortNo\":1}]}', 'it', now(), 'it', now())",
        )
    }

    @Test
    fun `绑定保存真链——全量替换读回投影 + CAS 推进 + 分派族零扰动`() {
        linkProcess()
        layoutBlocks()
        // 前置：分派族先落（n1 一步 PERSON）——验证绑定保存不扰动
        val savedDispatch =
            dispatchers.save(
                FORM_KEY,
                NodeDispatchSave(nodes = listOf(dispatchViewOf("n1")), versionNo = 0),
            )
        assertEquals(listOf("n1"), savedDispatch.map { it.nodeKey })
        // 绑定全量替换（n1 EDIT / n2 VIEW）
        val saved =
            bindings.save(
                FORM_KEY,
                NodeBindingSave(
                    bindings =
                        listOf(
                            bindingViewOf("n1", "basic" to "EDIT"),
                            bindingViewOf("n2", "basic" to "VIEW", "detail" to "EDIT"),
                        ),
                    versionNo = 1,
                ),
            )
        assertEquals(2, saved.size)
        assertEquals("组长审批", saved[0].nodeName)
        assertEquals(listOf("basic" to "EDIT"), saved[0].blocks.map { it.blockKey to it.mode })
        assertEquals(2L, port.processDraftVersionNo(DEF_KEY))
        // 分派族读回零扰动
        assertEquals(listOf("n1"), dispatchers.list(FORM_KEY).map { it.nodeKey })
        // CAS 失配 40980（期望值落后于现版 2）
        val ex = assertFailsWith<KortexException> { bindings.save(FORM_KEY, NodeBindingSave(emptyList(), 0)) }
        assertEquals(40980, ex.errorCode.code)
    }

    @Test
    fun `未绑流程降级——list 与 save 双端 40412（真 def 行 approvalKey 缺位）`() {
        assertTrue(bindings.list(FORM_KEY).isEmpty())
        assertTrue(dispatchers.list(FORM_KEY).isEmpty())
        val ex = assertFailsWith<KortexException> { bindings.save(FORM_KEY, NodeBindingSave(emptyList(), 0)) }
        assertEquals(40412, ex.errorCode.code)
    }

    @Test
    fun `formKey 权威查无——40439`() {
        val ex = assertFailsWith<KortexException> { bindings.list("ff_ghost") }
        assertEquals(40439, ex.errorCode.code)
    }

    @Test
    fun `聚合详情换真——nodeBindings 与 nodeDispatchers 投影 + readiness ④⑤⑥ 真判据`() {
        linkProcess()
        layoutBlocks()
        bindings.save(FORM_KEY, NodeBindingSave(listOf(bindingViewOf("n1", "basic" to "EDIT")), versionNo = 0))
        // n2 未绑块未配分派 → ①true（seed ACTIVE 表）③true（块目录在场）④true（草稿图在场）⑤⑥ false + 定位文案
        // 全集并集投影（2026-11-27 矩阵死锁修复）：n2 以空 blocks 出列——矩阵列源可起手
        val agg = read.getDetail(FORM_KEY)
        assertEquals(listOf("n1", "n2"), agg.nodeBindings.map { it.nodeKey })
        // n1 块投影精确面（非 isNotEmpty 宽松钉）：blocks = 存行的 {blockKey,mode} 原序回读
        // （NodeBindingService.kt:106-118 + NodeExtensionCodec.bindingsJson 列表序）
        assertEquals(listOf("basic" to "EDIT"), agg.nodeBindings[0].blocks.map { it.blockKey to it.mode })
        assertTrue(agg.nodeBindings[1].blocks.isEmpty())
        assertEquals(DEF_KEY, agg.processDefKey)
        assertEquals(1L, agg.processDraftVersionNo)
        assertEquals(listOf(true, false, true, true, false, false, false), agg.readiness.map { it.ready })
        assertTrue(agg.readiness[4].reason.contains("n2"))
        assertTrue(agg.readiness[5].reason.contains("n2"))
        // 补齐 n1+n2 绑定与分派（全量替换语义——另一节点须随单再存）→ ⑤⑥ true
        bindings.save(
            FORM_KEY,
            NodeBindingSave(listOf(bindingViewOf("n1", "basic" to "EDIT"), bindingViewOf("n2", "basic" to "VIEW")), versionNo = 1),
        )
        dispatchers.save(
            FORM_KEY,
            NodeDispatchSave(nodes = listOf(dispatchViewOf("n2"), dispatchViewOf("n1")), versionNo = 2),
        )
        val ready = read.getDetail(FORM_KEY)
        assertEquals(listOf(true, false, true, true, true, true, false), ready.readiness.map { it.ready })
        assertEquals("", ready.readiness[4].reason)
        // 表组行缺位（独立表单口径）→ #16/#17/#18/#19 发布链跳过面（readiness 步② false）
        assertTrue(ready.readiness[1].ready.not())
    }

    @Test
    fun `未绑流程聚合——④⑤⑥ 前置未就绪与 processDraftVersionNo null`() {
        val agg = read.getDetail(FORM_KEY)
        assertNull(agg.processDefKey)
        assertNull(agg.processDraftVersionNo)
        // ① true（TableSeedCatalog ApplicationReadyEvent 种 ACTIVE 表）；②③ 未配置 false；④–⑥ 前置未就绪
        assertEquals(listOf(true, false, false, false, false, false, false), agg.readiness.map { it.ready })
        assertEquals(FlowFormReadService.REASON_STEP4, agg.readiness[3].reason)
        assertNull(agg.processDraft)
    }

    @Test
    fun `流程绑定真链——ensureDefinition 建定义与 approvalKey 真库写读回与 1 对 1 冲突`() {
        val linked =
            links.link(
                FORM_KEY,
                ProcessLinkRequest(DEF_KEY, name = "节点 IT 审批流", createIfAbsent = true),
            )
        assertEquals(DEF_KEY, linked.ref.processDefKey)
        assertEquals("EDITING", linked.ref.status)
        assertEquals(FORM_KEY, linked.formKey)
        // 真库写读回（publishConfigStoreAdapter → FormDefRepository.updatePublishConfig 同事务落列）
        assertEquals(DEF_KEY, read.getDetail(FORM_KEY).processDefKey)
        // 1:1 冲突（已绑他键 42201）
        val ex =
            assertFailsWith<KortexException> {
                links.link(
                    FORM_KEY,
                    ProcessLinkRequest("std-other", createIfAbsent = true),
                )
            }
        assertEquals(42201, ex.errorCode.code)
    }

    // ------------------------------------------------------------ 走查辅助

    private fun sql(statement: String) {
        ds.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { it.execute(statement) }
        }
    }
}
