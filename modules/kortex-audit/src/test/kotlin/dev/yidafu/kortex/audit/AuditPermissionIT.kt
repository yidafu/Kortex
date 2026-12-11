package dev.yidafu.kortex.audit

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.sql.Statement
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/*
 * A1 双账号权限 IT（测试要点 A1 行——原仓验收 2 权威执行方式承接）：
 * owner（迁移执行账号 = 表 owner）建表 + V5 REVOKE/GRANT 后，以应用角色（LOGIN 运行账号）直连验证——
 * INSERT / SELECT 必成功，UPDATE / DELETE / TRUNCATE 必抛权限异常；单账号开发态（角色缺席 →
 * DO 块建 NOLOGIN 占位）迁移不报错、owner 权限不受 REVOKE 影响（REVOKE 对 owner 不生效——声明位）。
 * 逐用例独立容器（角色生命周期互不污染）。
 *
 * 容器归位（迁移批口径）：本类是纯 Testcontainers IT（无 @SpringBootTest），容器由用例内
 * ``.use { }`` 自带关闭 ⇒ 不引 spec 级钩子，Kotest 迁移只换断言与用例声明；
 * 镜像名（postgres:19-alpine）、连接参数、迁移文件集与执行形态逐字不变。
 */
class AuditPermissionIT :
    FunSpec({
        test("双账号 - 应用角色对三只追加表只增不改不删") {
            PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine")).use { pg ->
                pg.start()
                // 应用运行账号先行预置（双账号部署态：迁移 owner ≠ 运行账号）
                ownerConnection(pg).use { owner ->
                    owner.createStatement().use { stmt ->
                        stmt.execute("CREATE ROLE kortex_app LOGIN PASSWORD 'kortex_app'")
                        stmt.execute("GRANT USAGE ON SCHEMA public TO kortex_app")
                    }
                    runMigrations(owner)
                }

                appConnection(pg).use { app ->
                    app.createStatement().use { stmt ->
                        // INSERT 必成功（identity 发号随表权限，无独立序列授权面）
                        stmt.execute(
                            """
                            INSERT INTO kx_op_log (log_type, op_type, op_result, actor_key, actor_name, actor_source,
                                                   create_by, create_time, update_by, update_time)
                            VALUES ('CONFIG', 'IT_PROBE', 'SUCCESS', 'zhang', 'zhang', 'USER', 'zhang', now(), 'zhang', now())
                            """.trimIndent(),
                        )
                        // SELECT 必成功
                        stmt.executeQuery("SELECT count(*) FROM kx_op_log").use { rs ->
                            rs.next().shouldBeTrue()
                            rs.getLong(1) shouldBe 1L
                        }
                        // UPDATE / DELETE / TRUNCATE 必抛权限异常（只追加数据库层保障）
                        assertPermissionDenied(stmt, "UPDATE kx_op_log SET op_type = 'hack'")
                        assertPermissionDenied(stmt, "DELETE FROM kx_op_log")
                        assertPermissionDenied(stmt, "TRUNCATE TABLE kx_op_log")
                        assertPermissionDenied(stmt, "UPDATE kx_op_detail SET after_value = 'hack'")
                        assertPermissionDenied(stmt, "TRUNCATE TABLE kx_form_data_change")
                    }
                }
            }
        }

        test("单账号开发态 - 角色缺席迁移为声明位不拦截") {
            PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine")).use { pg ->
                pg.start()
                ownerConnection(pg).use { owner ->
                    runMigrations(owner) // DO 块建 NOLOGIN 占位角色——单账号路径不报错

                    // owner 权限不受 REVOKE 影响（REVOKE 对表 owner 不生效——双账号前提）
                    owner.createStatement().use { stmt ->
                        stmt.execute(
                            """
                            INSERT INTO kx_op_log (log_type, op_type, op_result, actor_key, actor_name, actor_source,
                                                   create_by, create_time, update_by, update_time)
                            VALUES ('CONFIG', 'IT_OWNER', 'SUCCESS', 'dev', 'dev', 'USER', 'dev', now(), 'dev', now())
                            """.trimIndent(),
                        )
                        stmt.executeQuery("SELECT count(*) FROM kx_op_log").use { rs ->
                            rs.next().shouldBeTrue()
                            rs.getLong(1) shouldBe 1L
                        }
                        // 占位角色落位断言（NOLOGIN——真运行账号由部署态预置 LOGIN 版先行）
                        stmt.executeQuery("SELECT rolcanlogin FROM pg_roles WHERE rolname = 'kortex_app'").use { rs ->
                            rs.next().shouldBeTrue()
                            rs.getBoolean(1).shouldBeFalse()
                        }
                    }
                }
            }
        }
    })

// ---------- 工具（文件级私有 = 原类成员的等价搬移，不依赖 spec 作用域） ----------

private fun ownerConnection(pg: PostgreSQLContainer<*>): Connection = DriverManager.getConnection(pg.jdbcUrl, pg.username, pg.password)

private fun appConnection(pg: PostgreSQLContainer<*>): Connection = DriverManager.getConnection(pg.jdbcUrl, "kortex_app", "kortex_app")

/** 迁移真身执行（与生产通道 Liquibase `sqlFile splitStatements:false` 同形：整文件单次 execute 多语句——DO $$ 块原样通过） */
private fun runMigrations(owner: Connection) {
    listOf("V2__platform_core.sql", "V5__audit.sql").forEach { name ->
        val sql =
            AuditPermissionIT::class.java.classLoader
                .getResource(name)!!
                .readText()
        owner.createStatement().use { stmt -> stmt.execute(sql) }
    }
}

private fun assertPermissionDenied(
    stmt: Statement,
    sql: String,
) {
    val ex = withClue("应用角色不应有权执行：$sql") { shouldThrow<SQLException> { stmt.execute(sql) } }
    withClue("非权限异常：${ex.message}") {
        (ex.message?.contains("permission denied", ignoreCase = true) == true).shouldBeTrue()
    }
}
