package dev.yidafu.kortex.dispatch.infra

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import javax.sql.DataSource
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/*
 * S1b-0 基建验证 IT（真 PG + **单连接池**）——结论固化（2026-12-06 实证）：
 * Exposed `SpringTransactionManager` 下 PROPAGATION_NESTED **不可用**——manager 层
 * `nestedTransactionAllowed` 缺省 false；放开后 savepoint 路径连接态损坏
 * （ExposedSQLException: Connection is closed，且破坏外层事务）。两层否决 →
 * 候选直取路径的决策行落库走 **同事务 REQUIRED**（零第二连接、外层回滚决策行同亡
 * 无孤儿——DecisionLogger candidateOnly 分支）。完整出箱化（决策行经 kx_outbox_event
 * 异步落库）留 S2。池钳 1 连接：任何需要第二连接的路径在本 IT 必挂死（10s 超时兜底）。
 */

@SpringBootTest(classes = [SpringTxNestedPropagationIT.Cfg::class])
class SpringTxNestedPropagationIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        init {
            pg.start()
        }
    }

    @Autowired
    lateinit var txManager: PlatformTransactionManager

    private object ProbeTable : Table("kx_nested_probe") {
        val k = varchar("k", 32)
    }

    private fun keys(): Set<String> = transaction { ProbeTable.selectAll().map { it[ProbeTable.k] }.toSet() }

    private fun newTemplate(propagation: Int): TransactionTemplate =
        TransactionTemplate(txManager).apply {
            propagationBehavior = propagation
            timeout = 10 // 单连接池下内层误取第二连接会挂死——超时兜底让测试快速红
        }

    @Test
    fun `NESTED 两层否决实证 manager 缺省关闭且放开后连接态损坏`() {
        // 放开 manager 开关后（Cfg 后处理器已置 true）savepoint 路径仍损坏——一次性自弃外层
        // 事务内尝试，必炸即实证；随后新事务确认连接池可恢复、无脏残留
        val discardable = newTemplate(TransactionTemplate.PROPAGATION_REQUIRED)
        val attempt =
            runCatching {
                discardable.execute {
                    transaction {
                        ProbeTable.insert { it[k] = "probe-a" }
                    }
                    val nestedTx = newTemplate(TransactionTemplate.PROPAGATION_NESTED)
                    nestedTx.execute {
                        transaction {
                            ProbeTable.insert { it[k] = "inner-b" }
                        }
                        error("内层毒丸")
                    }
                }
            }
        assertTrue(attempt.isFailure, "NESTED 竟跑通——savepoint 语义成立，需重评 (A)")
        // 新事务可用（连接池从损坏态恢复）且内层写入无残留（probe-a 随自弃外层回滚）
        assertTrue(keys().isEmpty())
    }

    @Test
    fun `同事务 REQUIRED 内层写入外层同事务可见并同事务提交`() {
        val outerTx = newTemplate(TransactionTemplate.PROPAGATION_REQUIRED)
        val requiredTx = newTemplate(TransactionTemplate.PROPAGATION_REQUIRED)
        outerTx.execute {
            transaction {
                ProbeTable.insert { it[k] = "outer-2" }
            }
            requiredTx.execute {
                transaction {
                    ProbeTable.insert { it[k] = "inner-2" }
                }
            }
            // 同事务可见性：外层未提交即读得到内层写入（第二连接则读不到）
            assertEquals(
                setOf("outer-2", "inner-2"),
                transaction { ProbeTable.selectAll().map { it[ProbeTable.k] }.toSet() },
            )
        }
        assertEquals(setOf("outer-2", "inner-2"), keys()) // 双写同事务提交
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    class Cfg {
        /** 放开 manager 层 NESTED 开关（Exposed 自动装配缺省 false）——savepoint 机制是否真支持由用例实证 */
        @Bean
        fun nestedAllowedPostProcessor(): BeanPostProcessor =
            object : BeanPostProcessor {
                override fun postProcessAfterInitialization(
                    bean: Any,
                    beanName: String,
                ): Any {
                    if (bean is AbstractPlatformTransactionManager) {
                        bean.setNestedTransactionAllowed(true)
                    }
                    return bean
                }
            }

        @Bean
        fun dataSource(): DataSource =
            HikariDataSource(
                HikariConfig().apply {
                    jdbcUrl = pg.jdbcUrl
                    username = pg.username
                    password = pg.password
                    maximumPoolSize = 1 // 决定性钳制：同连接语义才可能跑通
                    poolName = "nested-probe"
                },
            ).also { ds ->
                // 探针表（BOOT 建表；DataSource 单 bean——Exposed 自动装配要求唯一候选）
                ds.connection.use { conn ->
                    conn.autoCommit = true
                    conn.createStatement().use {
                        it.execute("CREATE TABLE IF NOT EXISTS kx_nested_probe (k varchar(32))")
                        it.execute("DELETE FROM kx_nested_probe")
                    }
                }
            }
    }
}
