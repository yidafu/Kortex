package dev.yidafu.kortex.migration

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import liquibase.Contexts
import liquibase.LabelExpression
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.exception.LiquibaseException
import liquibase.resource.ClassLoaderResourceAccessor
import liquibase.resource.DirectoryResourceAccessor
import liquibase.resource.ResourceAccessor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/*
 * 迁移通道执行面 IT（Testcontainers 真 PG 19；2026-12-11 Liquibase 切换批）。
 *
 * 承载的是旧自建 runner `MigrationRunnerOrderIT` 的七例语义（旧文件随 runner 一起退役），逐例换到
 * Liquibase 执行器上验同一件事，零静默丢失：
 *   · 数值序应用 → changelog 显式登记序由 LiquibaseChangelogGuardTest 钉，本类证「按登记序真建得出全链」；
 *   · 二次跳过（幂等）→ 第二轮零 unrun、历史表行数不动；
 *   · 篡改 fail-fast → 历史表校验和被改即拒（DB 侧篡改与文件侧改写走同一条校验链）；
 *   · 半途回滚（单文件单事务）→ changeset 级事务，失败不留半应用对象、不记史；
 *   · devSeed 门控 → Liquibase contexts（缺省不载不记史，后开不欠账）；
 *   · 旧库切换 → 按生产同序「先跑归一 changelog，再跑正式链」，已迁移库零重复 DDL；
 *   · 空目录豁免 / enabled=false → 交框架保证，退役理由记 specs/architecture/liquibase-cutover.md。
 *
 * 本机（podman + postgres:19-alpine + liquibase-core 5.0.4）实测钉住的四条框架事实，逐条有对应用例：
 *   ① contexts **不过滤**时（空 Contexts 或 null）连 `context: dev-seed` 段一起应用 ⇒ 生产缺省值必须是
 *      一个非空哨兵 context（`platform`），「不配 = 更安全」在这里不成立（见 ctx 用例）；
 *   ② 历史表列名是 **contexts**（4.x 的 context 在 5.x 改名）、exectype / deployment_id 宽 10、
 *      md5sum 宽 35 ⇒ 基线 SQL 的列清单与哨兵长度都靠真库跑过；
 *   ③ 脚本里的 jsonb `?` 算子会被 JDBC 当参数占位符 ⇒ V901 已改 jsonb_exists()，禁算子由守卫测试钉；
 *   ④ **同一趟内新写入的历史行不可见**（历史表快照在开跑时一次性读入）⇒ 归一 changelog 必须跑在正式
 *      update 之前（生产的 update 前钩子 / 本类旧库用例的同序两步，都是这条的 consequence）。
 *
 * 不用 @SpringBootTest：本类测的是执行器语义，需要多轮 / 多库 / 注入失败脚本的控制力，
 * 直用 Liquibase API 更诚实（装配面由 DevSeedBootIT / ScaffoldBootIT 那批真起服 IT 覆盖）。
 * 场景各自建库（同容器多库，容器只起一次），互不串扰。
 */
