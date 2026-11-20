package dev.yidafu.kortex.message.channel.domain.repository

import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.message.channel.domain.table.MsgChannelRow
import dev.yidafu.kortex.message.channel.domain.table.MsgChannelTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * 渠道仓（N2 数据面只读——C-36 回退链 default_template_key 与投递守卫启停承载；N4 管理端
 * update（字段级合并 + version_no CAS）/ healthCheck（健康位更新）面补齐 §2.6.1 #11-15）。
 * 仓不发起新事务（事务由 core 服务层收口，规则 5）。
 */
@Repository
class MsgChannelRepository {
    fun findByKey(channelKey: String): MsgChannelRow? =
        MsgChannelTable
            .selectAll()
            .where { MsgChannelTable.channelKey eq channelKey }
            .limit(1)
            .firstOrNull()
            ?.let(MsgChannelRow::of)

    /** 全量（目录缓存装载源——渠道资产规模小，§2.7「key="all" 全量装载」同口径） */
    fun listAll(): List<MsgChannelRow> =
        MsgChannelTable
            .selectAll()
            .orderBy(MsgChannelTable.id)
            .map(MsgChannelRow::of)

    /**
     * 字段级合并更新（§2.6.1 #12——name/defaultTemplateKey/rateLimitPerMin/retryMax/
     * sendTimeoutSec/status 六面合并由服务层归并后直传；version_no CAS——0 行 = 冲突）。
     */
    @Suppress("LongParameterList") // 字段级合并六面一次写齐（§2.6.1 #12——合并归并后直传，打包只会加解包噪音）
    fun updateDetails(
        channelKey: String,
        name: String,
        defaultTemplateKey: String?,
        rateLimitPerMin: Int,
        retryMax: Int,
        sendTimeoutSec: Int,
        status: String,
        expectedVersionNo: Long,
        actor: String,
    ): MsgChannelRow? {
        val updated =
            MsgChannelTable.update({
                (MsgChannelTable.channelKey eq channelKey) and (MsgChannelTable.versionNo eq expectedVersionNo)
            }) { row ->
                row[MsgChannelTable.name] = name
                row[MsgChannelTable.defaultTemplateKey] = defaultTemplateKey
                row[MsgChannelTable.rateLimitPerMin] = rateLimitPerMin
                row[MsgChannelTable.retryMax] = retryMax
                row[MsgChannelTable.sendTimeoutSec] = sendTimeoutSec
                row[MsgChannelTable.status] = status
                row[MsgChannelTable.versionNo] = expectedVersionNo + 1
                row.stampUpdated(MsgChannelTable, actor)
            }
        if (updated == 0) return null
        return findByKey(channelKey)
    }

    /** 健康位更新（health-check 与留痕行同事务——§2.3.1 kx_msg_channel 行注记） */
    fun updateHealth(
        channelKey: String,
        healthStatus: String,
        checkedAt: OffsetDateTime,
        actor: String,
    ) {
        MsgChannelTable.update({ MsgChannelTable.channelKey eq channelKey }) { row ->
            row[MsgChannelTable.healthStatus] = healthStatus
            row[MsgChannelTable.lastHealthAt] = checkedAt
            row.stampUpdated(MsgChannelTable, actor)
        }
    }
}
