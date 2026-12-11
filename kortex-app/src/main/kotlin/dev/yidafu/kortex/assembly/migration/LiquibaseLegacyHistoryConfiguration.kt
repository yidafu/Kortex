package dev.yidafu.kortex.assembly.migration

import java.sql.Connection
import javax.sql.DataSource
import liquibase.Contexts
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.integration.spring.Customizer
import liquibase.resource.ClassLoaderResourceAccessor
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.liquibase.autoconfigure.LiquibaseProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/*
 * 旧 runner 历史 → Liquibase 历史：切换期一次性归一的接线（2026-12-11 Liquibase 切换批）。
 *
 * 做什么：库上还有旧 runner 的历史表 kx_migration_history 时，在 Spring Boot 正式跑
 * `spring.liquibase.change-log` **之前**，先用 `migrations/db.changelog-legacy-baseline.yaml`
 * 把旧历史表里真应用过的版本归一进 Liquibase 历史表 ⇒ 已迁移过的库（本地 kortex2 / E2E 库 /
 * 公司测试库）首次起服零重复 DDL；没有旧表的库（新库）一条 SQL 都不多跑。
 *
 * 为什么是 `Customizer<Liquibase>` 这个钩子（`spring-boot-liquibase` 4.1.2 + liquibase-core 5.0.4 实测）：
 *   `SpringLiquibase.createLiquibase()` 末尾回调本 customizer，之后才 `performUpdate()` ⇒ 这是
 *   「历史表快照被读进内存之前」唯一的框架位点。Liquibase 在开跑时把历史表一次性读入内存，
 *   **同一趟内**新写入的历史行对它不可见（真库实测：基线当正式链首个 changeset 时，它写完 16 行
 *   Liquibase 仍从 V1 重放 ⇒ 已迁移库首条 DDL 即 relation already exists）。所以基线必须在趟外先跑完。
 *
 * 为什么另起一条连接：正式迁移用的那个 Liquibase 对象一旦在本钩子里被用来跑基线，它的历史服务
 * 就会带着「空历史」快照进入随后的 update() ⇒ 基线行同样看不见。用 DataSource 的新连接跑基线，
 * 正式 update 读到的是已含基线行的新快照。
 *
 * 为什么这活儿不是「又一个自建 runner」：本类不解释 SQL、不管顺序、不算校验和、不写记账行——
 * 那些全是 Liquibase 的；本类只回答「这库切换前迁过没有」，并把 Liquibase 自己的 changelog 交给
 * Liquibase 自己跑。归一逻辑（含只认已应用版本、种子段 contexts 打点）全在 YAML 里，可审可测。
 *
 * 幂等与退役：正式跑过一次后，基线 changeset 自己就在历史表里（filename = 基线 changelog）⇒ 之后
 * 每次起服这里都只是一个「没有待应用 changeset」的空跑；旧历史表按口径保留不删（审计轨迹）。
 * 一次性动作因此由 Liquibase 自己的记账保证，不需要额外开关，也不会在将来吞掉新增脚本。
 *
 * 两个注入点为什么是延迟取用：本类在装配根包扫描面上，而装配根的**探针上下文**（如缺省态门禁
 * `DeploymentGateDefaultsTest`）可以排除数据源 / Liquibase 自动配置——直连注入会在探针里
 * 「没有 LiquibaseProperties bean」直接炸掉上下文（真测实测：上下文加载失败 = 整个门禁类红）。
 * `LiquibaseProperties` 由本类自带 `@EnableConfigurationProperties` 兜住（与 Boot 注册的是同一个
 * bean，重复登记幂等）；数据源到真正要跑基线时才取——探针里这个 customizer 永远不会被回调，
 * 而真起服时能回调就说明数据源必在，缺位即抛比静默跳过诚实。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LiquibaseProperties::class)
@ConditionalOnProperty(
    name = ["spring.liquibase.enabled"],
    havingValue = "true",
    matchIfMissing = true,
)
class LiquibaseLegacyHistoryConfiguration(
    private val dataSourceProvider: ObjectProvider<DataSource>,
    private val liquibaseProperties: LiquibaseProperties,
) {
    /**
     * Boot 的 `LiquibaseAutoConfiguration` 只把**这一个** `Customizer<Liquibase>` bean 接到它的
     * SpringLiquibase 上（`CustomizerConfiguration#springLiquibaseCustomizer`），回调点在 update 之前。
     * 传入的 Liquibase 对象刻意不用（见类头注「为什么另起一条连接」）。
     */
    @Bean
    fun legacyHistoryBaselineCustomizer(): Customizer<Liquibase> = Customizer { baselineLegacyHistory() }

    private fun baselineLegacyHistory() {
        if (!legacyHistoryTablePresent()) {
            return
        }
        val historyTable: String? = liquibaseProperties.databaseChangeLogTable
        log.info(
            "检出旧 runner 历史表 {}：先跑 {} 归一并写入 {}，再进正式迁移（同一趟内写入的历史行不可见）",
            LEGACY_HISTORY_TABLE,
            BASELINE_CHANGELOG,
            historyTable?.takeIf { it.isNotBlank() } ?: "Liquibase 缺省历史表",
        )
        dataSource().connection.use { connection -> runBaselineChangelog(connection) }
    }

    /** 取用点才解析数据源（缺位即抛 = 有人关掉了数据源却还期望迁移跑起来，这不该静默过去） */
    private fun dataSource(): DataSource = dataSourceProvider.getObject()

    /** to_regclass 走 search_path ⇒ 与旧 runner 建表时同口径；表不在 = 新库 = 本钩子整体跳过 */
    private fun legacyHistoryTablePresent(): Boolean =
        dataSource().connection.use { connection ->
            connection
                .createStatement()
                .use { statement ->
                    statement
                        .executeQuery("SELECT to_regclass('$LEGACY_HISTORY_TABLE') IS NOT NULL")
                        .use { rs -> rs.next() && rs.getBoolean(1) }
                }
        }

    private fun runBaselineChangelog(connection: Connection) {
        val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
        // 历史表名与正式迁移同源：读 Boot 绑好的 LiquibaseProperties，不在这里重复一遍字面量。
        // 显式 String? = 没配这两项时照 Liquibase 缺省名走，不 NPE
        val historyTable: String? = liquibaseProperties.databaseChangeLogTable
        val lockTable: String? = liquibaseProperties.databaseChangeLogLockTable
        historyTable?.takeIf { it.isNotBlank() }?.let { database.databaseChangeLogTableName = it }
        lockTable?.takeIf { it.isNotBlank() }?.let { database.databaseChangeLogLockTableName = it }
        Liquibase(BASELINE_CHANGELOG, ClassLoaderResourceAccessor(), database)
            .use { liquibase -> liquibase.update(Contexts()) }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(LiquibaseLegacyHistoryConfiguration::class.java)

        /** 旧薄 runner 的历史表（AGENTS 迁移段：切换后保留不删，只作审计轨迹） */
        private const val LEGACY_HISTORY_TABLE = "kx_migration_history"

        /** 归一 changelog（与本文件同仓同目录资源，语义与硬编码版本清单都在它的头注里） */
        private const val BASELINE_CHANGELOG = "migrations/db.changelog-legacy-baseline.yaml"

        init {
            // 遥测外呼缺省关（与 application.yaml 的 spring.liquibase.analytics-enabled: false 同口径）。
            // 那条配置由 SpringLiquibase 施加在它自己创建的 Database/Scope 上，本类的归一跑用的是另一条
            // 连接与另一个 Scope ⇒ 靠全局配置项兜住，不给内网部署留第二条可能的出路口。
            System.setProperty("liquibase.analytics.enabled", "false")
        }
    }
}