@Testcontainers
class LiquibaseMigrationIT {
    companion object {
        init {
            // 内网零外呼纪律：禁 Liquibase 遥测（与 application.yaml 的 analytics-enabled: false 同口径）
            System.setProperty("liquibase.analytics.enabled", "false")
        }

        @Container
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:19-alpine")

        /** 与 application.yaml 的 spring.liquibase.change-log 同一路径（classpath 相对） */
        private const val MASTER = "migrations/db.changelog-master.yaml"

        /** 与 LiquibaseLegacyHistoryConfiguration 同一份基线 changelog（生产由 Boot 的 update 前钩子跑） */
        private const val BASELINE = "migrations/db.changelog-legacy-baseline.yaml"

        /** 与 application.yaml 的两张历史表键同值——基线 SQL 里的表名字面量走的就是这条路径 */
        private const val HISTORY = "kx_database_changelog"
        private const val LOCK = "kx_database_changelog_lock"
        private const val BASELINE_ID = "baseline-legacy-kx-migration-history"

        /** application.yaml 的 spring.liquibase.contexts 缺省值同值：非空哨兵 = 不载 dev 种子段 */
        private const val DEFAULT_CONTEXT = "platform"
        private const val SEED_CONTEXT = "dev-seed"

        /** 门控关时的链上 changeset 数（12 减两段 dev 种子） */
        private const val EXECUTED_NO_SEED = 10
        private const val EXECUTED_WITH_SEED = 12

        /** 跨域代表表：一张缺席即红（链上账目与 ER 文档 §7.1 同源） */
        private val DOMAIN_SAMPLE_TABLES =
            listOf(
                // 设计域 V1
                "kx_form_def",
                "kx_form_field",
                "kx_form_layout",
                "kx_form_version",
                "kx_form_field_binding",
                "kx_form_table_group",
                "kx_form_widget",
                "kx_table_registry",
                "kx_schema_version",
                "kx_dict_type",
                "kx_dict_item",
                "kx_wo_type",
                // 平台横切 V2 / 审计 V5
                "kx_form_data_change",
                "kx_op_log",
                "kx_op_detail",
                // 人员组织 V7
                "kx_org_unit",
                "kx_crew_tree",
                "kx_person",
                "kx_role",
                // 流程域 V9
                "kx_process_def",
                "kx_flow_execution",
                "kx_node_binding",
                "kx_flow_form_release",
            )

        /** 旧链（合并前）遗留版本号样例：基线必须不认它（这类库按既有口径 drop 重建） */
        private const val LEGACY_CHAIN_ORPHAN_VERSION = "V13__legacy_chain_leftover.sql"

        /** 当前链 12 个脚本的 version 字段原值（旧 runner 记的是文件名） */
        private val LEGACY_APPLIED_VERSIONS =
            listOf(
                "V1__design_modeling.sql",
                "V2__platform_core.sql",
                "V3__runtime_work_order.sql",
                "V4__dispatch.sql",
                "V5__audit.sql",
                "V6__intake.sql",
                "V7__workforce.sql",
                "V8__sla.sql",
                "V9__flow.sql",
                "V10__message.sql",
                "V900__dev_seed_workforce_demo.sql",
                "V901__dev_seed_demo_forms.sql",
            )
    }

    @TempDir
    lateinit var tempDir: Path

    // ── 用例 ──────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `空库一次建成全链——历史表记账、二次运行零变更、中文注释编码保真`() {
        val db = "it_lq_full"
        freshDatabase(db)
        applyChangelog(db)

        val missing = DOMAIN_SAMPLE_TABLES.filterNot { tableExists(db, it) }
        assertTrue(missing.isEmpty(), "迁移链未建出这些跨域代表表：$missing")

        // 总量下限（ER 文档 §7 账目 = 73 张平台自有表；下限留余量，跌破即链面塌陷）
        val total =
            scalarInt(
                db,
                "SELECT count(*) FROM information_schema.tables " +
                    "WHERE table_schema = 'public' AND table_name ~ '^kx_'",
            )
        assertTrue(total >= 73, "平台表总量异常：$total（ER 文档 §7 账目 = 73 张平台自有表）")

        // 历史表记账：10 段平台 DDL EXECUTED，种子段不记；新库不碰基线 changelog ⇒ 零 MARK_RAN
        // （基线 changelog 由 update 前钩子跑，钩子先查 kx_migration_history 在场才跑 = 新库整体跳过）
        assertEquals(EXECUTED_NO_SEED, executedCount(db))
        assertEquals(0, scalarInt(db, "SELECT count(*) FROM $HISTORY WHERE exectype = 'MARK_RAN'"))
        assertEquals(0, seedHistoryRows(db))
        assertFalse(scalarBoolean(db, "SELECT locked FROM $LOCK"), "changeset 全部应用完，锁必须已释放")

        // 二次运行：零 unrun + 第二轮真跑一遍零新行（旧「二次跳过（幂等）」用例的替代承载）
        assertEquals(0, unrunCount(db), "首轮应用后仍有待应用 changeset")
        applyChangelog(db)
        assertEquals(EXECUTED_NO_SEED, executedCount(db))
        assertEquals(EXECUTED_NO_SEED, scalarInt(db, "SELECT count(*) FROM $HISTORY"))

