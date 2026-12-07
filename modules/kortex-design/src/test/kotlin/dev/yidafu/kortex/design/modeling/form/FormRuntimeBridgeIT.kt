package dev.yidafu.kortex.design.modeling.form

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.modeling.form.core.snapshot.BindingEntry
import dev.yidafu.kortex.design.modeling.form.core.snapshot.FormSnapshot
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotAssembler
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import dev.yidafu.kortex.design.modeling.form.domain.repository.FieldBindingRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefTable
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.modeling.form.infra.bridge.FormSnapshotApiBridge
import dev.yidafu.kortex.design.modeling.form.infra.bridge.WoTypeApiBridge
import dev.yidafu.kortex.design.wotype.core.WoTypeQueryService
import dev.yidafu.kortex.design.wotype.domain.repository.WoTypeRepository
import dev.yidafu.kortex.runtime.api.DocumentRelApi
import dev.yidafu.kortex.runtime.api.DocumentRelRef
import dev.yidafu.kortex.runtime.api.GateBindingView
import dev.yidafu.kortex.runtime.api.PublishConfigView
import dev.yidafu.kortex.runtime.api.WoTypeApi
import java.time.OffsetDateTime
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.BeforeAll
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
 * runtime.api 端口桥接适配器 IT（切片 C9——任务 4 适配器直测；真 PG 执行 V1+V2+V5 迁移真身）：
 * WoTypeApiBridge 前缀读面（绑定/无前缀/未绑/缺席四臂）+ FormSnapshotApiBridge
 * （publishedSnapshot 发布/未发布两臂 + snapshotOf rel 钉版 + snapshotForTable 表名反查 + snapshotsOf
 * 批量富化）。rel 链接 = fake 注入（真身 = runtime DocumentRelAdapter，app 装配层汇入）。
 */
