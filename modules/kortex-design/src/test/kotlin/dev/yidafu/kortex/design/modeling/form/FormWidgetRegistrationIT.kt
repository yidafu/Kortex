package dev.yidafu.kortex.design.modeling.form

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.design.modeling.form.core.widget.RegisterWidgetCommand
import dev.yidafu.kortex.design.modeling.form.core.widget.UpdateWidgetCommand
import dev.yidafu.kortex.design.modeling.form.core.widget.WidgetRegistrationService
import dev.yidafu.kortex.design.modeling.form.core.widget.WidgetRegistryService
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormWidgetRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldTable
import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetTable
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import dev.yidafu.kortex.design.modeling.form.infra.seed.DesignWidgetSeeder
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.jdbc.insert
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
 * D20 组件注册表写面全链 IT（Testcontainers 真 PG；C1 验证面）：
 * 注册矩阵（CUSTOM 同入口 / BUILTIN 同键拒 / dataType 封闭集 42238 / 默认作用域 42239 / schema 形态 42240）
 * → 更新三来源可改性（40920 逐臂 / BUILTIN 元数据放行 / PLUGIN 仅 sort_no / CAS 40902）
 * → 默认声明作用域重跑（改 dictStructure 强制 42239）→ 启停矩阵（DefaultDisableSpec 40921 /
 * 聚合面 ENABLED 过滤 = renderPackage 数据源写后即生效）→ 23505 竞态分流真闸
 * （空串作用域与 NULL 同桶——应用预检不可见，真库 uk_form_widget_default_* 23505 → 42239）。
 * 建表 = 执行 V2 迁移 SQL 真身（与生产 MigrationRunner 同文件）。
 */

