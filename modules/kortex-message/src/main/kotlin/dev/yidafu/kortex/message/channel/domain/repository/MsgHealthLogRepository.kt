package dev.yidafu.kortex.message.channel.domain.repository

import dev.yidafu.kortex.message.channel.domain.table.MsgHealthLogRow
import dev.yidafu.kortex.message.channel.domain.table.MsgHealthLogTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Repository

/*
 * 渠道健康留痕仓（消息通知域核心设计 §2.5.7 channel/domain/repository 行为面——只追加：
 * 每次 health-check 一行成功失败均留痕；倒序分页读面 = 管理端「健康记录」数据源 §2.6.1 #15）。
 * 仓不发起新事务（health-check 留痕与渠道行健康位更新同事务——ChannelAdminService 收口）。
 */
@Repository
class MsgHealthLogRepository {
    /** 追加一行探活留痕（与 kx_msg_channel.health_status 更新同事务，§2.3.1） */
    fun append(
        channelKey: String,
        healthy: Boolean,
        detail: String?,
        checkedBy: String?,
        checkedAt: OffsetDateTime,
    ): Long =
        MsgHealthLogTable
            .insertAndGetId { row ->
                row[MsgHealthLogTable.tenantId] = "DEFAULT"
                row[MsgHealthLogTable.channelKey] = channelKey
                row[MsgHealthLogTable.healthy] = healthy
                row[MsgHealthLogTable.detail] = detail?.take(512)
                row[MsgHealthLogTable.checkedBy] = checkedBy
                row[MsgHealthLogTable.checkedAt] = checkedAt
                row[MsgHealthLogTable.createTime] = checkedAt
            }.value

    /** 健康记录倒序分页（§2.6.1 #15） */
    fun page(
        channelKey: String,
        page: Int,
        size: Int,
    ): Pair<List<MsgHealthLogRow>, Long> {
        val rows =
            MsgHealthLogTable
                .selectAll()
                .where { MsgHealthLogTable.channelKey eq channelKey }
                .orderBy(MsgHealthLogTable.checkedAt to SortOrder.DESC, MsgHealthLogTable.id to SortOrder.DESC)
                .limit(size)
                .offset(((page - 1).coerceAtLeast(0)).toLong() * size)
                .map(MsgHealthLogRow::of)
        val total =
            MsgHealthLogTable
                .selectAll()
                .where { MsgHealthLogTable.channelKey eq channelKey }
                .count()
        return rows to total
    }
}
