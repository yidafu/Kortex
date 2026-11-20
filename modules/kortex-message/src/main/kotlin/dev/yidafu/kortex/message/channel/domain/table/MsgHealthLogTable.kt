package dev.yidafu.kortex.message.channel.domain.table

import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_msg_health_log 渠道健康留痕（消息通知域核心设计 §2.3.1 列集 1:1——建表 = kortex-app V23；
 * N2 渠道三表已随 V22 落建，本表为 N4 health-check 承载体）。
 * 只追加：每次 health-check 一行，成功失败均留痕（管理端「健康记录」数据源，§2.6.1 #15）。
 */

object MsgHealthLogTable : LongIdTable("kx_msg_health_log") {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val channelKey = varchar("channel_key", 64)

    /** 探活结论（成功失败均留痕） */
    val healthy = bool("healthy")

    /** 明细（脱敏） */
    val detail = varchar("detail", 512).nullable()

    /** 探活发起人（SYSTEM = 定时探活；管理端手动 = 操作人键） */
    val checkedBy = varchar("checked_by", 64).nullable()
    val checkedAt = timestampWithTimeZone("checked_at")
    val createTime = timestampWithTimeZone("create_time")

    init {
        index(customIndexName = "idx_msg_health_log_channel", isUnique = false, channelKey, checkedAt)
    }
}

/** 健康留痕行载体（纯数据类型——唯一持久化接触点 = 伴生 of(ResultRow)） */
data class MsgHealthLogRow(
    val id: Long,
    val tenantId: String,
    val channelKey: String,
    val healthy: Boolean,
    val detail: String?,
    val checkedBy: String?,
    val checkedAt: OffsetDateTime,
    val createTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): MsgHealthLogRow =
            MsgHealthLogRow(
                id = r[MsgHealthLogTable.id].value,
                tenantId = r[MsgHealthLogTable.tenantId],
                channelKey = r[MsgHealthLogTable.channelKey],
                healthy = r[MsgHealthLogTable.healthy],
                detail = r[MsgHealthLogTable.detail],
                checkedBy = r[MsgHealthLogTable.checkedBy],
                checkedAt = r[MsgHealthLogTable.checkedAt],
                createTime = r[MsgHealthLogTable.createTime],
            )
    }
}
