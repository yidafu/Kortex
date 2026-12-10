package dev.yidafu.kortex.common.migration

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.PrintWriter
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.util.logging.Logger
import javax.sql.DataSource
import kotlin.io.path.writeText
import org.springframework.boot.DefaultApplicationArguments
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/*
 * 迁移执行序回归锚（P0 缺陷已修 + 回归锚挂账——缺口收口批落位，
 * 2026-11-14）：字典序在双位数版本号下把 V10/V11 排到 V2 前（2026-11-13 C2 批实测踩中——V11 ALTER
 * kx_outbox_event 先于建表的 V3 执行必炸）。本 IT 以「V10 依赖 V2 产物」构造使字典序必炸、数值序必绿；
 * 二次启动跳过与 checksum 篡改 fail-fast（已应用跳过 / 篡改两行）同文件收口。
 *
 * 容器夹具 = 伴生单例（一次启动，全族共用）：`afterSpec` 停 + JVM 关闭钩子兜底——
 * 宿主编排下 Ryuk 随 `TESTCONTAINERS_RYUK_DISABLED` 关闭，容器回收只能由本类自己负责。
 */
class MigrationRunnerOrderIT : FunSpec() {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        init {
            Runtime
                .getRuntime()
                .addShutdownHook(
                    Thread {
                        if (pg.isRunning) {
                            pg.stop()
                        }
                    },
                )
        }
    }

    init {
        if (!pg.isRunning) {
            pg.start()
        }
        afterSpec {
            if (pg.isRunning) {
                pg.stop()
            }
        }

        test("双位数版本数值序回归锚——V10 晚于 V2 应用且历史表三行在记") {
            val dir = Files.createTempDirectory("k2-migration-order")
            // 字典序 = V1 → V10 → V2：V10 对 V2 产物（列 b）ALTER TYPE 必炸；数值序 = V1 → V2 → V10 全绿
            dir.resolve("V1__order_create.sql").writeText("CREATE TABLE order_probe (a INT)")
            dir.resolve("V2__order_base.sql").writeText("ALTER TABLE order_probe ADD COLUMN b INT")
            dir.resolve("V10__order_after.sql").writeText("ALTER TABLE order_probe ALTER COLUMN b TYPE BIGINT")
            runner(dir).run(DefaultApplicationArguments())

            dataSource().connection.use { connection ->
                // 数值序证明：列 b 已存在且被 V10 改型为 bigint（任一先序错乱即炸）
                connection
                    .prepareStatement(
                        "SELECT data_type FROM information_schema.columns WHERE table_name = 'order_probe' AND column_name = 'b'",
                    ).use { ps ->
                        ps.executeQuery().use { rs ->
                            rs.next().shouldBe(true, "列 b 在库（V2 先于 V10 应用）")
                            rs.getString(1).shouldBe("bigint", "V10 已应用（ALTER TYPE 生效）")
                        }
                    }
                connection
                    .prepareStatement("SELECT version FROM kx_migration_history WHERE version LIKE '%order_%'")
                    .use { ps ->
                        ps.executeQuery().use { rs ->
                            val versions = generateSequence { if (rs.next()) rs.getString(1) else null }.toList()
                            versions.toSet() shouldBe
                                setOf(
                                    "V1__order_create.sql",
                                    "V2__order_base.sql",
                                    "V10__order_after.sql",
                                )
                        }
                    }
            }
        }

        test("二次启动零重复执行——已应用脚本按 checksum 跳过") {
            val dir = Files.createTempDirectory("k2-migration-replay")
            dir.resolve("V1__replay_create.sql").writeText("CREATE TABLE replay_probe (a INT)")
            runner(dir).run(DefaultApplicationArguments())
            runner(dir).run(DefaultApplicationArguments())

            dataSource().connection.use { connection ->
                connection
                    .prepareStatement("SELECT COUNT(*) FROM kx_migration_history WHERE version = 'V1__replay_create.sql'")
                    .use { ps ->
                        ps.executeQuery().use { rs ->
                            rs.next()
                            rs.getInt(1) shouldBe 1 // 二次启动零重复执行——历史行仍一行
                        }
                    }
            }
        }

        test("已应用脚本篡改 fail-fast——checksum 失配即 error 且文案含版本号") {
            val dir = Files.createTempDirectory("k2-migration-tamper")
            val script = dir.resolve("V1__tamper_create.sql")
            script.writeText("CREATE TABLE tamper_probe (a INT)")
            runner(dir).run(DefaultApplicationArguments())

            script.writeText("CREATE TABLE tamper_probe (a INT, b INT)")
            val ex =
                shouldThrow<IllegalStateException> {
                    runner(dir).run(DefaultApplicationArguments())
                }
            withClue("文案含 checksum mismatch") {
                requireNotNull(ex.message) shouldContain "checksum mismatch"
            }
            withClue("文案含版本号") {
                requireNotNull(ex.message) shouldContain "V1__tamper_create.sql"
            }
        }

        test("enabled=false 显式豁免——跳过应用不落任何产物") {
            val dir = Files.createTempDirectory("k2-migration-exempt")
            dir.resolve("V1__exempt_create.sql").writeText("CREATE TABLE exempt_probe (a INT)")
            MigrationRunner(
                MigrationProperties().apply {
                    enabled = false
                    locations = "file:${dir.toAbsolutePath()}"
                },
                dataSource(),
            ).run(DefaultApplicationArguments())

            dataSource().connection.use { connection ->
                connection
                    .prepareStatement("SELECT to_regclass('exempt_probe') IS NULL")
                    .use { ps ->
                        ps.executeQuery().use { rs ->
                            rs.next()
                            rs.getBoolean(1).shouldBe(true, "豁免期脚本不应用——产物表缺席")
                        }
                    }
            }
        }

        test("半途失败单文件回滚——同文件已执行语句随事务消亡且历史表无该版本行") {
            val dir = Files.createTempDirectory("k2-migration-rollback")
            dir.resolve("V1__rollback_ok.sql").writeText("CREATE TABLE rollback_probe (a INT)")
            // 双语句构造半途：CREATE 成功 + INSERT 炸——单文件单事务下 CREATE 必须随回滚消亡
            dir
                .resolve("V2__rollback_bad.sql")
                .writeText("CREATE TABLE partial_probe (a INT)\nINSERT INTO missing_table_x VALUES (1)")
            // 登记（作弊审查）：本行 shouldThrow<Exception> 面过宽——生产抛点为 MigrationRunner.kt:87 的裸
            // statement.execute（零 catch 零包装），唯一可达型本是 java.sql.SQLException（PSQLException 子类），
            // 但收紧类型属新增期望值 → 只登记；回滚面由下方两处断言承载
            shouldThrow<Exception> { runner(dir).run(DefaultApplicationArguments()) }

            dataSource().connection.use { connection ->
                connection
                    .prepareStatement("SELECT to_regclass('partial_probe') IS NULL")
                    .use { ps ->
                        ps.executeQuery().use { rs ->
                            rs.next()
                            rs.getBoolean(1).shouldBe(true, "半途产物表随单文件事务回滚消亡")
                        }
                    }
                connection
                    .prepareStatement("SELECT COUNT(*) FROM kx_migration_history WHERE version = 'V2__rollback_bad.sql'")
                    .use { ps ->
                        ps.executeQuery().use { rs ->
                            rs.next()
                            rs.getInt(1) shouldBe 0 // 失败脚本不记历史——修复后可重跑
                        }
                    }
            }
        }

        test("空脚本目录——启动正常零应用") {
            val dir = Files.createTempDirectory("k2-migration-empty")
            val before = migrationHistoryCount()
            runner(dir).run(DefaultApplicationArguments())
            // 显式断言零应用：历史表被建但行数不变（原实现只靠「不炸」通过，是零断言测试）
            migrationHistoryCount()
                .shouldBe(before, "零脚本不得写入任何 kx_migration_history 行")
        }

        test("devSeed 门控开——种子脚本随正常序应用") {
            val dir = Files.createTempDirectory("k2-migration-devseed")
            dir.resolve("V1__dev_seed_probe.sql").writeText("CREATE TABLE devseed_probe (a INT)")
            MigrationRunner(
                MigrationProperties().apply {
                    devSeed = true
                    locations = "file:${dir.toAbsolutePath()}"
                },
                dataSource(),
            ).run(DefaultApplicationArguments())

            dataSource().connection.use { connection ->
                connection
                    .prepareStatement("SELECT to_regclass('devseed_probe') IS NOT NULL")
                    .use { ps ->
                        ps.executeQuery().use { rs ->
                            rs.next()
                            rs.getBoolean(1).shouldBe(true, "门控开——dev_seed_ 脚本随正常序应用")
                        }
                    }
            }
        }
    }

    /** DriverManager 直连 DataSource（迁移面零池化零框架依赖——纯 JDBC 语义锚） */
    private inner class DriverManagerDataSource : DataSource {
        override fun getConnection(): Connection = DriverManager.getConnection(pg.jdbcUrl, pg.username, pg.password)

        override fun getConnection(
            username: String?,
            password: String?,
        ): Connection = getConnection()

        override fun <T : Any> unwrap(iface: Class<T>): T = iface.cast(this)

        override fun isWrapperFor(iface: Class<*>): Boolean = iface.isInstance(this)

        override fun setLogWriter(out: PrintWriter?) = Unit

        override fun getLogWriter(): PrintWriter? = null

        override fun setLoginTimeout(seconds: Int) = Unit

        override fun getLoginTimeout(): Int = 0

        override fun getParentLogger(): Logger = Logger.getGlobal()
    }

    private fun dataSource(): DataSource = DriverManagerDataSource()

    private fun runner(dir: Path): MigrationRunner =
        MigrationRunner(
            MigrationProperties().apply { locations = "file:${dir.toAbsolutePath()}" },
            dataSource(),
        )

    /** 历史表行数（表尚未建时记 0——同容器其它用例已写入的行作为基线，不误判为零应用） */
    private fun migrationHistoryCount(): Int =
        dataSource().connection.use { connection ->
            val exists =
                connection.prepareStatement("SELECT to_regclass('kx_migration_history')").use { ps ->
                    ps.executeQuery().use { rs ->
                        rs.next()
                        rs.getString(1) != null
                    }
                }
            if (!exists) {
                0
            } else {
                connection.prepareStatement("SELECT COUNT(*) FROM kx_migration_history").use { ps ->
                    ps.executeQuery().use { rs ->
                        rs.next()
                        rs.getInt(1)
                    }
                }
            }
        }
}
