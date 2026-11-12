package dev.yidafu.kortex.design.modeling.table.infra.ddl

import java.time.Duration
import javax.sql.DataSource
import org.springframework.stereotype.Component

/*
 * DDL 执行器（S4 逐条独立提交语义载体）：autoCommit 连接单语句执行——
 * 不依赖 PG 事务性 DDL、不在 Spring 事务内（每条 DDL 即时持久化，失败前已执行部分可逆序回滚）。
 */

@Component
class DdlExecutor(
    private val dataSource: DataSource,
) {
    /** 执行单条 DDL（独立提交）；返回耗时毫秒（台账 duration_ms） */
    fun execute(sql: String): Long {
        val start = System.nanoTime()
        dataSource.connection.use { conn ->
            conn.autoCommit = true
            conn.createStatement().use { stmt -> stmt.execute(sql) }
        }
        return Duration.ofNanos(System.nanoTime() - start).toMillis()
    }
}
