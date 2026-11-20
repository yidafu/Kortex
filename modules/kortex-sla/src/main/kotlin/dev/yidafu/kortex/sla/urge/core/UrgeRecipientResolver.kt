package dev.yidafu.kortex.sla.urge.core

import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.sla.api.UrgeRecipientPort
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component

/**
 * 催办接收人 SPI 扩展点（D16 urge-recipient——接口签名不动，插件通道引入时零改解析器；
 * 注册 = Spring bean 实现 [UrgeRecipientSpi] 后经 [dev.yidafu.kortex.sla.infra.SlaRegistrar]
 * 入 SpiRegistry typeKey [SPI_TYPE_KEY]）。
 */
fun interface UrgeRecipientSpi {
    /** 催办接收人解析（业务键锚；异常由解析器统一回退——实现可抛） */
    fun resolve(businessKey: String): List<String>
}

/*
 * 接收人解析并集（§2.5.4 urge/core/UrgeRecipientResolver——UrgeRecipientPort 并集 ∪ SPI；
 * 异常/空回退内置语义在缺省适配器〔app 装配：分派决策行 final_assignee_keys → handler 回退〕，
 * 本解析器只做并集 + SPI 异常吞噬告警——UrgeService.resolveRecipients :138-184 行为锚）。
 */
@Component
class UrgeRecipientResolver(
    private val portProvider: ObjectProvider<UrgeRecipientPort>,
    private val spiRegistry: SpiRegistry,
) {
    private val log = LoggerFactory.getLogger(UrgeRecipientResolver::class.java)

    /** 端口并集 ∪ SPI（去重；端口/SPI 全空 = 空集——调用方按无接收人收口） */
    fun resolve(businessKey: String): List<String> {
        val resolved = mutableListOf<String>()
        portProvider.ifAvailable?.let { port ->
            runCatching { port.resolve(businessKey) }
                .onFailure { log.warn("催办接收人端口解析异常（回退 SPI/内置语义）businessKey={}", businessKey, it) }
                .getOrNull()
                ?.let { resolved += it }
        }
        for (registration in spiRegistry.lookup(SPI_TYPE_KEY)) {
            val spi = registration.implementation as? UrgeRecipientSpi ?: continue
            runCatching { spi.resolve(businessKey) }
                .onFailure { log.warn("催办接收人 SPI 解析异常（回退内置语义）key={}", registration.key, it) }
                .getOrNull()
                ?.let { resolved += it }
        }
        return resolved.filter { it.isNotBlank() }.distinct()
    }

    companion object {
        /** urge-recipient SPI typeKey（D16，原仓 SpiTypeKeys.URGE_RECIPIENT 同串） */
        const val SPI_TYPE_KEY = "urge-recipient"
    }
}