        // 中文串是落库数据：逐字比对（编码漂移即数据损坏，每 changeset 显式 encoding 的判据）。
        // 取证载体取 V10 的内置模板标题——平台段迁移脚本里没有中文注释语句，模板种子才是同源载体
        assertEquals(
            "流程通知：{{eventType}}",
            scalarText(db, "SELECT title FROM kx_msg_template WHERE template_key = 'tpl-fallback'"),
        )
    }

    @Test
    fun `dev 种子门控——缺省 context 不载不记史，开 dev-seed 后补应用不欠账`() {
        val db = "it_lq_seed"
        freshDatabase(db)
        applyChangelog(db)
        // 缺省态（IT / 生产口径 = context 哨兵 platform）：V900/V901 不应用也不记史——等价旧 dev-seed=false
        assertEquals(0, scalarInt(db, "SELECT count(*) FROM kx_person"))
        assertEquals(EXECUTED_NO_SEED, executedCount(db))
        assertEquals(0, seedHistoryRows(db))

        // 同库后开门控：种子段补应用并记史（旧门控「后开不欠账」语义）
        applyChangelog(db, contexts = SEED_CONTEXT)
        assertEquals(3, scalarInt(db, "SELECT count(*) FROM kx_person"))
        assertEquals(EXECUTED_WITH_SEED, executedCount(db))
        assertEquals(2, seedHistoryRows(db))
        assertEquals(0, unrunCount(db, contexts = SEED_CONTEXT))
    }

    @Test
    fun `contexts 不过滤时空 Contexts 与 null 同形——都会把 dev 种子段一起载进来`() {
        // 本用例钉的是框架语义，不是本仓行为：Liquibase 的「不指定 contexts」= 不过滤，不是「只跑无 context 的」
        // ⇒ spring.liquibase.contexts 缺省值必须是非空哨兵（application.yaml 写 platform），
        //   「干脆不配 = 更安全」的直觉在这里是反的（真库实测：两种形态都载种子）。
        val emptyContexts = "it_lq_ctx_empty"
        val nullContexts = "it_lq_ctx_null"
        freshDatabase(emptyContexts)
        freshDatabase(nullContexts)
        withDatabase(emptyContexts, MASTER, ClassLoaderResourceAccessor()) { liquibase -> liquibase.update(Contexts()) }
        withDatabase(nullContexts, MASTER, ClassLoaderResourceAccessor()) { liquibase ->
            liquibase.update(null as Contexts?, null as LabelExpression?)
        }

        listOf(emptyContexts to "空 Contexts", nullContexts to "null contexts").forEach { (db, label) ->
            assertEquals(EXECUTED_WITH_SEED, executedCount(db), "$label：不过滤时种子段应随主链一起应用")
            assertEquals(2, seedHistoryRows(db), "$label：种子段应记史")
            assertEquals(3, scalarInt(db, "SELECT count(*) FROM kx_person"), "$label：V900 演示人员应落库")
        }
    }

    @Test
    fun `已迁移旧库切 Liquibase——基线归一零重复 DDL，旧链遗留版本不认`() {
        val db = "it_lq_legacy"
        freshDatabase(db)
        // 切换前状态 = 库已全量迁过（含种子），只有旧 runner 的历史表、没有 Liquibase 的痕迹
        applyChangelog(db, contexts = SEED_CONTEXT)
        exec(db, "DROP TABLE $HISTORY", "DROP TABLE $LOCK")
        seedLegacyHistory(db)

        // 切换后的首次启动 = 生产同序：① update 前钩子跑基线归一 ② 正式迁移。两步顺序是契约，反了本用例即红
        applyLegacyBaseline(db)

        // 基线自己先把 12 个已应用版本 + 它自己那行记账写进历史表（列清单含 5.x 改名的 contexts、
        // VARCHAR(10) 的 deployment_id 都在这里真库验过：列名/列宽漂移 = 本步红）
        assertEquals(EXECUTED_WITH_SEED + 1, executedCount(db), "基线应写 12 段归一行 + 自身记账 1 行")
        assertEquals(1, scalarInt(db, "SELECT count(*) FROM $HISTORY WHERE id = '$BASELINE_ID'"))
        // 基线 changeset 自己的记账行归属基线 changelog ⇒ 下次起服它已被记下 = 天然只跑一次
        assertEquals(
            1,
            scalarInt(db, "SELECT count(*) FROM $HISTORY WHERE id = '$BASELINE_ID' AND filename = '$BASELINE'"),
        )
        assertEquals(
            EXECUTED_WITH_SEED,
            scalarInt(db, "SELECT count(*) FROM $HISTORY WHERE deployment_id = 'baseline'"),
        )
        // 归一行替 12 个脚本记史 ⇒ 正式链一趟零待应用 changeset（重放任何脚本即 relation already exists）
        assertEquals(0, unrunCount(db, contexts = SEED_CONTEXT))
        // 种子段的两行来自基线补写（contexts='dev-seed'）：写漏 = V900 被当未应用重放 ⇒ 撞主键
        assertEquals(2, seedHistoryRows(db))
        // 旧链遗留行不认（V13 不在链上，写进 Liquibase 历史会让未来同号脚本被静默跳过）
        assertEquals(0, scalarInt(db, "SELECT count(*) FROM $HISTORY WHERE id = 'V13'"))

        applyChangelog(db, contexts = SEED_CONTEXT)

        // 正式迁移零执行：历史表一行没多、没有 MARK_RAN、V900 没被重放（重放即撞 demo-alice 主键）
        assertEquals(EXECUTED_WITH_SEED + 1, executedCount(db))
        assertEquals(0, scalarInt(db, "SELECT count(*) FROM $HISTORY WHERE exectype = 'MARK_RAN'"))
        assertEquals(3, scalarInt(db, "SELECT count(*) FROM kx_person"))

        // 基线之后进入稳态：再启一次零变更（基线行不带校验和，Liquibase 对空校验和跳过校验）
        assertEquals(0, unrunCount(db, contexts = SEED_CONTEXT))
        applyLegacyBaseline(db)
        applyChangelog(db, contexts = SEED_CONTEXT)
        assertEquals(EXECUTED_WITH_SEED + 1, executedCount(db))
    }

    @Test
    fun `已登记脚本被改即拒——历史表校验和不匹配则失败（只增不改纪律的执行面）`() {
        val db = "it_lq_sum"
        freshDatabase(db)
        applyChangelog(db)
        // 改写 V4 分派域脚本等价于篡改其登记校验和：从 DB 侧篡改同一条校验链，且不必碰工作区文件
        // （md5sum 列宽 = VARCHAR(35)，'8:' + 32 位十六进制 = 34 字符是 Liquibase 校验和的原生长度）
        exec(db, "UPDATE $HISTORY SET md5sum = '8:00000000000000000000000000000000' WHERE id = 'V4'")

        val failure = assertThrows(LiquibaseException::class.java) { applyChangelog(db) }
        val trace = generateSequence<Throwable>(failure) { it.cause }.joinToString(" | ") { it.message.orEmpty() }
        assertTrue(trace.contains("V4"), "校验和异常未指向被改的 changeset：$trace")
        // 拒在应用前的校验，不是半途而废：历史表一行没动
        assertEquals(EXECUTED_NO_SEED, executedCount(db))
    }

    @Test
    fun `单 changeset 单事务——半途失败整体回滚且不记史`() {
        val db = "it_lq_tx"
        freshDatabase(db)
        // 三条独立语句同属一个 changeset：拆不出「第一条已落库、第二条失败」的半应用态
        val changelog = tempDir.resolve("probe.changelog.yaml")
        Files.writeString(
            changelog,
            """
            databaseChangeLog:
              - changeSet:
                  id: V1
                  author: kortex
                  changes:
                    - sql: CREATE TABLE it_tx_probe (id int)
                    - sql: INSERT INTO it_tx_probe (id) VALUES (1)
                    - sql: INSERT INTO it_tx_probe (id) VALUES ('非整数——必炸')

            """.trimIndent(),
        )

        val failure =
            assertThrows(LiquibaseException::class.java) {
                applyChangelog(db, changelog = "probe.changelog.yaml", accessor = DirectoryResourceAccessor(tempDir))
            }
        val trace = generateSequence<Throwable>(failure) { it.cause }.joinToString(" | ") { it.message.orEmpty() }
        assertTrue(trace.isNotBlank(), "失败必须带原因：$failure")
        assertFalse(tableExists(db, "it_tx_probe"), "changeset 半途失败却留下半应用对象——单事务语义失效")
        assertEquals(0, scalarInt(db, "SELECT count(*) FROM $HISTORY"), "失败的 changeset 不得记史")
    }

    // ── Liquibase 驱动面 ──────────────────────────────────────────────────────────────────────────

    /** 真跑一次 update（默认全链 changelog + classpath 资源面；历史表名与 contexts 缺省值均与生产同口径） */
    private fun applyChangelog(
        database: String,
        contexts: String = DEFAULT_CONTEXT,
        changelog: String = MASTER,
        accessor: ResourceAccessor = ClassLoaderResourceAccessor(),
    ) {
        withDatabase(database, changelog, accessor) { liquibase -> liquibase.update(Contexts(contexts)) }
    }

    /**
     * 旧库归一 changelog——生产里由 Boot 的 `Customizer<Liquibase>` 钩子在正式 update **之前**用另一条
     * 连接跑完（`LiquibaseLegacyHistoryConfiguration`）；本类的连接本来就一次一用，故同序显式调用即同形。
     * 顺序是契约：基线跑在正式 update 之后 = 已迁移库照样从 V1 重放（类头注 ①）。
     */
    private fun applyLegacyBaseline(database: String) {
        withDatabase(database, BASELINE, ClassLoaderResourceAccessor()) { liquibase -> liquibase.update(Contexts()) }
    }

    /** 当前 contexts 下仍需应用的 changeset 数（0 = 稳态，幂等判据） */
    private fun unrunCount(
        database: String,
        contexts: String = DEFAULT_CONTEXT,
    ): Int = withDatabase(database, MASTER, ClassLoaderResourceAccessor()) { it.listUnrunChangeSets(Contexts(contexts)).size }

    private fun <R> withDatabase(
        database: String,
        changelog: String,
        accessor: ResourceAccessor,
        block: (Liquibase) -> R,
    ): R =
        connection(database).use { conn ->
            val db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(conn))
            // 历史表名与生产同口径（application.yaml 的 spring.liquibase.database-change-log-table 两键）
            db.setDatabaseChangeLogTableName(HISTORY)
            db.setDatabaseChangeLogLockTableName(LOCK)
            Liquibase(changelog, accessor, db).use { liquibase -> block(liquibase) }
        }

    // ── 库面夹具 ──────────────────────────────────────────────────────────────────────────────────

    /** 一场景一干净库：同容器多库，场景间零串扰（容器只起一次） */
    private fun freshDatabase(database: String) {
        connection(postgres.databaseName).use { admin ->
            admin.createStatement().use { it.execute("DROP DATABASE IF EXISTS $database WITH (FORCE)") }
            admin.createStatement().use { it.execute("CREATE DATABASE $database") }
        }
    }

    /** 造旧通道痕迹：旧 runner 的历史表 + 已应用版本行（DDL 逐字承旧 `ensureHistoryTable`） */
    private fun seedLegacyHistory(database: String) {
        exec(
            database,
            "CREATE TABLE kx_migration_history (" +
                "version VARCHAR(128) PRIMARY KEY, " +
                "checksum VARCHAR(64) NOT NULL, " +
                "applied_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)",
        )
        val rows = LEGACY_APPLIED_VERSIONS + LEGACY_CHAIN_ORPHAN_VERSION
        connection(database).use { conn ->
            conn
                .prepareStatement(
                    "INSERT INTO kx_migration_history (version, checksum, applied_at) " +
                        "VALUES (?, ?, CURRENT_TIMESTAMP - (? * INTERVAL '1 minute'))",
                ).use { ps ->
                    rows.forEachIndexed { index, version ->
                        ps.setString(1, version)
                        ps.setString(2, index.toString(16).padStart(64, '0'))
                        ps.setInt(3, rows.size - index)
                        ps.addBatch()
                    }
                    ps.executeBatch()
                }
        }
    }

    private fun connection(database: String): Connection =
        DriverManager.getConnection(
            "jdbc:postgresql://${postgres.host}:${postgres.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)}/$database",
            postgres.username,
            postgres.password,
        )

    private fun exec(
        database: String,
        vararg statements: String,
    ) {
        connection(database).use { conn ->
            statements.forEach { statement -> conn.createStatement().use { it.execute(statement) } }
        }
    }

    private fun executedCount(database: String): Int = scalarInt(database, "SELECT count(*) FROM $HISTORY WHERE exectype = 'EXECUTED'")

    /** 种子段记史行数（列名 = Liquibase 5.x 的复数 contexts） */
    private fun seedHistoryRows(database: String): Int =
        scalarInt(database, "SELECT count(*) FROM $HISTORY WHERE contexts = '$SEED_CONTEXT'")

    private fun tableExists(
        database: String,
        table: String,
    ): Boolean =
        scalarInt(
            database,
            "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name = '$table'",
        ) > 0

    private fun scalarInt(
        database: String,
        sql: String,
    ): Int = scalar(database, sql) { rs -> rs.getInt(1) }

    private fun scalarBoolean(
        database: String,
        sql: String,
    ): Boolean = scalar(database, sql) { rs -> rs.getBoolean(1) }

    private fun scalarText(
        database: String,
        sql: String,
    ): String? = scalar(database, sql) { rs -> rs.getString(1) }

    private fun <T> scalar(
        database: String,
        sql: String,
        read: (ResultSet) -> T,
    ): T =
        connection(database).use { conn ->
            conn.createStatement().use { statement ->
                statement.executeQuery(sql).use { rs ->
                    assertTrue(rs.next(), "查询无行：$sql")
                    read(rs)
                }
            }
        }
}
