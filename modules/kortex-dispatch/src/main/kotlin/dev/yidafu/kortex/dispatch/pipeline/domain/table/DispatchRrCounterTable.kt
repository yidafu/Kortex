package dev.yidafu.kortex.dispatch.pipeline.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_dispatch_rr_counter 轮询计数器（§2.3.4）：target_key 复合作用域键 UQ =
 * `<scope>:<username>` take(192)；并发纪律 = 取最小与自增同独立短事务（行锁串行化，裁决 M3）。
 * 重启持久；命令事务回滚致计数多进一格无害（公平性辅助语义）。
 */

object DispatchRrCounterTable : LongIdTable("kx_dispatch_rr_counter"), AuditColumns {
    val targetKey = varchar("target_key", 192)
    val counter = long("counter").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_dispatch_rr_target", targetKey)
    }
}

/** 计数器行载体（短事务读写边界——RrCounterService §2.4.8③） */
data class RrCounterRow(
    val id: Long,
    val targetKey: String,
    val counter: Long,
) {
    companion object {
        fun of(r: ResultRow): RrCounterRow =
            RrCounterRow(
                id = r[DispatchRrCounterTable.id].value,
                targetKey = r[DispatchRrCounterTable.targetKey],
                counter = r[DispatchRrCounterTable.counter],
            )
    }
}
