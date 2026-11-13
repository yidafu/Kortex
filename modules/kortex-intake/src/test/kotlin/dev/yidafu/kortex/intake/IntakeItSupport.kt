package dev.yidafu.kortex.intake

import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.web.GlobalExceptionHandler
import dev.yidafu.kortex.common.web.KortexWebConfiguration
import dev.yidafu.kortex.intake.core.credential.IntakeCredentialService
import dev.yidafu.kortex.intake.core.idempotency.IdempotencyAspect
import dev.yidafu.kortex.intake.core.idempotency.IdempotencyCleanupJob
import dev.yidafu.kortex.intake.core.idempotency.IdempotencyPortImpl
import dev.yidafu.kortex.intake.domain.repository.IntakeCredentialRepository
import dev.yidafu.kortex.intake.domain.repository.IntakeIdempotencyRepository
import dev.yidafu.kortex.intake.infra.auth.IntakeAuthConfiguration
import dev.yidafu.kortex.intake.infra.auth.OpenEchoController
import dev.yidafu.kortex.intake.web.admin.IntakeCredentialController
import java.sql.Connection
import javax.sql.DataSource
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/*
 * IT 共享装配（I1/I2 三条 IT 同 JVM 复用单一 Spring 上下文与单一 PG 容器——TestContext 缓存
 * 命中键 = 同 classes + 同 webEnvironment + 同 properties；三个独立上下文 × 双 Tomcat 实测
 * 叠加 OOM，收敛后内存面与单 IT 等价）。
 */

/** 共享 PG 容器（JVM 级单例——三 IT 复用同库，跨类数据残留由测试按 appKey/idemKey 锚定断言） */
object IntakePg {
    val pg: PostgreSQLContainer<*> by lazy {
        PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine")).apply { start() }
    }
}

/** CONFIG 留痕采集（共享实例——断言按 appKey 过滤锚定，不依赖类执行序） */
class RecordingAuditRecorder : AuditRecorder {
    val entries = mutableListOf<AuditEntry>()

    override fun record(entry: AuditEntry) {
        entries += entry
    }
}

/** 建表 = V3 + V9 迁移真身（平台幂等表 + 凭证表——测试上下文同源引用） */
class IntakeSchemaBoot(
    private val ds: DataSource,
) {
    fun createAll() {
        val sql =
            listOf("V3__platform_core.sql", "V9__intake.sql").joinToString("\n") {
                IntakeSchemaBoot::class.java.classLoader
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
        ds.connection.use { conn: Connection ->
            conn.autoCommit = true
            conn.createStatement().use { stmt -> statements.forEach { stmt.execute(it) } }
        }
    }
}

/** IT 统一应用装配（I1 管理面 + 验签链 + I2 幂等底座全量组件；RANDOM_PORT 真服务器） */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
@EnableTransactionManagement
@Import(
    IntakeCredentialService::class,
    IntakeCredentialController::class,
    IntakeCredentialRepository::class,
    IntakeIdempotencyRepository::class,
    IdempotencyPortImpl::class,
    IdempotencyAspect::class,
    IdempotencyCleanupJob::class,
    IntakeAuthConfiguration::class,
    KortexWebConfiguration::class,
    GlobalExceptionHandler::class,
    OpenEchoController::class,
)
class IntakeItCfg {
    @Bean
    fun dataSource(): DataSource =
        PGSimpleDataSource().apply {
            setURL(IntakePg.pg.jdbcUrl)
            user = IntakePg.pg.username
            password = IntakePg.pg.password
        }

    @Bean
    fun auditRecorder(): RecordingAuditRecorder = RecordingAuditRecorder()

    @Bean
    fun schemaBoot(ds: DataSource): IntakeSchemaBoot = IntakeSchemaBoot(ds).apply { createAll() }
}
