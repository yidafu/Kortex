import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.SchemaPlanStatus
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.binding.FieldBindingService
import dev.yidafu.kortex.design.modeling.form.domain.repository.FieldBindingRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FieldBindingTable
import dev.yidafu.kortex.design.modeling.form.infra.bridge.FormBindingLookupAdapter
import dev.yidafu.kortex.design.modeling.table.core.SchemaExecutionService
import dev.yidafu.kortex.design.modeling.table.core.SchemaPlanService
import dev.yidafu.kortex.design.modeling.table.core.SchemaReviewService
import dev.yidafu.kortex.design.modeling.table.core.TableModelService
import dev.yidafu.kortex.design.modeling.table.core.TableRegistryService
import dev.yidafu.kortex.design.modeling.table.core.port.FormBindingLookupPort
import dev.yidafu.kortex.design.modeling.table.domain.repository.DdlChangeLogRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaChangeRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaPlanRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaVersionRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.TableRegistryRepository
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.IndexDef
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaChangeTable
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaPlanTable
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryTable
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.design.modeling.table.infra.ddl.DdlExecutor
import dev.yidafu.kortex.design.modeling.table.infra.ddl.DdlRenderer
import dev.yidafu.kortex.design.modeling.table.infra.introspect.CurrentSchemaReader
import dev.yidafu.kortex.design.modeling.table.web.SchemaPlansController
import java.io.File
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.sql.DataSource
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.exposed.v1.core.and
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
 * 表结构子域全链 IT（Testcontainers 真 PG；审核流验证面 = P6.2 收口门禁）：
 * 建模（草稿/白名单）→ 方案生成（diff/短接/查重）→ 审核（批准/驳回重提）→ 执行（逐条/登记三件套/
 * checksum 防御）→ drift。建表走 Table 对象同源 SchemaUtils（生产通道 = app Liquibase changelog
 * 应用 V1__design_modeling.sql；双源一致性由 app 侧 TableMigrationIT validateTableScheme 校验）。
 */

@SpringBootTest(classes = [TableModelingIT.Cfg::class])
class TableModelingIT {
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
        TableModelService::class,
        FormBindingLookupAdapter::class,
        SchemaPlanService::class,
        SchemaReviewService::class,
        SchemaExecutionService::class,
        TableRegistryService::class,
        FieldBindingService::class,
        FormDefRepository::class,
        FormFieldRepository::class,
        TableRegistryRepository::class,
        SchemaPlanRepository::class,
        SchemaChangeRepository::class,
        SchemaVersionRepository::class,
        DdlChangeLogRepository::class,
        FieldBindingRepository::class,
        CurrentSchemaReader::class,
        DdlExecutor::class,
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
        fun auditRecorder(): AuditRecorder = NoOpAuditRecorder

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = 执行 V1 迁移 SQL 真身（与生产通道 Liquibase 同一文件；test resources 挂 app migrations 目录） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val sql =
                java.io
                    .File(
                        File("src/test/resources").let { _ ->
                            // classpath 解析（gradle test 运行目录 = 模块根，资源已由 srcDir 直挂）
                            ""
                        },
                    ).let { readV1() }
            // 先剥行注释再按分号拆分（避免带前导注释的语句段被误滤）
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