@SpringBootTest(classes = [FormRuntimeBridgeIT.Cfg::class])
class FormRuntimeBridgeIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        @JvmStatic
        @BeforeAll
        fun startContainer() {
            pg.start()
        }
    }

    /** rel 链接 fake（按预设返回；记录透传入参） */
    class FakeRelApi : DocumentRelApi {
        var rels: Map<String, DocumentRelRef> = emptyMap()

        override fun relOf(businessKey: String): DocumentRelRef? = rels[businessKey]
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        WoTypeQueryService::class,
        WoTypeApiBridge::class,
        FormSnapshotApiBridge::class,
        FormDefRepository::class,
        FormVersionRepository::class,
        FieldBindingRepository::class,
        WoTypeRepository::class,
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
        fun relApi(): FakeRelApi = FakeRelApi()

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = 执行 V1+V2+V5 迁移 SQL 真身（kx_form_field_binding 在 V1——FormModelingIT 同款口径） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val sql =
                listOf(
                    "V1__design_modeling_table.sql",
                    "V2__design_modeling_form.sql",
                    "V4__runtime_work_order.sql",
                    "V5__design_dict_wotype.sql",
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
    private lateinit var woTypeApi: WoTypeApi

    @Autowired
    private lateinit var snapshotApi: FormSnapshotApiBridge

    @Autowired
    private lateinit var defRepo: FormDefRepository

    @Autowired
    private lateinit var versionRepo: FormVersionRepository

    @Autowired
    private lateinit var bindingRepo: FieldBindingRepository

    @Autowired
    private lateinit var woTypeRepo: WoTypeRepository

    @Autowired
    private lateinit var relApi: FakeRelApi

    @Autowired
    private lateinit var txManager: org.springframework.transaction.PlatformTransactionManager

    private val now: OffsetDateTime = OffsetDateTime.now()

    private fun <T : Any> inTx(block: () -> T): T = TransactionTemplate(txManager).execute { block() }

    /** 种子：类型链 010 → 010200 → 010203（祖先启用 + 三级前缀）+ 无前缀类型 010206（插入缺省启用） */
    private fun seedWoTypes() {
        // R10 单值绑定（kx_form_def.wo_type_code UQ）= 每表单绑一专属三级类型；祖先链 010000/010200 启用
        inTx {
            woTypeRepo.insert(WoTypeRepository.WoTypeInsert("010000", "一类", 1, "", 0, null, "t", now))
            woTypeRepo.insert(WoTypeRepository.WoTypeInsert("010200", "二类", 2, "010000", 0, "AB", "t", now))
            val typeSeeds =
                listOf("010203" to "IT1", "010204" to "IT2", "010205" to "IT3", "010207" to "IT4", "010208" to "IT5", "010209" to "IT6")
            for ((code, prefix) in typeSeeds) {
                woTypeRepo.insert(WoTypeRepository.WoTypeInsert(code, "类-$code", 3, "010200", 0, prefix, "t", now))
            }
            woTypeRepo.insert(WoTypeRepository.WoTypeInsert("010206", "无前缀类", 3, "010200", 1, null, "t", now))
        }
    }

    /** 种子表单 + 发布版快照（publishConfig 直写——编辑器写面随元数据管理批，桥接消费先行） */
    private fun seedForm(
        formKey: String,
        woTypeCode: String?,
        publishConfig: PublishConfigView,
        legacy: Boolean = false,
    ) {
        inTx { defRepo.insert(formKey, "表单-$formKey", null, null, woTypeCode, "t", now) }
        val snapshot =
            FormSnapshot(
                formKey = formKey,
                version = 1,
                woTypeCode = woTypeCode,
                bizPrefix = "ITSP",
                // R15-6 §10.3：块目录 + 字段块归属随快照冻结（桥投影回填面）
                fields = listOf(SnapshotField("note", "备注", "string", "input", groupName = "basic")),
                blocks = listOf(SnapshotBlock("basic", "基本信息", 1)),
                bindings = listOf(BindingEntry("note", "biz_$formKey", "note")),
                tableVersions = mapOf("biz_$formKey" to 3),
            )
        inTx {
            versionRepo.insert(
                formKey,
                1,
                SnapshotAssembler.serialize(snapshot, emptyList(), emptyList(), publishConfig.takeUnless { legacy }),
                emptyList(),
                emptyList(),
                "t",
                now,
            )
            FormDefTable.update({ (FormDefTable.formKey eq formKey) and (FormDefTable.deleted eq false) }) {
                it[FormDefTable.status] = FormStatus.PUBLISHED.name
                it[FormDefTable.currentVersion] = 1
                it[FormDefTable.publishConfig] = publishConfig
            }
            bindingRepo.insert(formKey, "note", "biz_$formKey", "note", "t", now)
        }
    }

    @Test
    fun `WoTypeApi 前缀读面——绑定可发前缀、无前缀、未绑类型、表单缺席四臂`() {
        seedWoTypes()
        seedForm("wf-bound", "010203", PublishConfigView())
        seedForm("wf-noprefix", "010206", PublishConfigView())
        seedForm("wf-unbound", null, PublishConfigView())

        assertEquals("IT1", woTypeApi.getPrefixByForm("wf-bound"))
        assertNull(woTypeApi.getPrefixByForm("wf-noprefix"))
        assertNull(woTypeApi.getPrefixByForm("wf-unbound"))
        assertNull(woTypeApi.getPrefixByForm("ghost-form"))
    }

    @Test
    fun `publishedSnapshot 两臂——发布快照全成员映射与未发布 42241`() {
        seedForm("wf-pub", "010204", PublishConfigView(slaKey = "p-sla", dataWriteKey = "kx.demo-write"))
        val snapshot = snapshotApi.publishedSnapshot("wf-pub")
        assertEquals("wf-pub", snapshot.formKey)
        assertEquals(1, snapshot.version)
        assertEquals("010204", snapshot.woTypeCode)
        assertEquals("ITSP", snapshot.bizPrefix)
        assertEquals(1, snapshot.fields.size)
        assertEquals("note", snapshot.fields.single().fieldKey)
        assertEquals("basic", snapshot.fields.single().groupName, "字段块归属随快照投影")
        assertEquals(listOf("basic"), snapshot.blocks.map { it.blockKey }, "块目录随快照投影")
        assertEquals(1, snapshot.bindings.size)
        assertEquals("biz_wf-pub", snapshot.bindings.single().tableName)
        assertEquals(mapOf("biz_wf-pub" to 3), snapshot.tableVersions)
        assertEquals("p-sla", snapshot.publishConfig.slaKey)

        // 未发布表单（纯草稿）→ 42241（requirePublished 预留位——runtime 发起前置拒绝面）
        inTx { defRepo.insert("wf-draft", "草稿", null, null, null, "t", now) }
        val denied =
            org.junit.jupiter.api
                .assertThrows<KortexException> { snapshotApi.publishedSnapshot("wf-draft") }
        assertEquals(42241, denied.errorCode.code)
    }

    @Test
    fun `snapshotOf 钉版反查——rel 链接锚定与单据缺席 40490`() {
        seedForm("wf-rel", "010205", PublishConfigView())
        relApi.rels = mapOf("BK-1" to DocumentRelRef("wf-rel", 1), "BK-GONE" to DocumentRelRef("wf-rel", 9))
        val snap = snapshotApi.snapshotOf("BK-1")
        assertEquals("wf-rel", snap.formKey)
        assertEquals(1, snap.version)

        // 版本行缺席（rel 指向不存在版本）→ 40426
        val missingVersion =
            org.junit.jupiter.api
                .assertThrows<KortexException> { snapshotApi.snapshotOf("BK-GONE") }
        assertEquals(40426, missingVersion.errorCode.code)

        // 单据缺席（rel 反查 null）→ 40490
        val gone =
            org.junit.jupiter.api
                .assertThrows<KortexException> { snapshotApi.snapshotOf("BK-MISSING") }
        assertEquals(40490, gone.errorCode.code)
    }

    @Test
    fun `历史快照没有可信发布配置时仍可查结构但禁止写入与发起`() {
        val liveConfig = PublishConfigView(approvalKey = "not-necessarily-historical")
        seedForm("wf-legacy", null, liveConfig, legacy = true)
        relApi.rels = mapOf("BK-LEGACY" to DocumentRelRef("wf-legacy", 1))
        val read = snapshotApi.snapshotOf("BK-LEGACY")
        assertEquals("note", read.fields.single().fieldKey)
        assertNull(read.publishConfig.approvalKey, "读面不可回退到定义头配置")
        assertEquals(40426, assertFailsWith<KortexException> { snapshotApi.snapshotForWrite("BK-LEGACY") }.errorCode.code)
        assertEquals(40426, assertFailsWith<KortexException> { snapshotApi.publishedSnapshot("wf-legacy") }.errorCode.code)
    }

    @Test
    fun `同表单的多个发布版本各自读取原审批策略`() {
        val oldConfig = PublishConfigView(approvalGates = listOf(GateBindingView("COMPLETION", "close-review")))
        val emptyConfig = PublishConfigView()
        seedForm("wf-history", null, oldConfig)
        inTx {
            val v1 = assertNotNull(versionRepo.findByVersion("wf-history", 1))
            val structure = KJson.default.decodeFromJsonElement(FormSnapshot.serializer(), SnapshotAssembler.parse(v1.snapshot).json)
            versionRepo.insert(
                "wf-history",
                2,
                SnapshotAssembler.serialize(structure.copy(version = 2), emptyList(), emptyList(), emptyConfig),
                emptyList(),
                emptyList(),
                "t",
                now,
            )
            FormDefTable.update({ FormDefTable.formKey eq "wf-history" }) {
                it[FormDefTable.currentVersion] = 2
                it[FormDefTable.publishConfig] = emptyConfig
            }
        }
        relApi.rels = mapOf("W1" to DocumentRelRef("wf-history", 1), "W2" to DocumentRelRef("wf-history", 2))
        assertEquals(oldConfig, snapshotApi.snapshotForWrite("W1").publishConfig)
        assertEquals(emptyConfig, snapshotApi.snapshotForWrite("W2").publishConfig)
        val batch = snapshotApi.snapshotsOf(listOf("W1", "W2"))
        assertEquals(mapOf("W1" to oldConfig, "W2" to emptyConfig), batch.mapValues { it.value.publishConfig })
    }

    @Test
    fun `snapshotsOf 批量富化——同 formKey 去重装载与缺键不入 map`() {
        seedForm("wf-b1", "010207", PublishConfigView(slaKey = "sla-1"))
        seedForm("wf-b2", "010208", PublishConfigView(slaKey = "sla-2"))
        relApi.rels =
            mapOf(
                "B-1" to DocumentRelRef("wf-b1", 1),
                "B-2" to DocumentRelRef("wf-b2", 1),
                "B-3" to DocumentRelRef("wf-b1", 1), // 同 formKey 去重装载
                "B-GONE" to DocumentRelRef("wf-gone-form", 1), // def 缺席不入 map
            )
        val snaps = snapshotApi.snapshotsOf(listOf("B-1", "B-2", "B-3", "B-GONE"))
        assertEquals(3, snaps.size)
        assertEquals("sla-1", snaps.getValue("B-1").publishConfig.slaKey)
        assertEquals("sla-2", snaps.getValue("B-2").publishConfig.slaKey)
        assertEquals("sla-1", snaps.getValue("B-3").publishConfig.slaKey)
    }

    @Test
    fun `覆盖收口轮——防御臂直构与降级面（ghost 表单 · 版本 0 · 坏快照 · 软删 · rel 缺位）`() {
        // bound 类型缺 wotype 节点行：表单绑到不存在的类型码 → null（类型码不撞 R10 UQ——无行值域任意）
        seedForm("wf-ghost-type", "999999", PublishConfigView())
        assertNull(woTypeApi.getPrefixByForm("wf-ghost-type"))

        // publishedSnapshot ghost 表单 → 40425
        val noForm =
            org.junit.jupiter.api
                .assertThrows<KortexException> { snapshotApi.publishedSnapshot("ghost-form-key") }
        assertEquals(40425, noForm.errorCode.code)

        seedForm("wf-sweep", "010249", PublishConfigView())
        // rel 指向版本 0 → loadOrNull 短路 null → 40426
        relApi.rels = mapOf("S-0" to DocumentRelRef("wf-sweep", 0))
        val v0 =
            org.junit.jupiter.api
                .assertThrows<KortexException> { snapshotApi.snapshotOf("S-0") }
        assertEquals(40426, v0.errorCode.code)

        // 版本行在但快照 JSON 损坏 → 解析降级 null → 40426
        inTx {
            versionRepo.insert("wf-sweep", 2, buildJsonObject { put("corrupt", "payload") }, emptyList(), emptyList(), "t", now)
        }
        relApi.rels = mapOf("S-CORRUPT" to DocumentRelRef("wf-sweep", 2))
        val corrupt =
            org.junit.jupiter.api
                .assertThrows<KortexException> { snapshotApi.snapshotOf("S-CORRUPT") }
        assertEquals(40426, corrupt.errorCode.code)

        // 载荷可解析但结构不可解码（decode 降级臂）→ 40426
        inTx {
            versionRepo.insert(
                "wf-sweep",
                3,
                buildJsonObject { put("json", buildJsonObject { put("bogus", 1) }) },
                emptyList(),
                emptyList(),
                "t",
                now,
            )
        }
        relApi.rels = mapOf("S-UNDECODABLE" to DocumentRelRef("wf-sweep", 3))
        val undecodable =
            org.junit.jupiter.api
                .assertThrows<KortexException> { snapshotApi.snapshotOf("S-UNDECODABLE") }
        assertEquals(40426, undecodable.errorCode.code)

        // 软删表单：rel 批装路径 loadOrNull def 缺席臂 → 键不入 map
        relApi.rels =
            mapOf(
                "S-1" to DocumentRelRef("wf-sweep", 1),
                "S-DELETED" to DocumentRelRef("wf-sweep", 1),
            )
        inTx {
            FormDefTable.update({ FormDefTable.formKey eq "wf-sweep" }) { it[FormDefTable.deleted] = true }
        }
        val sweepAfterDelete = snapshotApi.snapshotsOf(listOf("S-1"))
        assertEquals(0, sweepAfterDelete.size)

        // 直构（rel 端口缺位）：snapshotOf 40490 / snapshotsOf 空映射
        val orphan = FormSnapshotApiBridge(defRepo, versionRepo, bindingRepo, null)
        val orphanGone =
            org.junit.jupiter.api
                .assertThrows<KortexException> { orphan.snapshotOf("S-1") }
        assertEquals(40490, orphanGone.errorCode.code)
        assertTrue(orphan.snapshotsOf(listOf("S-1")).isEmpty())
        relApi.rels = emptyMap()
        assertTrue(snapshotApi.snapshotsOf(listOf("S-1")).isEmpty())

        // rel 指向不存在表单 → 40425（snapshotOf def 缺席臂）
        relApi.rels = mapOf("S-NOFORM" to DocumentRelRef("wf-never-seeded", 1))
        val noFormRel =
            org.junit.jupiter.api
                .assertThrows<KortexException> { snapshotApi.snapshotOf("S-NOFORM") }
        assertEquals(40425, noFormRel.errorCode.code)

        // PUBLISHED 但 currentVersion == 0（第二判据臂）→ 42241
        inTx { defRepo.insert("wf-v0", "零版", null, null, "010248", "t", now) }
        inTx {
            FormDefTable.update({ FormDefTable.formKey eq "wf-v0" }) {
                it[FormDefTable.status] = FormStatus.PUBLISHED.name
                it[FormDefTable.currentVersion] = 0
            }
        }
        val v0Published =
            org.junit.jupiter.api
                .assertThrows<KortexException> { snapshotApi.publishedSnapshot("wf-v0") }
        assertEquals(42241, v0Published.errorCode.code)

        // PUBLISHED 但版本行缺席（currentVersion 指向空版本）→ 40426
        inTx { defRepo.insert("wf-norow", "缺行", null, null, "010247", "t", now) }
        inTx {
            FormDefTable.update({ FormDefTable.formKey eq "wf-norow" }) {
                it[FormDefTable.status] = FormStatus.PUBLISHED.name
                it[FormDefTable.currentVersion] = 3
            }
        }
        val noRow =
            org.junit.jupiter.api
                .assertThrows<KortexException> { snapshotApi.publishedSnapshot("wf-norow") }
        assertEquals(40426, noRow.errorCode.code)

        // 绑定行在但表单缺席（snapshotForTable def 缺席 continue 臂）→ null
        inTx { bindingRepo.insert("wf-phantom", "note", "biz_wf-phantom", "note", "t", now) }
        assertNull(snapshotApi.snapshotForTable("biz_wf-phantom"))

        // 快照绑定清单不含该表（草稿重绑漂移防御 continue 臂）→ null
        inTx { defRepo.insert("wf-mismatch", "漂移", null, null, "010246", "t", now) }
        val mismatchSnapshot =
            FormSnapshot(
                formKey = "wf-mismatch",
                version = 1,
                woTypeCode = null, // 快照缺类型码 → def 回退臂
                bizPrefix = null,
                fields = listOf(SnapshotField("note", "备注", "string", "input")),
                bindings = listOf(BindingEntry("note", "biz_other", "note")),
            )
        inTx {
            versionRepo.insert(
                "wf-mismatch",
                1,
                SnapshotAssembler.serialize(mismatchSnapshot, emptyList(), emptyList()),
                emptyList(),
                emptyList(),
                "t",
                now,
            )
        }
        inTx {
            FormDefTable.update({ FormDefTable.formKey eq "wf-mismatch" }) {
                it[FormDefTable.status] = FormStatus.PUBLISHED.name
                it[FormDefTable.currentVersion] = 1
            }
            bindingRepo.insert("wf-mismatch", "note", "biz_mismatch", "note", "t", now)
        }
        assertNull(snapshotApi.snapshotForTable("biz_mismatch"))

        // PUBLISHED 但版本行缺席（snapshotForTable loadOrNull null continue 臂）→ null
        inTx { defRepo.insert("wf-novrow-bind", "缺行绑定", null, null, "010245", "t", now) }
        inTx {
            FormDefTable.update({ FormDefTable.formKey eq "wf-novrow-bind" }) {
                it[FormDefTable.status] = FormStatus.PUBLISHED.name
                it[FormDefTable.currentVersion] = 1
            }
            bindingRepo.insert("wf-novrow-bind", "note", "biz_wf-novrow-bind", "note", "t", now)
        }
        assertNull(snapshotApi.snapshotForTable("biz_wf-novrow-bind"))
    }

    @Test
    fun `snapshotForTable 表名反查——绑定在场与缺席双臂`() {
        seedForm("wf-tbl", "010209", PublishConfigView())
        val snap = snapshotApi.snapshotForTable("biz_wf-tbl")
        assertNotNull(snap)
        assertEquals("wf-tbl", snap.formKey)
        assertNull(snapshotApi.snapshotForTable("biz_unbound_table"))
    }
}