@SpringBootTest(classes = [FormWidgetRegistrationIT.Cfg::class])
class FormWidgetRegistrationIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        @JvmStatic
        @BeforeAll
        fun startContainer() {
            pg.start()
        }
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        WidgetRegistrationService::class,
        WidgetRegistryService::class,
        DesignWidgetSeeder::class,
        FormWidgetRepository::class,
        FormFieldRepository::class,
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

    /** 建表 = 执行 V2 迁移 SQL 真身（kx_form_widget / kx_form_field 同文件；V2 无跨迁移外键可独立执行） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val sql =
                SchemaBoot::class.java.classLoader
                    .getResource("V2__design_modeling_form.sql")!!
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
                conn.createStatement().use { stmt -> statements.forEach { stmt.execute(it) } }
            }
        }
    }

    @Autowired lateinit var registration: WidgetRegistrationService

    @Autowired lateinit var registry: WidgetRegistryService

    @Autowired lateinit var repo: FormWidgetRepository

    @Autowired lateinit var seeder: DesignWidgetSeeder

    @Autowired lateinit var txTemplate: TransactionTemplate

    private fun <T> tx(block: () -> T): T? = txTemplate.execute { block() }

    private val now: OffsetDateTime get() = OffsetDateTime.now(ZoneOffset.UTC)

    @BeforeEach
    fun actor() {
        ActorContext.set(ActorSnapshot(username = "it-actor"))
    }

    @AfterEach
    fun clearActor() {
        ActorContext.clear()
    }

    private fun assertFormError(
        code: Int,
        block: () -> Unit,
    ): KortexException {
        val ex = assertFailsWith<KortexException> { block() }
        assertEquals(code, ex.errorCode.code)
        return ex
    }

    private fun registerCmd(
        widgetKey: String,
        name: String = "组件-$widgetKey",
        dataTypes: List<String> = listOf("string"),
        defaultFor: List<String>? = null,
        dictStructure: String? = null,
        configSchema: JsonElement? = null,
    ): RegisterWidgetCommand =
        RegisterWidgetCommand(
            widgetKey,
            name,
            "注册面描述",
            "◈",
            "自定义",
            0,
            dataTypes,
            defaultFor,
            dictStructure,
            configSchema,
            "custom-renderer",
        )

    private fun updateCmd(
        version: Long,
        name: String? = null,
        description: String? = null,
        icon: String? = null,
        category: String? = null,
        sortNo: Int? = null,
        dataTypes: List<String>? = null,
        defaultFor: List<String>? = null,
        dictStructure: String? = null,
        configSchema: JsonElement? = null,
        renderer: String? = null,
    ): UpdateWidgetCommand =
        UpdateWidgetCommand(
            name,
            description,
            icon,
            category,
            sortNo,
            dataTypes,
            defaultFor,
            dictStructure,
            configSchema,
            renderer,
            version,
        )

    /** 直插 PLUGIN 行（PLUGIN 来源行不走注册入口——描述符装配属 P2.5 后续；此处造行供策略矩阵） */
    private fun insertPluginRow(widgetKey: String) {
        tx {
            FormWidgetTable.insert {
                it[FormWidgetTable.widgetKey] = widgetKey
                it[FormWidgetTable.name] = "直插-$widgetKey"
                it[FormWidgetTable.sortNo] = 99
                it[FormWidgetTable.dataTypes] = listOf("string")
                it[FormWidgetTable.assetSource] = WidgetSource.PLUGIN.name
                it[FormWidgetTable.pluginId] = "it-plugin"
                it[status] = WidgetStatus.ENABLED.name
                it.stampCreated(FormWidgetTable, "it", now)
            }
        }
    }

    private fun fieldRow(
        formKey: String,
        fieldKey: String,
        widget: String,
    ) {
        tx {
            FormFieldTable.insert {
                it[FormFieldTable.formKey] = formKey
                it[FormFieldTable.fieldKey] = fieldKey
                it[FormFieldTable.label] = fieldKey
                it[FormFieldTable.dataType] = "string"
                it[FormFieldTable.widget] = widget
                it.stampCreated(FormFieldTable, "it", now)
            }
        }
    }

    @Test
    fun `注册矩阵——CUSTOM 同入口与封闭集与默认作用域`() {
        seeder.ensureSeeded() // 幂等再走一轮（ApplicationReadyEvent 已插首轮）

        // happy：CUSTOM 注册（source 服务端固定 CUSTOM；status ENABLED；versionNo 0 起）
        val row = registration.register(registerCmd("it-w-a"))
        assertEquals(WidgetSource.CUSTOM, row.source)
        assertEquals(WidgetStatus.ENABLED, row.status)
        assertEquals(0, row.versionNo)
        assertEquals("custom-renderer", row.renderer)

        // BUILTIN 同键注册拒 + 重复键拒（预检含全部来源行）
        assertFormError(42201) { registration.register(registerCmd("input")) }
        assertFormError(42201) { registration.register(registerCmd("it-w-a")) }

        // dataType 封闭集（42238）：空集 + 越集
        assertFormError(42238) { registration.register(registerCmd("it-w-empty", dataTypes = emptyList())) }
        val ghost = assertFormError(42238) { registration.register(registerCmd("it-w-ghost", dataTypes = listOf("ghost"))) }
        assertTrue(
            ghost.issues
                .orEmpty()
                .first()
                .message
                .contains("ghost"),
        )

        // 默认作用域（42239）：声明 ∉ 兼容集 / 同作用域冲突（input 持 NULL 作用域 string 默认）
        assertFormError(42239) { registration.register(registerCmd("it-w-mis", dataTypes = listOf("string"), defaultFor = listOf("enum"))) }
        val conflict =
            assertFormError(42239) {
                registration.register(registerCmd("it-w-scope", dataTypes = listOf("string"), defaultFor = listOf("string")))
            }
        assertTrue(
            conflict.issues
                .orEmpty()
                .first()
                .message
                .contains("input"),
        )

        // 不同作用域放行（FLAT ≠ NULL 桶）+ configSchema 形态（42240）
        registration.register(registerCmd("it-w-flat", dataTypes = listOf("string"), defaultFor = listOf("string"), dictStructure = "FLAT"))
        assertFormError(42240) { registration.register(registerCmd("it-w-schema", configSchema = JsonPrimitive(1))) }
        registration.register(
            registerCmd("it-w-schema-ok", configSchema = buildJsonObject { put("type", "object") }),
        )

        // 种子保护：CUSTOM 行不动（BUILTIN 结构列刷新不触碰注册行）
        seeder.ensureSeeded()
        assertEquals("组件-it-w-a", tx { repo.findByKey("it-w-a") }!!.name)

        // 注册即生效：聚合面（renderPackage 数据源 = ENABLED 全量）含新注册行
        val enabledKeys = registry.list(1, 200, null, WidgetStatus.ENABLED, null, null).first.map { it.widgetKey }
        assertTrue("it-w-a" in enabledKeys)
    }

    @Test
    fun `更新矩阵——三来源可改性与 CAS`() {
        insertPluginRow("it-w-plug")

        // BUILTIN：结构列越界 40920；元数据与 sort_no 可改（CAS 落 1）
        val builtin = assertFormError(40920) { registration.update("input", updateCmd(0, dataTypes = listOf("string"))) }
        assertTrue(builtin.message!!.contains("dataTypes"))
        val renamed = registration.update("input", updateCmd(0, name = "单行文本·改", sortNo = 77))
        assertEquals("单行文本·改", renamed.name)
        assertEquals(77, renamed.sortNo)
        assertEquals(1, renamed.versionNo)

        // PLUGIN：元数据全锁 40920；仅 sort_no 放行
        val pluginLocked = assertFormError(40920) { registration.update("it-w-plug", updateCmd(0, name = "改名")) }
        assertTrue(pluginLocked.message!!.contains("PLUGIN"))
        assertEquals(9, registration.update("it-w-plug", updateCmd(0, sortNo = 9)).sortNo)

        // CUSTOM：全量可改（结构列 + 元数据 + renderer + configSchema 对象形态放行）
        registration.register(registerCmd("it-w-cus", dataTypes = listOf("string")))
        val updated =
            registration.update(
                "it-w-cus",
                updateCmd(
                    0,
                    name = "改名",
                    dataTypes =
                        listOf(
                            "string",
                            "text",
                        ),
                    renderer = "re-1",
                    icon = "✦",
                    configSchema =
                        buildJsonObject {
                            put("type", "object")
                        },
                ),
            )
        assertEquals("改名", updated.name)
        assertEquals(listOf("string", "text"), updated.dataTypes)
        assertEquals(1, updated.versionNo)

        // CUSTOM 越封闭集（42238）/ schema 形态（42240）/ 缺失（40427）/ 旧版本 CAS（40902）
        assertFormError(42238) { registration.update("it-w-cus", updateCmd(1, dataTypes = listOf("ghost"))) }
        assertFormError(42240) { registration.update("it-w-cus", updateCmd(1, configSchema = JsonPrimitive("x"))) }
        assertFormError(40427) { registration.update("it-w-missing", updateCmd(0, name = "x")) }
        assertFormError(40902) { registration.update("it-w-cus", updateCmd(0, name = "陈旧版本")) }
    }

    @Test
    fun `更新默认声明——作用域重跑与清空`() {
        // text×FLAT 作用域避开种子默认（textarea 持 text×NULL）与本 IT 其他用例行
        registration.register(
            RegisterWidgetCommand("it-w-d1", "默认重跑", null, null, null, 0, listOf("text"), listOf("text"), "FLAT", null, null),
        )
        // 自持放行（同作用域自排除）
        assertEquals(1, registration.update("it-w-d1", updateCmd(0, defaultFor = listOf("text"))).versionNo)
        // 改 dictStructure 强制重跑：FLAT→TREE 撞占位行（42239）
        registration.register(
            RegisterWidgetCommand("it-w-tree", "树占位", null, null, null, 0, listOf("text"), listOf("text"), "TREE", null, null),
        )
        val reconflict = assertFormError(42239) { registration.update("it-w-d1", updateCmd(1, dictStructure = "TREE")) }
        assertTrue(
            reconflict.issues
                .orEmpty()
                .first()
                .message
                .contains("it-w-tree"),
        )
        // 同作用域重跑放行（显式 dictStructure = FLAT——重跑触发但无冲突）
        registration.update("it-w-d1", updateCmd(1, dictStructure = "FLAT"))
        // 清空默认声明（空集落 NULL）
        val cleared = registration.update("it-w-d1", updateCmd(2, defaultFor = emptyList()))
        assertNull(cleared.defaultFor)
        // 无默认声明行改 dictStructure 不触发重跑（else 臂）
        registration.update("it-w-d1", updateCmd(3, dictStructure = "TREE"))
        assertEquals("TREE", tx { repo.findByKey("it-w-d1") }!!.dictStructure)

        // jsonb 空数组现态行（default_for = '[]' 非 null 空集）——改 dictStructure 同走 else 臂
        tx {
            FormWidgetTable.insert {
                it[FormWidgetTable.widgetKey] = "it-w-emptyarr"
                it[FormWidgetTable.name] = "空数组默认"
                it[FormWidgetTable.sortNo] = 0
                it[FormWidgetTable.dataTypes] = listOf("text")
                it[FormWidgetTable.defaultFor] = emptyList()
                it[FormWidgetTable.assetSource] = WidgetSource.CUSTOM.name
                it[status] = WidgetStatus.ENABLED.name
                it.stampCreated(FormWidgetTable, "it", now)
            }
        }
        registration.update("it-w-emptyarr", updateCmd(0, dictStructure = "TREE"))
        assertEquals("TREE", tx { repo.findByKey("it-w-emptyarr") }!!.dictStructure)
    }

    @Test
    fun `启停矩阵——40921 与聚合面 ENABLED 过滤`() {
        registration.register(registerCmd("it-w-tog", dataTypes = listOf("string")))

        // 默认组件停用拒（40921——BUILTIN input 持 string 默认；BUILTIN 可启停但默认位除外）
        val denied = assertFormError(40921) { registration.changeStatus("input", WidgetStatus.DISABLED, 0) }
        assertTrue(
            denied.issues
                .orEmpty()
                .first()
                .message
                .contains("string"),
        )
        assertFormError(40427) { registration.changeStatus("it-w-missing", WidgetStatus.DISABLED, 0) }
        assertFormError(40902) { registration.changeStatus("it-w-tog", WidgetStatus.DISABLED, 9) }

        // 无默认 CUSTOM 可停用：聚合面（renderPackage 数据源）随即隐去——写操作落库即生效
        registration.changeStatus("it-w-tog", WidgetStatus.DISABLED, 0)
        assertEquals(WidgetStatus.DISABLED, tx { repo.findByKey("it-w-tog") }!!.status)
        assertNull(registry.findEnabled("it-w-tog"))
        val enabledKeys = registry.list(1, 200, null, WidgetStatus.ENABLED, null, null).first.map { it.widgetKey }
        assertTrue("it-w-tog" !in enabledKeys)

        // 启用回环
        registration.changeStatus("it-w-tog", WidgetStatus.ENABLED, 1)
        assertEquals(WidgetStatus.ENABLED, tx { repo.findByKey("it-w-tog") }!!.status)
    }

    @Test
    fun `引用反查与详情投影`() {
        registration.register(registerCmd("it-w-ref", dataTypes = listOf("string")))
        fieldRow("it-ref-form", "f1", "it-w-ref")
        fieldRow("it-ref-form", "f2", "it-w-ref")
        val (row, references) = registry.detail("it-w-ref")
        assertEquals("it-w-ref", row.widgetKey)
        assertEquals(2, references.size)
        assertTrue(references.contains("it-ref-form" to "f1"))
    }

    @Test
    fun `23505 竞态分流——空串作用域与 NULL 同桶真闸`() {
        // 应用预检按严格相等比对 dictStructure（'' ≠ NULL），DB 部分唯一索引按 coalesce(dict_structure,'')
        // 同桶——预检不可见的窗口由真库 uk_form_widget_default_string 23505 收口 → 分流 42239
        // （种子 input 持 string×NULL 默认，即占位冲突行；'' 注入等效并发插入竞态）
        assertFormError(42239) {
            registration.register(
                registerCmd("it-w-blankish", dataTypes = listOf("string"), defaultFor = listOf("string"), dictStructure = ""),
            )
        }
        assertNull(tx { repo.findByKey("it-w-blankish") }, "竞态败方零写入（事务整体回滚）")

        // 更新路径：预检放行 → CAS 更新撞同索引 → 42239
        registration.register(registerCmd("it-w-upd", dataTypes = listOf("string")))
        assertFormError(42239) {
            registration.update("it-w-upd", updateCmd(0, defaultFor = listOf("string"), dictStructure = ""))
        }
        assertNull(tx { repo.findByKey("it-w-upd") }!!.defaultFor, "更新败方回滚后 default_for 保持 NULL")
    }
}
