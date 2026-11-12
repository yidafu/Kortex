package dev.yidafu.kortex.dispatch.config.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_dispatch_dispatcher_state 分派器类型级启停（§2.3.5，D25）：无行 = 启用缺省语义；
 * 单行 upsert 无更新竞争——无 version_no。Kortex2 起步行集 = CAPACITY 停用行（§7-9，V7 seed）。
 */

object DispatcherStateTable : LongIdTable("kx_dispatch_dispatcher_state"), AuditColumns {
    val typeKey = varchar("type_key", 64)
    val enabled = bool("enabled").default(true)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_dispatch_dispatcher_type", typeKey)
    }
}

/** 启停状态行载体 */
data class DispatcherStateRow(
    val id: Long,
    val typeKey: String,
    val enabled: Boolean,
) {
    companion object {
        fun of(r: ResultRow): DispatcherStateRow =
            DispatcherStateRow(
                id = r[DispatcherStateTable.id].value,
                typeKey = r[DispatcherStateTable.typeKey],
                enabled = r[DispatcherStateTable.enabled],
            )
    }
}