        private fun readV1(): String =
            SchemaBoot::class.java.classLoader
                .getResource("V1__design_modeling.sql")!!
                .readText()
    }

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
    lateinit var reader: CurrentSchemaReader

    @Autowired
    lateinit var planRepo: SchemaPlanRepository

    @Autowired
    lateinit var changeRepo: SchemaChangeRepository

    @Autowired
    lateinit var registryRepo: TableRegistryRepository

    @Autowired
    lateinit var versionRepo: SchemaVersionRepository

    @Autowired
    lateinit var ddlLogRepo: DdlChangeLogRepository

    @Autowired
    lateinit var txTemplate: TransactionTemplate

    @Autowired
    lateinit var ds: DataSource

    @Autowired
    lateinit var bindingService: FieldBindingService

    /** 表 → 表单反查端口（实现在 form 侧；本 IT 直调控制器端点，实证端口两个方法都接线） */
    @Autowired
    lateinit var bindingLookup: FormBindingLookupPort

    private fun <T> tx(block: () -> T): T = txTemplate.execute { block() }!!

    @BeforeEach
    fun actor() {
        ActorContext.set(ActorSnapshot(username = "it-actor"))
    }

    @AfterEach
    fun clearActor() {
        ActorContext.clear()
    }

    private fun structure(
        vararg cols: ColumnDef,
        indexes: List<IndexDef> = emptyList(),
    ) = TableStructure(cols.toList(), indexes)

    private val baseColumns =
        listOf(
            ColumnDef("device_no", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "设备编号"),
            ColumnDef("device_name", PgColumnType.VARCHAR, length = 128, nullable = true, comment = "设备名称"),
        )

    @Test
    fun `全链 建模到执行登记与台账`() {
        // S1 建模（DRAFT 自由编辑）
        val created =
            modelService.createTable(
                TableModelService.CreateCmd("wo_it_link", "IT 全链表", TableRole.MAIN, structure(*baseColumns.toTypedArray())),
            )
        assertEquals(TableStatus.DRAFT, created.status)
        assertEquals(0, created.currentStructureVersion)

        // S2 生成（live 无表 → CREATE_TABLE）
        val plan1 = planService.generate("wo_it_link")
        assertEquals(SchemaPlanStatus.PENDING_REVIEW, plan1.status)
        val changes1 = planService.detail(plan1.id).changes
        assertEquals(1, changes1.size)
        assertContains(changes1[0].ddlText, "CREATE TABLE")

        // 活跃单查重
        val dup = assertFailsWith<KortexException> { planService.generate("wo_it_link") }
        assertEquals(40924, dup.errorCode.code)

        // S3 驳回 → 重提环
        val rejected = reviewService.reject(plan1.id, "列不全，补充后重提")
        assertEquals(SchemaPlanStatus.REJECTED, rejected.status)
        assertEquals("列不全，补充后重提", rejected.rejectReason)
        val plan2 = planService.generate("wo_it_link")
        assertEquals(SchemaPlanStatus.PENDING_REVIEW, plan2.status)

        // 驳回意见必填
        val blank = assertFailsWith<KortexException> { reviewService.reject(plan2.id, " ") }
        assertEquals(42201, blank.errorCode.code)

        // 未批准执行 → 状态冲突
        val early = assertFailsWith<KortexException> { executionService.execute(plan2.id) }
        assertEquals(40924, early.errorCode.code)

        // S3 批准 → S4 执行
        val approved = reviewService.approve(plan2.id)
        assertEquals(SchemaPlanStatus.APPROVED, approved.status)
        val executed = executionService.execute(plan2.id)
        assertEquals(SchemaPlanStatus.SUCCESS, executed.status)

        // 登记三件套：registry ACTIVE v1 + 版本快照 + live 实证
        val row = tx { registryRepo.findByName("wo_it_link")!! }
        assertEquals(TableStatus.ACTIVE, row.status)
        assertEquals(1, row.currentStructureVersion)
        assertEquals(1, tx { versionRepo.latestVersionOf("wo_it_link") })
        val live = reader.read("wo_it_link")
        assertTrue(live.exists)
        assertTrue(live.columns.any { it.columnName == "device_no" && it.columnType == PgColumnType.VARCHAR && it.length == 64 })

        // 台账（GENERATE ×2 + DDL ×2 列 + EXECUTE_SUCCESS）
        val (logs, _) = tx { ddlLogRepo.list(1, 50, "wo_it_link", null) }
        assertTrue(logs.isNotEmpty())
        assertTrue(logs.any { it.operation == "GENERATE" })
        assertTrue(logs.any { it.operation == "CREATE_TABLE" && it.result == "SUCCESS" })

        // ── ACTIVE 表演进：增列 + 索引（白名单内）──
        val evolved =
            structure(
                *baseColumns.toTypedArray(),
                ColumnDef("risk_level", PgColumnType.VARCHAR, length = 32, nullable = true),
                indexes = listOf(IndexDef("idx_risk", unique = false, columns = listOf("risk_level"))),
            )
        val saved = modelService.updateTable("wo_it_link", TableModelService.UpdateCmd("IT 全链表", evolved, row.versionNo))
        assertEquals(3, saved.structureDef.columns.size)

        // 白名单外：删列拒绝
        val dropping =
            structure(ColumnDef("device_no", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "设备编号"))
        val denied =
            assertFailsWith<KortexException> {
                modelService.updateTable("wo_it_link", TableModelService.UpdateCmd("IT 全链表", dropping, saved.versionNo))
            }
        assertEquals(42247, denied.errorCode.code)

        // 增列方案 → ADD_COLUMN + CREATE_INDEX → 执行 v2
        val plan3 = planService.generate("wo_it_link")
        val changes3 = planService.detail(plan3.id).changes
        assertEquals(2, changes3.size)
        reviewService.approve(plan3.id)
        val executed3 = executionService.execute(plan3.id)
        assertEquals(SchemaPlanStatus.SUCCESS, executed3.status)
        assertEquals(2, tx { registryRepo.findByName("wo_it_link")!!.currentStructureVersion })

        // ── 无损放大：varchar 64 → 128（device_no）──
        val widened =
            structure(
                ColumnDef("device_no", PgColumnType.VARCHAR, length = 128, nullable = false, comment = "设备编号"),
                ColumnDef("device_name", PgColumnType.VARCHAR, length = 128, nullable = true, comment = "设备名称"),
                ColumnDef("risk_level", PgColumnType.VARCHAR, length = 32, nullable = true),
                indexes = listOf(IndexDef("idx_risk", unique = false, columns = listOf("risk_level"))),
            )
        modelService.updateTable(
            "wo_it_link",
            TableModelService.UpdateCmd(
                "IT 全链表",
                widened,
                tx {
                    registryRepo.findByName("wo_it_link")!!.versionNo
                },
            ),
        )
        val plan4 = planService.generate("wo_it_link")
        val changes4 = planService.detail(plan4.id).changes
        assertEquals(1, changes4.size)
        assertContains(changes4[0].ddlText, "ALTER COLUMN")
        reviewService.approve(plan4.id)
        executionService.execute(plan4.id)
        assertEquals(
            128,
            reader
                .read("wo_it_link")
                .columns
                .first { it.columnName == "device_no" }
                .length,
        )
        assertEquals(3, tx { registryRepo.findByName("wo_it_link")!!.currentStructureVersion })

        // 空变更集短路 NO_CHANGE
        val plan5 = planService.generate("wo_it_link")
        assertEquals(SchemaPlanStatus.NO_CHANGE, plan5.status)

        // drift：一致 → CONSISTENT；直改库后 → DRIFT_DETECTED
        val consistent = registryService.driftCheck("wo_it_link")
        assertTrue(consistent.differences.isEmpty())
        ds.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { it.execute("ALTER TABLE wo_it_link DROP COLUMN device_name") }
        }
        val drifted = registryService.driftCheck("wo_it_link")
        assertTrue(drifted.differences.isNotEmpty())
        assertEquals(DriftStatus.DRIFT_DETECTED, tx { registryRepo.findByName("wo_it_link")!!.driftStatus })
    }

    @Test
    fun `建模校验与状态冲突路径`() {
        // 保留字表名 → 42248
        val invalid =
            assertFailsWith<KortexException> {
                modelService.createTable(
                    TableModelService.CreateCmd(
                        "table",
                        null,
                        TableRole.MAIN,
                        structure(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
                    ),
                )
            }
        assertEquals(42248, invalid.errorCode.code)

        // 不存在 → 40423
        val missing = assertFailsWith<KortexException> { modelService.getTable("wo_missing") }
        assertEquals(40423, missing.errorCode.code)

        // DRAFT 删除与重复删除
        modelService.createTable(
            TableModelService.CreateCmd(
                "wo_it_draft",
                null,
                TableRole.MAIN,
                structure(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
            ),
        )
        modelService.deleteTable("wo_it_draft")
        val gone = assertFailsWith<KortexException> { modelService.deleteTable("wo_it_draft") }
        assertEquals(40423, gone.errorCode.code)

        // 重名 → 40926
        modelService.createTable(
            TableModelService.CreateCmd(
                "wo_it_dup",
                null,
                TableRole.MAIN,
                structure(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
            ),
        )
        val dupName =
            assertFailsWith<KortexException> {
                modelService.createTable(
                    TableModelService.CreateCmd(
                        "wo_it_dup",
                        null,
                        TableRole.MAIN,
                        structure(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
                    ),
                )
            }
        assertEquals(40926, dupName.errorCode.code)

        // 乐观锁 CAS → 40902
        val row = tx { registryRepo.findByName("wo_it_dup")!! }
        modelService.updateTable(
            "wo_it_dup",
            TableModelService.UpdateCmd(
                null,
                structure(ColumnDef("a", PgColumnType.BIGINT, nullable = false), ColumnDef("b", PgColumnType.JSONB, nullable = true)),
                row.versionNo,
            ),
        )
        val stale =
            assertFailsWith<KortexException> {
                modelService.updateTable(
                    "wo_it_dup",
                    TableModelService.UpdateCmd(null, structure(ColumnDef("a", PgColumnType.BIGINT, nullable = false)), row.versionNo),
                )
            }
        assertEquals(40902, stale.errorCode.code)

        // seed：平台资产只读与 drift 拒绝
        registryService.ensureSeeded()
        val workOrder = tx { registryRepo.findByName("kx_work_order") }
        assertNotNull(workOrder)
        assertTrue(workOrder.platform)
        val platformEdit =
            assertFailsWith<KortexException> {
                modelService.updateTable("kx_work_order", TableModelService.UpdateCmd(null, structure(), 0))
            }
        assertEquals(40923, platformEdit.errorCode.code)
        val platformDrift = assertFailsWith<KortexException> { registryService.driftCheck("kx_work_order") }
        assertEquals(40923, platformDrift.errorCode.code)
        assertTrue(tx { registryRepo.findByName("wo_alarm_record") } != null)
    }

    @Test
    fun `checksum 篡改拒执行 40963 与方案状态机守卫`() {
        val created =
            modelService.createTable(
                TableModelService.CreateCmd(
                    "wo_it_cksum",
                    null,
                    TableRole.MAIN,
                    structure(ColumnDef("a", PgColumnType.VARCHAR, length = 32, nullable = false)),
                ),
            )
        assertEquals(TableStatus.DRAFT, created.status)
        val plan = planService.generate("wo_it_cksum")
        reviewService.approve(plan.id)

        // 篡改变更行 ddl_text → 重算不符
        txTemplate.execute { _ ->
            SchemaChangeTable.update({ SchemaChangeTable.planId eq plan.id }) {
                it[ddlText] = "ALTER TABLE \"evil\" ADD COLUMN \"hack\" jsonb"
            }
        }
        val tampered = assertFailsWith<KortexException> { executionService.execute(plan.id) }
        assertEquals(40963, tampered.errorCode.code)

        // 方案不存在 → 40424；终态单 approve → 40924
        val noPlan = assertFailsWith<KortexException> { planService.detail(99999L) }
        assertEquals(40424, noPlan.errorCode.code)
        val doneState = assertFailsWith<KortexException> { reviewService.approve(plan.id) }
        assertEquals(40924, doneState.errorCode.code)
    }

    @Test
    fun `影响面报告反查绑定`() {
        txTemplate.execute { _ ->
            FieldBindingTable.insert {
                it[formKey] = "it-form"
                it[fieldKey] = "field_a"
                it[dataTable] = "wo_it_link2"
                it[columnName] = "a"
                it[createBy] = "it"
                it[createTime] = OffsetDateTime.now(ZoneOffset.UTC)
                it[updateBy] = "it"
                it[updateTime] = OffsetDateTime.now(ZoneOffset.UTC)
            }
            // 主表声明行（空列哨兵）：影响面 fieldCount 只计列绑定，声明行不得虚增
            FieldBindingTable.insert {
                it[formKey] = "it-form"
                it[fieldKey] = ""
                it[dataTable] = "wo_it_link2"
                it[columnName] = ""
                it[createBy] = "it"
                it[createTime] = OffsetDateTime.now(ZoneOffset.UTC)
                it[updateBy] = "it"
                it[updateTime] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
        modelService.createTable(
            TableModelService.CreateCmd(
                "wo_it_link2",
                null,
                TableRole.MAIN,
                structure(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
            ),
        )
        val plan = planService.generate("wo_it_link2")
        val detail = planService.detail(plan.id)
        assertEquals(1, detail.impact.referencedBy.size)
        assertEquals("it-form", detail.impact.referencedBy[0].formKey)
        assertEquals(1, detail.impact.referencedBy[0].fieldCount)
        assertContains(detail.impact.note!!, "天然安全")
    }

    @Test
    fun `部分回滚与回滚失败容错与杂项读面`() {
        // 已执行部分逆序回滚：增列（成功）+ 索引（预占位 → 第二条失败）→ FAILED + 列被回滚
        modelService.createTable(
            TableModelService.CreateCmd("wo_it_rb", null, TableRole.MAIN, structure(ColumnDef("a", PgColumnType.BIGINT, nullable = false))),
        )
        // 首方案 CREATE_TABLE 建表
        val plan1 = planService.generate("wo_it_rb")
        reviewService.approve(plan1.id)
        executionService.execute(plan1.id)
        val evolved =
            structure(
                ColumnDef("a", PgColumnType.BIGINT, nullable = false),
                ColumnDef("risk", PgColumnType.VARCHAR, length = 32, nullable = true),
                indexes = listOf(IndexDef("idx_rb", unique = false, columns = listOf("risk"))),
            )
        modelService.updateTable(
            "wo_it_rb",
            TableModelService.UpdateCmd(null, evolved, tx { registryRepo.findByName("wo_it_rb")!!.versionNo }),
        )
        val plan2 = planService.generate("wo_it_rb")
        reviewService.approve(plan2.id)
        ds.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { it.execute("CREATE INDEX idx_rb ON wo_it_rb (a)") }
        }
        val failed = executionService.execute(plan2.id)
        assertEquals(SchemaPlanStatus.FAILED, failed.status)
        // 增列已逆序回滚（live 无 risk 列；占位索引被 DROP INDEX 回滚通道删除）
        assertTrue(reader.read("wo_it_rb").columns.none { it.columnName == "risk" })

        // 回滚语句篡改为非法 SQL → 回滚通道 catch（容错记日志不掩盖主因，列留存待人工介入）
        modelService.updateTable(
            "wo_it_rb",
            TableModelService.UpdateCmd(
                null,
                structure(
                    ColumnDef("a", PgColumnType.BIGINT, nullable = false),
                    ColumnDef("risk", PgColumnType.VARCHAR, length = 32, nullable = true),
                    ColumnDef("risk2", PgColumnType.VARCHAR, length = 32, nullable = true),
                    indexes =
                        listOf(
                            IndexDef("idx_rb", unique = false, columns = listOf("risk")),
                            IndexDef("idx_rb2", unique = false, columns = listOf("risk2")),
                        ),
                ),
                tx { registryRepo.findByName("wo_it_rb")!!.versionNo },
            ),
        )
        val plan3 = planService.generate("wo_it_rb")
        reviewService.approve(plan3.id)
        // 占位新索引名 → 第三条 CREATE INDEX 撞名失败（前两条已执行进入回滚）
        ds.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { it.execute("CREATE INDEX idx_rb2 ON wo_it_rb (a)") }
        }
        tx {
            SchemaChangeTable.update({ SchemaChangeTable.planId eq plan3.id and (SchemaChangeTable.executeOrder eq 1) }) {
                it[rollbackSql] = "THIS IS NOT SQL"
            }
        }
        val failedTolerant = executionService.execute(plan3.id)
        assertEquals(SchemaPlanStatus.FAILED, failedTolerant.status)
        // risk2 回滚成功删除；risk 的回滚语句被篡改 → 容错跳过留存
        assertTrue(reader.read("wo_it_rb").columns.none { it.columnName == "risk2" })
        assertTrue(reader.read("wo_it_rb").columns.any { it.columnName == "risk" })
        val (rbLogs, _) = tx { ddlLogRepo.list(1, 50, "wo_it_rb", "FAILED") }
        assertTrue(rbLogs.any { it.operation.startsWith("ROLLBACK_") || it.operation.startsWith("EXECUTE_FAILED") })

        // 绑定读面 getBindings + listTables 钳制分支（page=0 → 1）——本用例自插绑定（方法间执行顺序不保证）
        tx {
            FieldBindingTable.insert {
                it[formKey] = "it-form-rb"
                it[fieldKey] = "f1"
                it[dataTable] = "wo_it_rb"
                it[columnName] = "a"
                it[createBy] = "it"
                it[createTime] = OffsetDateTime.now(ZoneOffset.UTC)
                it[updateBy] = "it"
                it[updateTime] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
        assertTrue(bindingService.getBindings("it-form-rb").isNotEmpty())
        // listTables 钳制分支真判别：page=0 钳到 1（TableModelService.listTables safePage）——不钳制则
        // offset=(0-1)*999 为负即抛错（PG：OFFSET must not be negative）⇒ 与 page=1/size=200 同页同 total
        val (clampedPage, clampedTotal) = modelService.listTables(0, 999, null, null, null)
        val (firstPage, firstPageTotal) = modelService.listTables(1, 200, null, null, null)
        assertEquals(firstPage.map { it.row.tableName }, clampedPage.map { it.row.tableName })
        assertEquals(firstPageTotal, clampedTotal)
        assertContains(clampedPage.map { it.row.tableName }, "wo_it_rb")
        // 上钳 200 分支不可判别（登记缺口，不写假判别）：两臂经 coerceIn 后同为 200，须 >200 注册行
        // 才可观测，而造 200+ 注册行会污染同容器同库其它用例的读面断言

        // CurrentSchemaReader exotic 类型分支（调色板外列 → 跳过）
        ds.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { it.execute("ALTER TABLE wo_it_rb ADD COLUMN extra uuid") }
        }
        assertTrue(reader.read("wo_it_rb").columns.none { it.columnName == "extra" })
        // 存在性探针：不存在的表
        assertTrue(!reader.read("wo_none_table").exists)
    }

    @Test
    fun `执行失败回滚与执行锁与并发冲突路径`() {
        // 建表 → 方案 → 批准 → 预建同名表制造 DDL 失败 → FAILED + 回滚 + 台账失败行
        modelService.createTable(
            TableModelService.CreateCmd(
                "wo_it_fail",
                null,
                TableRole.MAIN,
                structure(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
            ),
        )
        val plan = planService.generate("wo_it_fail")
        reviewService.approve(plan.id)
        ds.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { it.execute("CREATE TABLE wo_it_fail (id bigint)") }
        }
        val failed = executionService.execute(plan.id)
        assertEquals(SchemaPlanStatus.FAILED, failed.status)
        val (failLogs, _) = tx { ddlLogRepo.list(1, 50, "wo_it_fail", "FAILED") }
        assertTrue(failLogs.isNotEmpty())

        // 平台级执行锁：A 单占位 EXECUTING → B 单（真 APPROVED）执行被拒 40925
        modelService.createTable(
            TableModelService.CreateCmd(
                "wo_it_lock_a",
                null,
                TableRole.MAIN,
                structure(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
            ),
        )
        modelService.createTable(
            TableModelService.CreateCmd(
                "wo_it_lock_b",
                null,
                TableRole.MAIN,
                structure(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
            ),
        )
        val lockHold = planService.generate("wo_it_lock_a")
        reviewService.approve(lockHold.id)
        tx {
            SchemaPlanTable.update({ SchemaPlanTable.id eq lockHold.id }) {
                it[status] = SchemaPlanStatus.EXECUTING.name
            }
        }
        val lockPlan = planService.generate("wo_it_lock_b")
        reviewService.approve(lockPlan.id)
        val locked = assertFailsWith<KortexException> { executionService.execute(lockPlan.id) }
        assertEquals(40925, locked.errorCode.code)

        // approve/reject/execute 乐观锁陈旧值（CAS 0 行 → 40902）
        modelService.createTable(
            TableModelService.CreateCmd(
                "wo_it_cas",
                null,
                TableRole.MAIN,
                structure(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
            ),
        )
        val casPlan = planService.generate("wo_it_cas")
        val casApprove = assertFailsWith<KortexException> { reviewService.approve(casPlan.id, expectedVersion = casPlan.versionNo - 1) }
        assertEquals(40902, casApprove.errorCode.code)
        val casReject = assertFailsWith<KortexException> { reviewService.reject(casPlan.id, "x", expectedVersion = casPlan.versionNo - 1) }
        assertEquals(40902, casReject.errorCode.code)
        reviewService.approve(casPlan.id)
        // 清执行锁占位后再测 execute 的乐观锁陈旧值
        tx {
            SchemaPlanTable.update({ SchemaPlanTable.id eq lockHold.id }) { it[status] = SchemaPlanStatus.SUCCESS.name }
        }
        val casExecute = assertFailsWith<KortexException> { executionService.execute(casPlan.id, expectedVersion = casPlan.versionNo - 1) }
        assertEquals(40902, casExecute.errorCode.code)
        // CAS 单实际批准（版本已 +1，重读执行走通或状态不符即 40924——此处预期状态不符：批准后未再读新版本）
        val reApproved = tx { planRepo.findById(casPlan.id)!! }
        assertEquals(SchemaPlanStatus.APPROVED, reApproved.status)

        // 读面全覆盖：列表（过滤参数三分支）/ 方案列表 / 台账列表 / seed 读面 / 绑定读面
        // seed 前置（幂等）：TableSeedCatalog 两行的 ACTIVE 态与用例执行序无关地在场
        registryService.ensureSeeded()
        val allNames = modelService.listTables(1, 50, null, null, null).first.map { it.row.tableName }
        assertContains(allNames, "wo_it_fail") // 本用例注册行（唯一方案执行失败 ⇒ 未 markExecuted）
        assertContains(allNames, "kx_work_order") // 平台种子行
        val (listDraft, draftTotal) = modelService.listTables(1, 50, TableStatus.DRAFT, null, null)
        val draftNames = listDraft.map { it.row.tableName }
        assertContains(draftNames, "wo_it_fail")
        assertTrue(listDraft.all { it.row.status == TableStatus.DRAFT })
        // 状态过滤真判别：ACTIVE 种子不在 DRAFT 页（过滤失效即红）
        assertTrue(draftNames.none { it == "kx_work_order" })
        assertTrue(draftTotal >= listDraft.size.toLong())
        // keyword = dataTable like %kw%（TableRegistryRepository.list）——本类无他表名含该子串 ⇒ 恰一行
        val (listKw, kwTotal) = modelService.listTables(1, 50, null, null, "wo_it_fail")
        assertEquals(listOf("wo_it_fail"), listKw.map { it.row.tableName })
        assertEquals(1L, kwTotal)
        // FAILED 方案带表名钉精确条数：wo_it_fail 仅 1 条方案且该方案 FAILED。全局 FAILED 数随用例执行序
        // 漂移（部分回滚 / 幽灵列用例亦产 FAILED），故按表名等值过滤钉死，不钉全局数
        val (failPlans, failPlanTotal) = planService.listPlans(1, 50, SchemaPlanStatus.FAILED, "wo_it_fail")
        assertEquals(listOf("wo_it_fail"), failPlans.map { it.tableName })
        assertEquals(1L, failPlanTotal)
        // 台账无参读面倒序锚：此刻最后一条台账 = 本用例 wo_it_cas 的 GENERATE 行（其后的 reject/approve
        // 陈旧 CAS 与 execute 陈旧版本均在落台账前抛出，SchemaExecutionService 锁检查在 startExecuting 前）
        val (logsAll, logsAllTotal) = planService.listLogs(1, 50, null, null)
        assertEquals("wo_it_cas", logsAll.first().tableName)
        assertEquals("GENERATE", logsAll.first().operation)
        assertContains(logsAll.map { it.tableName }, "wo_it_fail")
        assertTrue(logsAllTotal >= logsAll.size.toLong())
        // FAILED 台账钉精确条数：wo_it_fail 唯一变更 CREATE_TABLE 首条即失败 ⇒ executed 空 ⇒
        // rollback 零台账，失败仅 finishAndLog 落 1 条 EXECUTE_FAILED
        val (logsFiltered, logsFilteredTotal) = planService.listLogs(1, 50, "wo_it_fail", "FAILED")
        assertEquals(1, logsFiltered.size)
        assertEquals("EXECUTE_FAILED", logsFiltered.single().operation)
        assertEquals(1L, logsFilteredTotal)
        val activeNames = registryService.listActiveTables().map { it.tableName }
        assertContains(activeNames, "kx_work_order")
        assertContains(activeNames, "wo_alarm_record")
        assertTrue(activeNames.none { it == "wo_it_fail" })
        assertEquals(
            listOf("kx_work_order"),
            registryService.entriesOf(listOf("kx_work_order")).map { it.tableName },
        )
        assertEquals(
            listOf("kx_work_order"),
            registryService.findByNames(listOf("kx_work_order")).map { it.tableName },
        )
        assertTrue(registryService.entriesOf(listOf("wo_none_x")).isEmpty())
        assertEquals(TableStatus.DRAFT, modelService.getTable("wo_it_lock_b").status)
        // drift 非 ACTIVE 短路（DRAFT 恒空报告）
        assertTrue(registryService.driftCheck("wo_it_lock_b").differences.isEmpty())
        // ARCHIVED 不生成方案 → 40923
        tx {
            TableRegistryTable.update({ TableRegistryTable.dataTable eq "wo_it_lock_b" }) {
                it[status] = TableStatus.ARCHIVED.name
            }
        }
        val archived = assertFailsWith<KortexException> { planService.generate("wo_it_lock_b") }
        assertEquals(40923, archived.errorCode.code)
        val missingPlan = assertFailsWith<KortexException> { planService.generate("wo_none_x") }
        assertEquals(40423, missingPlan.errorCode.code)
    }

    @Test
    fun `drift 差异族与平台路径与幽灵列校验`() {
        // drift：表不存在 40423
        val noTable = assertFailsWith<KortexException> { registryService.driftCheck("wo_drift_none") }
        assertEquals(40423, noTable.errorCode.code)

        // 建表执行到 ACTIVE
        modelService.createTable(
            TableModelService.CreateCmd(
                "wo_it_drift",
                null,
                TableRole.MAIN,
                structure(ColumnDef("a", PgColumnType.VARCHAR, length = 32, nullable = false)),
            ),
        )
        val p1 = planService.generate("wo_it_drift")
        reviewService.approve(p1.id)
        executionService.execute(p1.id)
        assertTrue(registryService.driftCheck("wo_it_drift").differences.isEmpty())

        // live 整表被外部 DROP → 「live 库不存在表」差异
        ds.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { it.execute("DROP TABLE wo_it_drift") }
        }
        assertTrue(registryService.driftCheck("wo_it_drift").differences.isNotEmpty())

        // 类型漂移 + 多余列（重建表 + 改类型 + 加多余列）
        modelService.createTable(
            TableModelService.CreateCmd(
                "wo_it_drift2",
                null,
                TableRole.MAIN,
                structure(ColumnDef("a", PgColumnType.VARCHAR, length = 32, nullable = false)),
            ),
        )
        val p2 = planService.generate("wo_it_drift2")
        reviewService.approve(p2.id)
        executionService.execute(p2.id)
        ds.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use {
                it.execute("ALTER TABLE wo_it_drift2 ALTER COLUMN a TYPE text")
                it.execute("ALTER TABLE wo_it_drift2 ADD COLUMN extra bigint")
            }
        }
        val drift2 = registryService.driftCheck("wo_it_drift2")
        assertTrue(drift2.differences.any { d -> d.startsWith("类型漂移") })
        assertTrue(drift2.differences.any { d -> d.startsWith("多余列") })

        // deleteTable 非 DRAFT → 40923；generate 平台表 → 40923；分页 page≥1 直通分支
        val delActive = assertFailsWith<KortexException> { modelService.deleteTable("wo_it_drift2") }
        assertEquals(40923, delActive.errorCode.code)
        val genPlatform = assertFailsWith<KortexException> { planService.generate("kx_work_order") }
        assertEquals(40923, genPlatform.errorCode.code)
        // 分页确定性（SchemaPlanRepository.list / DdlChangeLogRepository.list = orderBy(id, DESC)
        // .limit(size).offset((page-1)*size)，total = 同条件 count）⇒ 窄页 = 宽页同序切片。
        // 宽页取 size=200 = 上钳值，本类方案/台账行数远小于 200 ⇒ 宽页 = 全量同序集。
        val widePlans = planService.listPlans(1, 200, null, null)
        val widePlanIds = widePlans.first.map { it.id }
        val plansP1 = planService.listPlans(1, 5, null, null)
        val plansP2 = planService.listPlans(2, 5, null, null)
        assertEquals(widePlanIds.take(5), plansP1.first.map { it.id })
        assertEquals(widePlanIds.drop(5).take(5), plansP2.first.map { it.id })
        // page=0 钳制的可观察证据：与 page=1 同页（不钳制则 offset=(0-1)*5 为负 → PG 抛错）
        assertEquals(plansP1.first.map { it.id }, planService.listPlans(0, 5, null, null).first.map { it.id })
        assertEquals(widePlans.second, plansP1.second)
        assertEquals(widePlans.second, plansP2.second)
        assertEquals(widePlans.second, planService.listPlans(0, 5, null, null).second)
        assertTrue(plansP1.first.size <= 5 && plansP2.first.size <= 5)
        // 命中锚：p1/p2 是本方法自建且当下最新两单（其间无其它 generate）⇒ 倒序逐页精确落位，
        // 同时钉死 DESC 序与 page=2 的偏移语义（不依赖他方法是否先跑，与用例执行序无关）
        assertEquals(listOf(p2.id), planService.listPlans(1, 1, null, null).first.map { it.id })
        assertEquals(listOf(p1.id), planService.listPlans(2, 1, null, null).first.map { it.id })
        // 台账同型：page≥1 直通偏移 + page=0 钳制 + total 同条件
        val wideLogs = planService.listLogs(1, 200, null, null)
        val wideLogIds = wideLogs.first.map { it.id }
        val logsP1 = planService.listLogs(1, 5, null, null)
        val logsP2 = planService.listLogs(2, 5, null, null)
        assertEquals(wideLogIds.take(5), logsP1.first.map { it.id })
        assertEquals(wideLogIds.drop(5).take(5), logsP2.first.map { it.id })
        assertEquals(logsP1.first.map { it.id }, planService.listLogs(0, 5, null, null).first.map { it.id })
        assertEquals(wideLogs.second, logsP1.second)
        assertEquals(wideLogs.second, logsP2.second)
        assertTrue(logsP1.first.size <= 5 && logsP2.first.size <= 5)
        // 台账命中锚（可静态确证）：此刻最后一条台账 = p2 唯一变更 CREATE_TABLE 的执行成功行——
        // SchemaExecutionService 成功路径逐条落 SUCCESS 行后再不追加（登记/finish 不写台账），
        // 且其后的 driftCheck / deleteTable / 平台表 generate（抛 40923 前无写）均零台账
        assertEquals("wo_it_drift2", wideLogs.first.first().tableName)
        assertEquals("CREATE_TABLE", wideLogs.first.first().operation)
        // impact 置 null 后 detail 走重查臂：绑定行在置 null 之前直插（写法照本文件「影响面报告反查绑定」）
        // ⇒ 存储报告本为空集，非空 referencedBy 只可能来自 impactOf 重查；摘掉 detail 的 ?: impactOf 臂即红
        tx {
            FieldBindingTable.insert {
                it[formKey] = "it-form-drift"
                it[fieldKey] = "a"
                it[dataTable] = "wo_it_drift"
                it[columnName] = "a"
                it[createBy] = "it"
                it[createTime] = OffsetDateTime.now(ZoneOffset.UTC)
                it[updateBy] = "it"
                it[updateTime] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
        tx {
            SchemaPlanTable.update({ SchemaPlanTable.id eq p1.id }) { it[impactReport] = null }
        }
        val driftImpact = planService.detail(p1.id).impact
        assertEquals(listOf("it-form-drift"), driftImpact.referencedBy.map { it.formKey })
        assertEquals(1, driftImpact.referencedBy.single().fieldCount)
        assertContains(driftImpact.note!!, "天然安全")
        val delPlatform = assertFailsWith<KortexException> { modelService.deleteTable("kx_work_order") }
        assertEquals(40923, delPlatform.errorCode.code)

        // 幽灵列触达执行后再比对：干净新表加列 Y → 生成 → 批准 → 注册快照塞幽灵列 Z → 执行后 verify 缺 Z → FAILED
        modelService.createTable(
            TableModelService.CreateCmd(
                "wo_it_ghost",
                null,
                TableRole.MAIN,
                structure(ColumnDef("a", PgColumnType.BIGINT, nullable = false)),
            ),
        )
        val pInit = planService.generate("wo_it_ghost")
        reviewService.approve(pInit.id)
        executionService.execute(pInit.id)
        modelService.updateTable(
            "wo_it_ghost",
            TableModelService.UpdateCmd(
                null,
                structure(
                    ColumnDef("a", PgColumnType.BIGINT, nullable = false),
                    ColumnDef("y", PgColumnType.BIGINT, nullable = true),
                ),
                tx { registryRepo.findByName("wo_it_ghost")!!.versionNo },
            ),
        )
        val p3 = planService.generate("wo_it_ghost")
        reviewService.approve(p3.id)
        val rowId = tx { registryRepo.findByName("wo_it_ghost")!!.id }
        tx {
            TableRegistryTable.update({ TableRegistryTable.id eq rowId }) {
                it[structureDef] =
                    TableStructure(
                        columns =
                            listOf(
                                ColumnDef("a", PgColumnType.BIGINT, nullable = false),
                                ColumnDef("y", PgColumnType.BIGINT, nullable = true),
                                ColumnDef("ghost", PgColumnType.BIGINT, nullable = true),
                            ),
                    )
            }
        }
        val verifyFailed = executionService.execute(p3.id)
        assertEquals(SchemaPlanStatus.FAILED, verifyFailed.status)
    }

    @Test
    fun `M04 版本聚合面 经端口取引用表清单`() {
        // 模块化设计 §4.1：两个端点经 FormBindingLookupPort（实现在 form 侧）取引用表清单——
        // table 侧不再直连 FieldBindingService；声明行同样计入表清单（getBindings + distinct 语义）
        tx {
            FieldBindingTable.insert {
                it[formKey] = "it-form-m04"
                it[fieldKey] = "f1"
                it[dataTable] = "wo_it_m04"
                it[columnName] = "a"
                it[createBy] = "it"
                it[createTime] = OffsetDateTime.now(ZoneOffset.UTC)
                it[updateBy] = "it"
                it[updateTime] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
        val controller = SchemaPlansController(planService, reviewService, executionService, bindingLookup, versionRepo)
        // 控制器端点无自持事务（生产由事务拦截供给）——直调须自包一层
        val (listed, snapshot, blank) =
            tx {
                val versions = controller.listFormSchemaVersions("it-form-m04")
                val one = controller.getFormSchemaVersion("it-form-m04", "1")
                Triple(versions, one, controller.listFormSchemaVersions("it-form-unbound"))
            }
        assertEquals(listOf("wo_it_m04"), bindingLookup.boundTableNamesOfForm("it-form-m04"))
        assertEquals(200, listed.statusCode.value())
        assertTrue(listed.body!!.isEmpty(), "引用表尚无表结构版本 ⇒ 项为空（表清单解析路径已走）")
        assertEquals(200, snapshot.statusCode.value())
        assertEquals(200, blank.statusCode.value())
        assertEquals(emptyList(), bindingLookup.boundTableNamesOfForm("it-form-unbound"))
    }
}
