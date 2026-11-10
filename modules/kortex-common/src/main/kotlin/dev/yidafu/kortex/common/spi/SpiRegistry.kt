package dev.yidafu.kortex.common.spi

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component

/** 插件启停状态源：真实实现读插件启停表（插件生态批落码），缺省视为全部启用 */
fun interface PluginStateSource {
    fun isEnabled(pluginId: String): Boolean
}

@Configuration(proxyBeanMethods = false)
class SpiRegistryConfiguration {
    @Bean
    @ConditionalOnMissingBean(PluginStateSource::class)
    fun defaultPluginStateSource(): PluginStateSource = PluginStateSource { true }
}

/**
 * SPI 声明式注册表（语义照搬原仓 platform/spi SpiRegistry）：
 * - 实现发现主通道 = Spring bean 收集（域模块 List<接口> 构造注入后逐条 register）；ServiceLoader
 *   备用通道随插件生态批启用；
 * - 同 typeKey+key 重复注册 → 启动失败（升级替换经 [replace] 显式走装配通道）；
 * - lookup 跳过来源为已停用插件的条目（热启停守卫，无重载）。
 *
 * 键格式规范：小写字母/数字/连字符且 ≤64 位（[KEY_PATTERN]）；接管声明键经
 * FormDataWriteHandler.spiKeyOf 归一后必满足（`.`/`_` → `-`）。
 */
@Component
class SpiRegistry(
    private val pluginStateSource: PluginStateSource,
) {
    private val byTypeKey = ConcurrentHashMap<String, CopyOnWriteArrayList<SpiRegistration<Any>>>()
    private val byTypeAndKey = ConcurrentHashMap<String, SpiRegistration<Any>>()

    fun <T : Any> register(
        typeKey: String,
        key: String,
        implementation: T,
        source: SpiSource = SpiSource.Core,
        since: String = "1.0",
    ) {
        requireKeyFormat(typeKey, "typeKey")
        requireKeyFormat(key, "注册键")
        // 注册表按 typeKey 存异构实现（Map 值统一 Any 视图）——协变不可表达，此处受控 cast
        @Suppress("UNCHECKED_CAST")
        val registration = SpiRegistration(typeKey, key, implementation, source, since) as SpiRegistration<Any>
        val composite = composite(typeKey, key)
        val existing = byTypeAndKey.putIfAbsent(composite, registration)
        check(existing == null) {
            "SPI 注册表同 typeKey+key 重复注册，拒绝启动：typeKey=$typeKey key=$key " +
                "existing=${existing?.source?.label()} new=${source.label()}"
        }
        byTypeKey.computeIfAbsent(typeKey) { CopyOnWriteArrayList() }.add(registration)
    }

    /** 升级替换：同 typeKey+key 原条目移除后重登（装配通道专用，不做热替换） */
    fun <T : Any> replace(
        typeKey: String,
        key: String,
        implementation: T,
        source: SpiSource = SpiSource.Core,
        since: String = "1.0",
    ) {
        val composite = composite(typeKey, key)
        byTypeAndKey.remove(composite)?.let { old ->
            byTypeKey[old.typeKey]?.remove(old)
        }
        register(typeKey, key, implementation, source, since)
    }

    /** 按扩展点查全部启用条目（停用插件条目被守卫跳过） */
    fun lookup(typeKey: String): List<SpiRegistration<Any>> = byTypeKey[typeKey].orEmpty().filter { it.enabledIn(pluginStateSource) }

    /** 按扩展点+注册键查启用条目（未备案 = null，调用方按各自错误码拒绝——写接管 40956 / 读接管 40959） */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> lookup(
        typeKey: String,
        key: String,
    ): SpiRegistration<T>? {
        val registration = byTypeAndKey[composite(typeKey, key)] ?: return null
        if (!registration.enabledIn(pluginStateSource)) return null
        return registration as? SpiRegistration<T>
    }

    /** 全部启用条目（能力清单聚合用） */
    fun allEnabled(): List<SpiRegistration<Any>> = byTypeAndKey.values.filter { it.enabledIn(pluginStateSource) }

    private fun SpiRegistration<*>.enabledIn(source: PluginStateSource): Boolean =
        when (val s = this.source) {
            SpiSource.Core -> true
            is SpiSource.Plugin -> source.isEnabled(s.id)
        }

    private fun composite(
        typeKey: String,
        key: String,
    ) = "$typeKey\u0000$key"

    private fun requireKeyFormat(
        value: String,
        what: String,
    ) {
        require(value.matches(KEY_PATTERN)) { "SPI $what 须为小写字母/数字/连字符且 ≤64 位：$value" }
    }

    companion object {
        /** 键格式规范（承原仓 M11 §4.8.1 裁决 S2）：小写字母/数字/连字符，≤64 */
        val KEY_PATTERN = Regex("^[a-z0-9][a-z0-9-]{0,63}$")
    }
}
