package dev.yidafu.kortex.sla.urge.core

import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiSource
import dev.yidafu.kortex.sla.api.UrgeRecipientPort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.springframework.beans.factory.ObjectProvider

/*
 * 接收人解析并集矩阵（§5.1 S3 单测行——端口 ∪ SPI；SPI 异常吞噬告警回退；去重保序）。
 */
class UrgeRecipientResolverTest {
    private class FixedPort(
        private val value: List<String>?,
    ) : UrgeRecipientPort {
        override fun resolve(businessKey: String): List<String> = value ?: error("解析异常")
    }

    private class Provider<T : Any>(
        private val value: T?,
    ) : ObjectProvider<T> {
        override fun getObject(): T = value!!

        override fun getIfAvailable(): T? = value

        override fun getIfUnique(): T? = value
    }

    private fun registry(vararg spis: Pair<String, UrgeRecipientSpi>): SpiRegistry {
        val registry = SpiRegistry { true }
        spis.forEach { (key, spi) -> registry.register("urge-recipient", key, spi) }
        return registry
    }

    @Test
    fun `端口与 SPI 并集去重保序`() {
        val resolver =
            UrgeRecipientResolver(
                Provider(FixedPort(listOf("u1", "u2"))),
                registry(
                    "one" to UrgeRecipientSpi { listOf("u2", "u3") },
                    "two" to UrgeRecipientSpi { listOf("u1") },
                ),
            )
        assertEquals(listOf("u1", "u2", "u3"), resolver.resolve("BK-1"))
    }

    @Test
    fun `端口解析异常——SPI 仍解析（异常吞噬告警回退）`() {
        val resolver =
            UrgeRecipientResolver(
                Provider(FixedPort(null)),
                registry("one" to UrgeRecipientSpi { listOf("u9") }),
            )
        assertEquals(listOf("u9"), resolver.resolve("BK-1"))
    }

    @Test
    fun `SPI 异常吞噬——其余来源仍并集`() {
        val resolver =
            UrgeRecipientResolver(
                Provider(FixedPort(listOf("u1"))),
                registry(
                    "boom" to UrgeRecipientSpi { error("SPI 故障") },
                    "good" to UrgeRecipientSpi { listOf("u2") },
                ),
            )
        assertEquals(listOf("u1", "u2"), resolver.resolve("BK-1"))
    }

    @Test
    fun `全空——空集交调用方 40950 收口`() {
        val resolver = UrgeRecipientResolver(Provider(FixedPort(emptyList())), registry())
        assertTrue(resolver.resolve("BK-1").isEmpty())
    }

    @Test
    fun `空白键剔除`() {
        val resolver = UrgeRecipientResolver(Provider(FixedPort(listOf("u1", "  "))), registry("one" to UrgeRecipientSpi { listOf("") }))
        assertEquals(listOf("u1"), resolver.resolve("BK-1"))
    }

    @Test
    fun `注册键格式校验——大写键拒绝启动`() {
        val registry = SpiRegistry { true }
        val error =
            kotlin
                .runCatching {
                    registry.register("urge-recipient", "BAD-KEY", UrgeRecipientSpi { emptyList() }, SpiSource.Core)
                }.exceptionOrNull()
        assertTrue(error != null)
    }
}
