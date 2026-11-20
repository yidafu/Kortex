package dev.yidafu.kortex.message.infra

import dev.yidafu.kortex.message.api.MessageChannelAdapter
import org.springframework.stereotype.Component

/*
 * 渠道适配器注册表（消息通知域核心设计 §2.5.3 MessageRegistrar 行——Spring bean 收集
 * List<MessageChannelAdapter> → channelKey 映射；core bean 收集即天然含 core 内置渠道，
 * 外发渠道插件引入时注册表补位零改管道〔D12 缝，§6-7〕；原仓 SpiRegistry typeKey=
 * message-channel 换轨 Spring bean 注册表）。
 *
 * 依赖注记：投递管道 / test-send 直投编排消费本注册表——§2.5.7 组件协作定式明示
 * 「投递主链 = DeliveryPipelineService → ChannelConfigStore / MessageRegistrar（配置与适配器解析）」，
 * core 服务消费 infra 装配件为设计权威既有边。
 */
@Component
class MessageRegistrar(
    adapters: List<MessageChannelAdapter>,
) {
    private val byKey: Map<String, MessageChannelAdapter> = adapters.associateBy { it.channelKey }

    /** 适配器查找（键缺位 = CHANNEL_NOT_REGISTERED 失败进重试链，§2.5.3） */
    fun adapterFor(channelKey: String): MessageChannelAdapter? = byKey[channelKey]

    /** 注册渠道键全集（渠道列表注册表投影源，§2.6.1 #11——core 注册表投影 ∪ 配置行） */
    fun registeredKeys(): Set<String> = byKey.keys
}
