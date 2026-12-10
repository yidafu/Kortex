package dev.yidafu.kortex.dispatch

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.dispatch.api.AtomicDispatcher
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.dispatch.api.DispatchDslStep
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.NodeDispatchSpec
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import dev.yidafu.kortex.dispatch.config.core.DispatchRuleCompilePortImpl
import dev.yidafu.kortex.dispatch.config.core.DispatchRuleService
import dev.yidafu.kortex.dispatch.config.core.RuleDraftPayload
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatchRuleRepository
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatcherStateRepository
import dev.yidafu.kortex.dispatch.core.DispatchErrorCodes
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionListRepository
import dev.yidafu.kortex.dispatch.infra.DispatchRegistrar
import dev.yidafu.kortex.dispatch.infra.DispatchTransactions
import dev.yidafu.kortex.dispatch.infra.DispatcherTypeRegistryAdapter
import dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.sql.DataSource
import kotlinx.serialization.json.JsonElement as KtJsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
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
 * R15-3 节点分派编译 IT（真 PG——V7 迁移真身建表）：版本推进语义（同 spec 重发复用版本号 / 改 spec
 * max+1 新版本行）/ MANDATORY 同事务语义（调用方事务回滚零行落库——实现零自提交实证）/ 校验聚合失败
 * 零行 / enabled 词表生命周期落点 / 注册查询端口归一形与启停过滤。
 */
