package dev.yidafu.kortex.message.api

import kotlinx.serialization.json.JsonObject

/*
 * 渠道适配器 SPI（消息通知域核心设计 §2.1 供给契约 G2 / §2.5.3 / §2.5.9 四方法签名——物理落
 * kortex-api message.api 沿 OutboxPublisher 位形：外发渠道插件只依赖 kortex-api 即可实现，
 * 本域经 Spring bean 注册表收集（infra/MessageRegistrar）。签名不动 = D12 渠道插件通道引入时
 * 零改管道。运行态失败 errorCode 字符串（CHANNEL_DISABLED / SEND_TIMEOUT 等）不占五位错误码段
 * ——运行态失败走重试链路不进 HTTP 契约面（§2.5.5）。
 */

/** 渠道投递出站消息（§2.5.3 OutboundMessage——uniqueId 强制透传 = M-7 端到端幂等对端锚点） */
data class OutboundMessage(
    /** 三层幂等第二层 unique_id（独立行 = 事件幂等键；合并行 = merge_group_key）——强制透传 */
    val uniqueId: String,
    /** kx_outbox_message.id（对端回执关联锚） */
    val messageId: Long,
    val eventId: String,
    val businessKey: String?,
    val traceId: String?,
    val ruleKey: String,
    val channelKey: String,
    val title: String,
    val body: String,
)

/** 渠道投递收件人（投递时点快照——姓名/联系面批反查降级空值投递照走，§2.5.3/§2.5.10⑩） */
data class Recipient(
    /** 人员键（username）——kx_outbox_message.recipient_id */
    val recipientKey: String,
    /** 姓名快照（落库时点固化——渠道侧展示消费；反查缺位 = null） */
    val recipientName: String?,
)

/** 渠道投递结果（success + 运行态 errorCode 字符串——不占五位错误码段，§2.5.5） */
data class SendResult(
    val success: Boolean,
    val errorCode: String? = null,
    val detail: String? = null,
) {
    companion object {
        fun success(): SendResult = SendResult(success = true)

        fun failure(
            errorCode: String,
            detail: String? = null,
        ): SendResult = SendResult(success = false, errorCode = errorCode, detail = detail)
    }
}

/** 渠道健康探活结果（health-check 端点留痕 kx_msg_health_log 的数据源，§2.6.1 #13） */
data class ChannelHealth(
    val healthy: Boolean,
    val detail: String? = null,
)

/**
 * 渠道适配器 SPI（§2.5.9 四方法签名不动）：
 * - channelKey 启用期间不可变更（uk_msg_channel_key 承载）；
 * - configSchema = 插件声明 JSON Schema（fields[]，encrypted=true 字段标记加密——配置页按
 *   schema 渲染 D12）；站内信 = 空字段集声明（无需外部配置）；
 * - send 网络 IO 恒在事务外（投递管道调用面，§1.2-7）；站内信 send = INSERT kx_notification
 *   UQ 幂等（§2.5.3）；
 * - healthCheck 探活（站内信恒 OK——无对端网络）。
 */
interface MessageChannelAdapter {
    val channelKey: String

    val configSchema: JsonObject?

    fun send(
        message: OutboundMessage,
        recipient: Recipient,
    ): SendResult

    fun healthCheck(): ChannelHealth
}
