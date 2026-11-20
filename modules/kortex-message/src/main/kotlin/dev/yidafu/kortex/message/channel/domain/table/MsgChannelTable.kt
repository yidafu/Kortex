package dev.yidafu.kortex.message.channel.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.JsonElementCarrier
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * kx_msg_channel 渠道配置（消息通知域核心设计 §2.3.1 列集 1:1——建表 = kortex-app V22；
 * N2 只落数据面承载 C-36 渲染失败回退链 default_template_key 与投递守卫启停，渠道管理端点族随 N4）。
 * config_ciphertext 列保留（一期无消费方——站内信零凭证，CryptoBox 加密面随外发渠道批 §7-2）；
 * config_schema 为 JSON Schema 自由载荷（D12 插件声明契约——JsonPayloadCarrier 同款自由载体边界）。
 */

object MsgChannelTable : LongIdTable("kx_msg_channel"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")

    /** 适配器声明键（uk 唯一；启用期间不可变更——ChannelSpi.kt:77 锚） */
    val channelKey = varchar("channel_key", 64)

    /** CORE / PLUGIN:<id>:<version>——一期恒 CORE（Spring bean 注册表，值域保留 §6-7） */
    val channelSource = varchar("source", 64).default("CORE")
    val name = varchar("name", 128)

    /** C-36 渲染失败回退渲染目标（空 = 原文兜底；in-site 种子接线 tpl-fallback） */
    val defaultTemplateKey = varchar("default_template_key", 64).nullable()

    /** JSON Schema 自由载体（fields[]，encrypted=true 标记加密——配置页按 schema 渲染，D12） */
    val configSchema = jsonb("config_schema", JsonElementCarrier::serialize, JsonElementCarrier::deserialize).nullable()
    val configCiphertext = text("config_ciphertext").nullable()

    /** 限速（0=不限速）/ 渠道级重试上限（创建消息时固化 max_retry）/ 渠道级发送超时（< 悬挂回收窗 5min，M-7） */
    val rateLimitPerMin = integer("rate_limit_per_min").default(0)
    val retryMax = integer("retry_max").default(5)
    val sendTimeoutSec = integer("send_timeout_sec").default(60)
    val status = varchar("status", 16).default("ENABLED")
    val healthStatus = varchar("health_status", 16).default("UNKNOWN")
    val lastHealthAt = timestampWithTimeZone("last_health_at").nullable()
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_msg_channel_key", channelKey)
    }
}

/** 渠道行载体（纯数据；唯一持久化接触点 = 伴生 of(ResultRow)） */
data class MsgChannelRow(
    val id: Long,
    val tenantId: String,
    val channelKey: String,
    val source: String,
    val name: String,
    val defaultTemplateKey: String?,
    val configSchema: JsonElement?,
    val configCiphertext: String?,
    val rateLimitPerMin: Int,
    val retryMax: Int,
    val sendTimeoutSec: Int,
    val status: String,
    val healthStatus: String,
    val lastHealthAt: OffsetDateTime?,
    val versionNo: Long,
    val createBy: String,
    val createTime: OffsetDateTime,
    val updateBy: String,
    val updateTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): MsgChannelRow =
            MsgChannelRow(
                id = r[MsgChannelTable.id].value,
                tenantId = r[MsgChannelTable.tenantId],
                channelKey = r[MsgChannelTable.channelKey],
                source = r[MsgChannelTable.channelSource],
                name = r[MsgChannelTable.name],
                defaultTemplateKey = r[MsgChannelTable.defaultTemplateKey],
                configSchema = r[MsgChannelTable.configSchema],
                configCiphertext = r[MsgChannelTable.configCiphertext],
                rateLimitPerMin = r[MsgChannelTable.rateLimitPerMin],
                retryMax = r[MsgChannelTable.retryMax],
                sendTimeoutSec = r[MsgChannelTable.sendTimeoutSec],
                status = r[MsgChannelTable.status],
                healthStatus = r[MsgChannelTable.healthStatus],
                lastHealthAt = r[MsgChannelTable.lastHealthAt],
                versionNo = r[MsgChannelTable.versionNo],
                createBy = r[MsgChannelTable.createBy],
                createTime = r[MsgChannelTable.createTime],
                updateBy = r[MsgChannelTable.updateBy],
                updateTime = r[MsgChannelTable.updateTime],
            )
    }
}
