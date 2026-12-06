package dev.yidafu.kortex.common.migration

import java.security.MessageDigest
import java.sql.Connection
import javax.sql.DataSource
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.core.io.Resource
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.springframework.stereotype.Component

/** 迁移配置（kortex.migration.*） */
@ConfigurationProperties(prefix = "kortex.migration")
data class MigrationProperties(
    /** 关闭仅限显式豁免（特殊测试装配）；正常运行恒开——平台表变迁唯一通道 */
    var enabled: Boolean = true,
    /** SQL 脚本资源目录；文件名 = 版本号（V{n}__{desc}.sql 升序应用） */
    var locations: String = "classpath:migrations",
    /**
     * dev 演示种子门控（W4 落位，人员组织域核心设计 §5 尾段）：缺省 false——文件名描述段以
     * `dev_seed_` 起头的种子脚本被跳过（不应用、不记历史表，后开不欠账）；true 时随正常序应用。
     * 生产/IT 恒关（不配置即缺省）。
     */
    var devSeed: Boolean = false,
)

/**
 * Exposed Migrations 自建薄 runner（2026-11-05 裁定，取代 Liquibase）。
 *
 * 官方 exposed-migration 只做 Table 对象 diff → SQL 脚本生成（MigrationUtils，dev/CI 对 live PG
 * 执行，产物人工审核入库），**无执行器/历史表/回滚**——本 runner 补执行侧：
 * 启动时按文件名升序应用 classpath:migrations 目录全部 .sql 脚本，历史表记（版本 + sha256 校验和），
 * 已应用脚本被修改即 fail-fast（迁移文件只增不改）；DDL 只增不删（表单驱动建表规则 4 同源约束），
 * 回滚 SQL 随迁移人工归档不自动执行。
 *
 * 与 Exposed 运行时的衔接：迁移在 Exposed 首个事务建立 Database 元数据之前完成（ApplicationRunner
 * 早于任何请求），无陈旧 schema 缓存问题；dev 期手改库结构后跑迁移需 `db.dialectMetadata.resetCaches()`
 * （AGENTS.md 环境坑，MigrationUtils diff 流程配套）。
 *
 * 事务语义：autoCommit=false 下单文件单事务——脚本半途失败，close 时未提交事务由 PG 整体回滚，
 * 不留半应用版本（JDBC close 回滚语义，无需显式 catch/rollback 分支）。
 */
@Component
@org.springframework.core.annotation.Order(0) // runner 族首位（FlowApprovalSeed 等依赖迁移先行——字典序默认乱序实证坑）
class MigrationRunner(
    private val properties: MigrationProperties,
    private val dataSource: DataSource,
) : ApplicationRunner {
    private val log = LoggerFactory.getLogger(MigrationRunner::class.java)

    override fun run(args: ApplicationArguments) {
        if (!properties.enabled) {
            log.info("migration runner disabled by config")
            return
        }
        val resources =
            PathMatchingResourcePatternResolver()
                .getResources("${properties.locations}/*.sql")
                // dev 种子门控（W4）：缺省关——dev_seed_ 段脚本跳过（不应用不记历史，后开不欠账）
                .filter { properties.devSeed || !isDevSeedScript(it.filename.orEmpty()) }
                // 版本号数值序（V2 < V10）——字典序在双位数版本号下会把 V10/V11 排到 V2 前
                // （2026-11-13 C2 批 V10 起实测踩中）；无版本段文件保底按文件名字典序
                .sortedWith(compareBy({ versionNumberOf(it.filename.orEmpty()) }, { it.filename.orEmpty() }))

        dataSource.connection.use { connection ->
            ensureHistoryTable(connection)
            connection.autoCommit = false
            for (resource in resources) {
                applyScript(connection, resource)
            }
        }
        log.info("migration runner done: {} scripts verified/applied", resources.size)
    }

    private fun applyScript(
        connection: Connection,
        resource: Resource,
    ) {
        val version = requireNotNull(resource.filename) { "migration resource without filename" }
        val script = resource.inputStream.readBytes().decodeToString()
        val checksum = sha256(script)
        val applied = appliedChecksum(connection, version)
        when {
            applied == null -> {
                connection.createStatement().use { statement -> statement.execute(script) }
                connection.prepareStatement(INSERT_HISTORY).use { ps ->
                    ps.setString(1, version)
                    ps.setString(2, checksum)
                    ps.executeUpdate()
                }
                connection.commit()
                log.info("migration applied: {} ({})", version, checksum.take(CHECKSUM_LOG_LEN))
            }

            applied != checksum -> {
                error(
                    "migration checksum mismatch: $version 已应用脚本被修改——迁移文件只增不改，" +
                        "结构变更随 Exposed Migrations diff 生成新版本脚本",
                )
            }
        }
    }

    private fun ensureHistoryTable(connection: Connection) {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE IF NOT EXISTS kx_migration_history (
                    version VARCHAR(128) PRIMARY KEY,
                    checksum VARCHAR(64) NOT NULL,
                    applied_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """.trimIndent(),
            )
        }
    }

    private fun appliedChecksum(
        connection: Connection,
        version: String,
    ): String? =
        connection
            .prepareStatement("SELECT checksum FROM kx_migration_history WHERE version = ?")
            .use { ps ->
                ps.setString(1, version)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
            }

    private fun sha256(content: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(content.toByteArray())
            // Byte 有符号：负字节 must mask 0xFF 再转十六进制（直接 toString(16) 出 "-xx" 假和）
            .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(HEX_PAD_WIDTH, '0') }

    private companion object {
        const val INSERT_HISTORY = "INSERT INTO kx_migration_history (version, checksum) VALUES (?, ?)"

        /** 字节十六进制两位对齐宽度 */
        const val HEX_PAD_WIDTH = 2

        /** 日志里只露校验和前缀（可辨识即可） */
        const val CHECKSUM_LOG_LEN = 12
    }
}

/** 文件名版本号提取（V12__x.sql → 12；无 V 前缀版本段 → Long.MAX 保底字典序殿后） */
internal fun versionNumberOf(filename: String): Long = filename.substringBefore("__").removePrefix("V").toLongOrNull() ?: Long.MAX_VALUE

/** dev 种子脚本判定：描述段以 `dev_seed_` 起头（V13__dev_seed_demo.sql；§5 尾段文件名约定） */
internal fun isDevSeedScript(filename: String): Boolean = filename.substringAfter("__", "").startsWith(DEV_SEED_MARKER)

/** dev 种子文件名描述段标记（门控跳过判定，MigrationProperties.devSeed 注记） */
private const val DEV_SEED_MARKER = "dev_seed_"
