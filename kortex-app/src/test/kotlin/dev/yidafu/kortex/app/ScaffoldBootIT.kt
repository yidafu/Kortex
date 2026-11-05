package dev.yidafu.kortex.app

import javax.sql.DataSource
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import kotlin.test.assertTrue

/**
 * 空脚手架装配 IT：Boot 4.1 + Kotlin 2.4 + Exposed 1.6 starter + VT + 迁移 runner（0 脚本）+ PG 真库
 * 全链走通。域端点 IT 随首个域落码补齐。
 *
 * 注：actuator health 探针已移除——Jackson 全排除后 HealthComponent 非 @Serializable 无 converter
 * 可写（500，IT 实证），actuator 暂缓引入待观测面落码裁定。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class ScaffoldBootIT {
    companion object {
        // 镜像短名 postgres:19-alpine：本地经 daocloud 镜像源拉 18-alpine 占位后 tag（GA 2026-11-19 后切真 19）
        @Container
        @ServiceConnection
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:19-alpine")
    }

    @Autowired
    lateinit var dataSource: DataSource

    @Test
    fun `应用装配且数据源连通`() {
        dataSource.connection.use { connection ->
            connection
                .prepareStatement("SELECT 1")
                .use { ps ->
                    ps.executeQuery().use { rs -> assertTrue(rs.next()) }
                }
        }
    }
}