@SpringBootTest(classes = [DispatchCompileIT.Cfg::class])
class DispatchCompileIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        init {
            pg.start()
        }
    }

    @Autowired
    lateinit var compilePort: DispatchRuleCompilePortImpl

    @Autowired
    lateinit var repo: DispatchRuleRepository

    @Autowired
    lateinit var ruleService: DispatchRuleService

    @Autowired
    lateinit var stateRepository: DispatcherStateRepository

    @Autowired
    lateinit var registrar: DispatchRegistrar

    @Autowired
    lateinit var transactions: DispatchTransactions

    @Autowired
    lateinit var txManager: PlatformTransactionManager

    private fun inTx(block: () -> Unit) {
        TransactionTemplate(txManager).execute { block() }
    }

    private inline fun <T> inTxResult(crossinline block: () -> T): T = checkNotNull(TransactionTemplate(txManager).execute { block() })

    private fun rowsOf(
        formKey: String,
        nodeKey: String,
    ) = transactions.readOnly { repo.listVersions(DispatchRuleCompilePortImpl.ruleKeyOf(formKey, nodeKey)) }

    @AfterEach
    fun restoreDispatcherStates() {
        transactions.shortTx {
            stateRepository.listAll().forEach { stateRepository.upsert(it.typeKey, true, "it", OffsetDateTime.now(ZoneOffset.UTC)) }
        }
        registrar.refresh()
    }

    // ---------------------------------------------------------------- 版本推进

    @Test
    fun `同 spec 重发复用当前版本号真库一行`() {
        val specs = { listOf(nodeSpec("task_reuse", dsl())) }
        val first = inTxResult { compilePort.compileForRelease("form-reuse", specs()) }
        val second = inTxResult { compilePort.compileForRelease("form-reuse", specs()) }
        assertEquals(1, first[0].ruleVersion)
        assertEquals(1, second[0].ruleVersion)
        val rows = rowsOf("form-reuse", "task_reuse")
        assertEquals(1, rows.size)
        assertEquals(1, rows[0].version)
        assertEquals("system", rows[0].createBy)
        assertEquals("流程表单 form-reuse / 复用节点", rows[0].name)
    }

    @Test
    fun `改 spec 推进 max 加一新版本行真库两行`() {
        inTx { compilePort.compileForRelease("form-bump", listOf(nodeSpec("task_bump", dsl(orgKey = "dept_a")))) }
        val second = inTxResult { compilePort.compileForRelease("form-bump", listOf(nodeSpec("task_bump", dsl(orgKey = "dept_b")))) }
        assertEquals(2, second[0].ruleVersion)
        val rows = rowsOf("form-bump", "task_bump")
        assertEquals(2, rows.size)
        assertEquals(setOf(1, 2), rows.map { it.version }.toSet())
    }

    @Test
    fun `版本唯一解析 latest 每键最新与钉版精确命中不串版本`() {
        inTx { compilePort.compileForRelease("form-pin", listOf(nodeSpec("task_pin", dsl(orgKey = "dept_a")))) }
        val second = inTxResult { compilePort.compileForRelease("form-pin", listOf(nodeSpec("task_pin", dsl(orgKey = "dept_b")))) }
        assertEquals(2, second[0].ruleVersion)
        val key = DispatchRuleCompilePortImpl.ruleKeyOf("form-pin", "task_pin")
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        // 版本唯一：latest 每 key 只回最大 version——历史 v1 不堆叠进解析集
        val latest = transactions.readOnly { repo.findLatestPerKey(listOf(key), now) }
        assertEquals(listOf(2), latest.map { it.version })
        // 钉版精确命中历史版本（v1 仍 PUBLISHED 未退役）
        val pinnedV1 = transactions.readOnly { repo.findPinned(mapOf(key to 1), now) }
        assertEquals(listOf(1), pinnedV1.map { it.version })
        // 钉缺失 / 钉 DISABLED 版本号 = 该 key 空缺（不回落其它版本）
        assertTrue(transactions.readOnly { repo.findPinned(mapOf(key to 3), now) }.isEmpty())
        inTx { compilePort.compileForRelease("form-pin", listOf(nodeSpec("task_pin", dsl(enabled = false)))) }
        assertTrue(transactions.readOnly { repo.findPinned(mapOf(key to 3), now) }.isEmpty())
        val latestAfterDisabled = transactions.readOnly { repo.findLatestPerKey(listOf(key), now) }
        assertEquals(listOf(2), latestAfterDisabled.map { it.version }) // DISABLED v3 不顶替在窗 v2
    }

    @Test
    fun `enabled 停用插入 DISABLED 不参与解析与复用启用翻转 PUBLISHED`() {
        inTx { compilePort.compileForRelease("form-enabled", listOf(nodeSpec("task_on", dsl(enabled = false)))) }
        val key = DispatchRuleCompilePortImpl.ruleKeyOf("form-enabled", "task_on")
        assertTrue(transactions.readOnly { repo.findResolvable(listOf(key), OffsetDateTime.now(ZoneOffset.UTC)) }.isEmpty())
        val second = inTxResult { compilePort.compileForRelease("form-enabled", listOf(nodeSpec("task_on", dsl(enabled = true)))) }
        assertEquals(1, second[0].ruleVersion)
        val rows = rowsOf("form-enabled", "task_on")
        assertEquals(1, rows.size)
        assertEquals("PUBLISHED", rows[0].status.name)
        assertTrue(transactions.readOnly { repo.findResolvable(listOf(key), OffsetDateTime.now(ZoneOffset.UTC)) }.isNotEmpty())
    }

    // ---------------------------------------------------------------- MANDATORY 同事务语义

    @Test
    fun `调用方事务回滚零行落库 实现零自提交`() {
        TransactionTemplate(txManager).execute { status ->
            compilePort.compileForRelease("form-rb", listOf(nodeSpec("task_rb", dsl())))
            status.setRollbackOnly()
        }
        assertTrue(rowsOf("form-rb", "task_rb").isEmpty())
    }

    @Test
    fun `工单规则随调用端回滚且管理写面不可抢占键或修改已发布规则`() {
        val formKey = "form-wo-guard"
        val key = DispatchRuleCompilePortImpl.workOrderRuleKeyOf(formKey)
        val spec = dsl().copy(nodeKey = "workOrder")
        TransactionTemplate(txManager).execute { status ->
            compilePort.compileWorkOrderForRelease(formKey, spec)
            status.setRollbackOnly()
        }
        assertTrue(ruleService.listVersions(key).isEmpty())

        val payload = RuleDraftPayload("ordinary rule", emptyList(), emptyList(), null, null, null)
        assertReleaseOwned { ruleService.create(key, payload, "it") }
        inTx { compilePort.compileWorkOrderForRelease(formKey, spec) }
        val row = ruleService.listVersions(key).single()

        assertReleaseOwned { ruleService.update(row.id, payload, row.versionNo, "it") }
        assertReleaseOwned { ruleService.publish(row.id, row.versionNo, "it") }
        assertReleaseOwned { ruleService.disable(row.id, row.versionNo, "it") }
        assertReleaseOwned { ruleService.enable(row.id, row.versionNo, "it") }
        assertReleaseOwned { ruleService.delete(row.id, row.versionNo, "it") }
        assertReleaseOwned { ruleService.copy(row.id, "$key-other", "it") }
        assertEquals(row.versionNo, ruleService.get(row.id).versionNo)
        assertEquals("ordinary-work-order-copy", ruleService.copy(row.id, "ordinary-work-order-copy", "it").ruleKey)
    }

    private fun assertReleaseOwned(operation: () -> Any?) {
        val ex = assertThrows<KortexException> { operation() }
        assertEquals(DispatchErrorCodes.DISPATCH_RULE_SOURCE_FIELD_LOCKED, ex.errorCode)
    }

    @Test
    fun `校验聚合失败零行落库`() {
        val good = nodeSpec("task_ok", dsl())
        val bad = NodeDispatchSpec(nodeKey = "task_bad", nodeName = null, specJson = "{not-json")
        // 唯一抛出臂（本 IT 本机不可跑，按生产源码钉码）：parseDsl 解析失败 → 记 issue
        // （DispatchRuleCompilePortImpl.kt:133-135）→ rejectIssues 单点抛 42253（同文件 :92-98），
        // 校验段先于任何仓写，故 42253 是该路径唯一可达码
        val ex =
            assertThrows<KortexException> {
                inTx { compilePort.compileForRelease("form-fail", listOf(good, bad)) }
            }
        assertEquals(DispatchErrorCodes.DISPATCH_RULE_CONDITION_INVALID, ex.errorCode)
        assertTrue(rowsOf("form-fail", "task_ok").isEmpty())
    }

    @Test
    fun `脚本编译失败真求值面聚合抛出`() {
        val broken = buildJsonObject { put("script", "function broken( return 1;") }
        val ex =
            assertThrows<KortexException> {
                inTx { compilePort.compileForRelease("form-script", listOf(nodeSpec("task_script", dsl(condition = broken)))) }
            }
        assertTrue(ex.message!!.contains("编译失败"))
        assertTrue(rowsOf("form-script", "task_script").isEmpty())
    }

    // ---------------------------------------------------------------- 注册查询端口

    @Test
    fun `分派器类型注册查询归一形集合并随启停过滤`() {
        val adapter = DispatcherTypeRegistryAdapter(registrar)
        assertEquals(setOf("org", "role"), adapter.registered())
        transactions.shortTx { stateRepository.upsert("ROLE", false, "it", OffsetDateTime.now(ZoneOffset.UTC)) }
        registrar.refresh()
        assertEquals(setOf("org"), adapter.registered())
        transactions.shortTx { stateRepository.upsert("ROLE", true, "it", OffsetDateTime.now(ZoneOffset.UTC)) }
        registrar.refresh()
        assertEquals(setOf("org", "role"), adapter.registered())
    }

    // ---------------------------------------------------------------- fixture

    private fun dsl(
        orgKey: String = "dept_ops",
        enabled: Boolean = true,
        condition: KtJsonElement? = null,
    ): DispatchDslSpec =
        DispatchDslSpec(
            nodeKey = "",
            steps = listOf(DispatchDslStep(dispatcher = "ORG", config = buildJsonObject { put("orgKey", orgKey) })),
            multiPersonStrategy = "RR",
            fallbackChain = listOf("REGION", "SUPERIOR"),
            condition = condition,
            enabled = enabled,
        )

    private fun nodeSpec(
        nodeKey: String,
        dsl: DispatchDslSpec,
        nodeName: String? = "复用节点",
    ): NodeDispatchSpec =
        NodeDispatchSpec(
            nodeKey = nodeKey,
            nodeName = nodeName,
            specJson = KJson.default.encodeToString(DispatchDslSpec.serializer(), dsl.copy(nodeKey = nodeKey)),
        )

    /** 测试替身分派器（注册查询面——typeKey 非归一形入注册表证归一） */
    private class FakeTypeDispatcher(
        override val typeKey: String,
    ) : AtomicDispatcher {
        override val supportedRoles: Set<DispatchRole> = emptySet()
        override val inputSchema: List<VarDecl> = emptyList()
        override val configSchema: JsonObject = buildJsonObject { }

        override fun resolve(
            ctx: DispatchStepContext,
            config: JsonObject?,
            candidates: List<ScoredTarget>,
            op: StepOp,
        ): List<ScoredTarget> = emptyList()
    }

    /** 建表 = V7 迁移真身（DispatchDomainIT 同款口径） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val sql =
                SchemaBoot::class.java.classLoader
                    .getResource("V7__dispatch.sql")!!
                    .readText()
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
                statements.forEach { stmt ->
                    conn.createStatement().use { it.execute(stmt) }
                }
            }
        }
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        DispatchRuleRepository::class,
        DispatchRuleService::class,
        RegionListRepository::class,
        DispatcherStateRepository::class,
        DispatchTransactions::class,
        DispatchRegistrar::class,
        ScriptExpressionEvaluator::class,
        BoundScriptEvaluator::class,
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
        fun scriptRegistry(spi: SpiRegistry): ScriptFunctionRegistry = ScriptFunctionRegistry(spi, emptyList())

        @Bean
        fun orgDispatcher(): AtomicDispatcher = FakeTypeDispatcher("org")

        @Bean
        fun roleDispatcher(): AtomicDispatcher = FakeTypeDispatcher("ROLE")

        @Bean
        fun compilePort(
            repo: DispatchRuleRepository,
            evaluator: ScriptExpressionEvaluator,
        ): DispatchRuleCompilePortImpl = DispatchRuleCompilePortImpl(repo, evaluator)

        @Bean
        fun schemaBoot(ds: DataSource) = SchemaBoot(ds).apply { createAll() }
    }
}
