package dev.yidafu.kortex

import java.sql.Connection
import java.sql.DriverManager
import javax.sql.DataSource
import liquibase.Contexts
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/*
 * 已迁移旧库首次起服（2026-12-11 Liquibase 切换批的落地面 IT）。
 *
 * 装的是生产切换时的真实一条链，不是它的替身：
 *   ① 容器起来后用 Liquibase 把全链真建一遍（含 dev 种子段 ⇒ 库里有 V900/V901 的数据）；
 *   ② 抹掉 Liquibase 的两张表，换成旧 runner 的历史表 kx_migration_history（12 行已应用版本）
 *      ⇒ 此刻库的形态 = 「切换前由旧 runner 迁完的开发库」；
 *   ③ @SpringBootTest 起服：LiquibaseLegacyHistoryConfiguration 注册给 Boot 的 Customizer<Liquibase>
 *      钩子在正式 update 之前跑归一 changelog ⇒ 12 段脚本全部被判已应用 ⇒ 上下文正常起来。
 *
 * 为什么值得单开一个 Spring 装配面（真库行为 LiquibaseMigrationIT 已覆盖）：它钉的是**接线**——
 * 那个钩子到底有没有被 spring-boot-liquibase 接上、回调点是不是在 update 之前。钩子没接上或跑在
 * 之后 = 正式链从 V1 重放 = relation already exists = 上下文起不来 = 本类整条红（起不来即红，
 * 不靠断言兜），正是「旧库升级即炸」这条运维事故的机器替身。
 *
 * contexts 刻意不配 = 吃 application.yaml 的缺省哨兵 platform：生产 profile 的形态。
 */
@Testcontainers
@SpringBootTest(
    properties = [
        "kortex.crypto.key=it-crypto-key-0123456789abcdef",
    ],
)
class LiquibaseCutoverBootIT {
    companion object {
        @Container
        @ServiceConnection
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:19-alpine")

        private const val MASTER = "migrations/db.changelog-master.yaml"
        private const val HISTORY = "kx_database_changelog"
        private const val LOCK = "kx_database_changelog_lock"
        private const val BASELINE_ID = "baseline-legacy-kx-migration-history"
        private const val SEED_CONTEXT = "dev-seed"

        /** 旧 runner 历史表里该有 12 行（记的是文件名）；链上多出第 13 段而这里没跟上时会显式红 */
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

        /** 真身 URL：不用 postgres.jdbcUrl，那是 Testcontainers 驱动代理 URL（jdbc:tc:…），
         *  裸 DriverManager 拿到它会去另起一个容器 ⇒ 夹具打在别的库上 */
        private fun jdbcUrl(): String =
            "jdbc:postgresql://${postgres.host}:${postgres.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)}" +
                "/${postgres.databaseName}"

        private fun <R> withConnection(block: (Connection) -> R): R =
            DriverManager.getConnection(jdbcUrl(), postgres.username, postgres.password).use { block(it) }

        /** 造「切换前」的库形态：全链建起来 ⇒ 抹掉 Liquibase 痕迹 ⇒ 换成旧 runner 的历史表 */
        private fun legacyMigratedDatabase() {
            // ① 全链真建一遍（含 dev 种子段）。连接交给 Liquibase 自己关——Liquibase.close() 会连带关掉
            //    它拿到的那条 JDBC 连接，与后面的清场共用一条连接 = 「This connection has been closed」
            withConnection { conn ->
                // 表名必须与 app 的 spring.liquibase.database-change-log-table 同名：
                // 用 Liquibase 缺省名建 = 起服时它从零开始 = 夹具假了（归一断言也就无从谈起）
                val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(conn))
                database.databaseChangeLogTableName = HISTORY
                database.databaseChangeLogLockTableName = LOCK
                Liquibase(MASTER, ClassLoaderResourceAccessor(), database)
                    .use { liquibase -> liquibase.update(Contexts(SEED_CONTEXT)) }
            }

            // ② 抹掉 Liquibase 的两张表 + 造旧 runner 的历史表（12 行已应用版本）
            withConnection { conn ->
                conn.createStatement().use { it.execute("DROP TABLE $HISTORY") }
                conn.createStatement().use { it.execute("DROP TABLE $LOCK") }
                conn
                    .createStatement()
                    .use {
                        it.execute(
                            "CREATE TABLE kx_migration_history (" +
                                "version VARCHAR(128) PRIMARY KEY, " +
                                "checksum VARCHAR(64) NOT NULL, " +
                                "applied_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)",
                        )
                    }
                conn
                    .prepareStatement(
                        "INSERT INTO kx_migration_history (version, checksum, applied_at) " +
                            "VALUES (?, ?, CURRENT_TIMESTAMP - (? * INTERVAL '1 minute'))",
                    ).use { ps ->
                        LEGACY_APPLIED_VERSIONS.forEachIndexed { index, version ->
                            ps.setString(1, version)
                            ps.setString(2, index.toString(16).padStart(64, '0'))
                            ps.setInt(3, LEGACY_APPLIED_VERSIONS.size - index)
                            ps.addBatch()
                        }
                        ps.executeBatch()
                    }
            }
        }

        // 声明序 = 初始化序：这段必须在所有属性之后，否则读 LEGACY_APPLIED_VERSIONS 时它还没赋值。
        // 类初始化早于任何 beforeAll ⇒ 也早于 Spring 上下文刷新（Liquibase 在刷新期跑）——夹具必须
        // 在正式迁移之前就把库变成「旧通道迁完的样子」
        init {
            postgres.start()
            legacyMigratedDatabase()
        }
    }

    @Autowired
    lateinit var dataSource: DataSource

    private fun count(sql: String): Int =
        dataSource.connection.use { conn ->
            conn
                .createStatement()
                .use { st ->
                    st.executeQuery(sql).use { rs ->
                        rs.next()
                        rs.getInt(1)
                    }
                }
        }

    @Test
    fun `旧库首次起服——归一先跑、正式链零执行、种子不重放`() {
        // 12 行归一行（deployment_id 哨兵 = 基线写的）+ 基线 changeset 自己那行 = 13
        assertEquals(12, count("SELECT count(*) FROM $HISTORY WHERE deployment_id = 'baseline'"))
        assertEquals(1, count("SELECT count(*) FROM $HISTORY WHERE id = '$BASELINE_ID'"))
        // 正式链零执行：起服后历史表一行没多（多一行 = 有脚本被重放，首条即 relation already exists）
        assertEquals(13, count("SELECT count(*) FROM $HISTORY"))
        assertEquals(0, count("SELECT count(*) FROM $HISTORY WHERE exectype = 'MARK_RAN'"))
        // V900 非幂等（显式 id 直插）：重放即撞 demo-alice 主键 = 起服失败，能起来不代表没重放
        assertEquals(3, count("SELECT count(*) FROM kx_person"))
        // 旧历史表按口径保留不删（审计轨迹；钩子每次起服都靠它判断「这库切换前迁过」）
        assertEquals(
            1,
            count("SELECT count(*) FROM information_schema.tables WHERE table_name = 'kx_migration_history'"),
        )
    }
}
