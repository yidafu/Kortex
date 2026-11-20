package dev.yidafu.kortex.message.channel.core

import dev.yidafu.kortex.message.channel.domain.repository.MsgChannelRepository
import dev.yidafu.kortex.message.channel.domain.table.MsgChannelRow
import dev.yidafu.kortex.message.delivery.core.ChannelSendConfig
import dev.yidafu.kortex.message.infra.MessageAssetCache
import dev.yidafu.kortex.message.outbox.core.MessageClock
import org.springframework.stereotype.Component

/*
 * 渠道目录（消息通知域核心设计 §2.7 channel:{key} 缓存口径——TTL 60s + 变更失效；「同名键同载体」
 * 坑④纪律：渲染回退键（N2）/ 投递守卫限速重试超时（N3）/ 渠道投影（N4 管理面）共用本缓存载体）。
 * 无配置行 → 缺省 ChannelSendConfig.DEFAULT（ChannelConfigStore.kt:137-147 口径——缺省行语义：
 * ENABLED / 不限速 / retry 5 / 超时 60s）。
 * 事务口径：装载走调用方事务上下文——匹配段（matchOne 事务内）/ 投递组任务（pipeline 侧
 * readOnly 包裹）各自承载，本组件零自开事务。
 */
@Component
class ChannelDirectory(
    repository: MsgChannelRepository,
    clock: MessageClock,
) {
    /** channelKey → 行投影（TTL 缓存；渠道资产规模小全量装载——msgrule:active「key="all"」同口径） */
    private val cache =
        MessageAssetCache<Map<String, ChannelView>>(clock = clock) {
            repository.listAll().associate { it.channelKey to it.toView() }
        }

    /**
     * 渠道缺省模板键（C-36 回退链第二级目标；行缺位 / 未接线 = null——由调用方按链语义降级）。
     * 停用渠道不参与回退（投递面守卫随 N3，匹配段不因渠道停用改写回退目标）。
     */
    fun defaultTemplateKey(channelKey: String): String? = cache.get()[channelKey]?.takeIf { it.enabled }?.defaultTemplateKey

    /** 投递守卫配置投影（限速/重试/超时/启停——无配置行缺省 DEFAULT，§2.5.3） */
    fun sendConfig(channelKey: String): ChannelSendConfig =
        cache.get()[channelKey]?.let {
            ChannelSendConfig(
                enabled = it.enabled,
                rateLimitPerMin = it.rateLimitPerMin,
                retryMax = it.retryMax,
                sendTimeoutSec = it.sendTimeoutSec,
            )
        } ?: ChannelSendConfig.DEFAULT

    /** 变更失效（N4 渠道管理端写路径同事务调用；internal = 白盒测试面——IT raw SQL 注入后重装载） */
    internal fun evict() = cache.evict()

    /**
     * 渠道行投影（渲染回退键 + 投递守卫窄面——N4 管理面走 MsgChannelRepository 直读不入本缓存，
     * 防「同键两投影」漂移；单缓存单载体坑④纪律 = 消费面唯一载体）。
     */
    internal data class ChannelView(
        val defaultTemplateKey: String?,
        val rateLimitPerMin: Int,
        val retryMax: Int,
        val sendTimeoutSec: Int,
        val enabled: Boolean,
    )

    private fun MsgChannelRow.toView(): ChannelView =
        ChannelView(
            defaultTemplateKey = defaultTemplateKey,
            rateLimitPerMin = rateLimitPerMin,
            retryMax = retryMax,
            sendTimeoutSec = sendTimeoutSec,
            enabled = status == ENABLED_WIRE,
        )

    private companion object {
        const val ENABLED_WIRE = "ENABLED"
    }
}
