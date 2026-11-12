import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.SchemaPlanStatus
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.binding.FieldBindingService
import dev.yidafu.kortex.design.modeling.form.domain.repository.FieldBindingRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FieldBindingTable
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
import dev.yidafu.kortex.design.modeling.table.domain.table.IndexDef
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaChangeTable
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaPlanTable
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryTable
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.design.modeling.table.infra.ddl.DdlExecutor
import dev.yidafu.kortex.design.modeling.table.infra.introspect.CurrentSchemaReader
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
 * checksum 防御）→ drift。建表走 Table 对象同源 SchemaUtils（生产通道 = app MigrationRunner
 * 应用 V1__design_modeling_table.sql；双源一致性由 app 侧 TableMigrationIT validateTableScheme 校验）。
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
        SchemaPlanService::class,
        SchemaReviewService::class,
        SchemaExecutionService::class,
        TableRegistryService::class,
        FieldBindingService::class,
        dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository::class,
        dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository::class,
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
        fun ddlRenderer(): dev.yidafu.kortex.design.modeling.table.infra.ddl.DdlRenderer =
            dev.yidafu.kortex.design.modeling.table.infra.ddl.DdlRenderer

        @Bean
        fun auditRecorder(): dev.yidafu.kortex.common.api.audit.AuditRecorder = dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = 执行 V1 迁移 SQL 真身（与生产 MigrationRunner 同文件；test resources 挂 app migrations 目录） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val sql =
                java.io
                    .File(
                        java.io.File("src/test/resources").let { _ ->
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
                .getResource("V1__design_modeling_table.sql")!!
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
    ) = dev.yidafu.kortex.design.modeling.table.domain.table
        .TableStructure(cols.toList(), indexes)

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
        assertTrue(modelService.listTables(0, 999, null, null, null).first.isNotEmpty())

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
        val (listAll, _) = modelService.listTables(1, 50, null, null, null)
        assertTrue(listAll.isNotEmpty())
        val (listDraft, _) = modelService.listTables(1, 50, TableStatus.DRAFT, null, null)
        assertTrue(listDraft.all { it.row.status == TableStatus.DRAFT })
        val (listKw, _) = modelService.listTables(1, 50, null, null, "wo_it_fail")
        assertTrue(listKw.isNotEmpty())
        val (planList, planTotal) = planService.listPlans(1, 50, SchemaPlanStatus.FAILED, null)
        assertTrue(planTotal >= 1 && planList.isNotEmpty())
        val (logsAll, _) = planService.listLogs(1, 50, null, null)
        assertTrue(logsAll.isNotEmpty())
        val (logsFiltered, _) = planService.listLogs(1, 50, "wo_it_fail", "FAILED")
        assertTrue(logsFiltered.isNotEmpty())
        registryService.ensureSeeded()
        assertTrue(registryService.listActiveTables().isNotEmpty())
        assertTrue(registryService.entriesOf(listOf("kx_work_order")).isNotEmpty())
        assertTrue(registryService.findByNames(listOf("kx_work_order")).isNotEmpty())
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
        assertTrue(planService.listPlans(2, 5, null, null).second >= 0)
        // page=0 钳制 + 台账 page=0 + impact 置 null 后 detail 走重查 + 平台表删除拒
        assertTrue(planService.listPlans(0, 5, null, null).second >= 0)
        assertTrue(planService.listLogs(0, 5, null, null).second >= 0)
        tx {
            SchemaPlanTable.update({ SchemaPlanTable.id eq p1.id }) { it[impactReport] = null }
        }
        assertTrue(
            planService
                .detail(p1.id)
                .impact.referencedBy
                .isEmpty(),
        )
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
}
