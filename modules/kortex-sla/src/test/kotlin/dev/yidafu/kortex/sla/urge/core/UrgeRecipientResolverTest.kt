package dev.yidafu.kortex.sla.urge.core

import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiSource
import dev.yidafu.kortex.sla.api.UrgeRecipientPort
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.springframework.beans.factory.ObjectProvider

/*
 * 接收人解析并集矩阵（S3 单测行——端口 ∪ SPI；SPI 异常吞噬告警回退；去重保序）。
 */
class UrgeRecipientResolverTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("端口与 SPI 并集去重保序") {
            val resolver =
                UrgeRecipientResolver(
                    Provider(FixedPort(listOf("u1", "u2"))),
                    registry(
                        "one" to UrgeRecipientSpi { listOf("u2", "u3") },
                        "two" to UrgeRecipientSpi { listOf("u1") },
                    ),
                )
            resolver.resolve("BK-1") shouldBe listOf("u1", "u2", "u3")
        }

        test("端口解析异常——SPI 仍解析（异常吞噬告警回退）") {
            val resolver =
                UrgeRecipientResolver(
                    Provider(FixedPort(null)),
                    registry("one" to UrgeRecipientSpi { listOf("u9") }),
                )
            resolver.resolve("BK-1") shouldBe listOf("u9")
        }

        test("SPI 异常吞噬——其余来源仍并集") {
            val resolver =
                UrgeRecipientResolver(
                    Provider(FixedPort(listOf("u1"))),
                    registry(
                        "boom" to UrgeRecipientSpi { error("SPI 故障") },
                        "good" to UrgeRecipientSpi { listOf("u2") },
                    ),
                )
            resolver.resolve("BK-1") shouldBe listOf("u1", "u2")
        }

        test("全空——空集交调用方 40950 收口") {
            val resolver = UrgeRecipientResolver(Provider(FixedPort(emptyList())), registry())
            resolver.resolve("BK-1").shouldBeEmpty()
        }

        test("空白键剔除") {
            val resolver =
                UrgeRecipientResolver(Provider(FixedPort(listOf("u1", "  "))), registry("one" to UrgeRecipientSpi { listOf("") }))
            resolver.resolve("BK-1") shouldBe listOf("u1")
        }

        test("注册键格式校验——大写键拒绝启动") {
            val registry = SpiRegistry { true }
            // 原 `runCatching{}.exceptionOrNull()` + `assertTrue(error != null)` 只证「抛了点什么」——任何
            // 异常（NPE 之类）都算过；钉到 SpiRegistry.kt:107 require(KEY_PATTERN) 的类型与文案。
            val error =
                shouldThrow<IllegalArgumentException> {
                    registry.register("urge-recipient", "BAD-KEY", UrgeRecipientSpi { emptyList() }, SpiSource.Core)
                }
            withClue("拒绝理由须为键形态：${error.message}") {
                error.message!! shouldContain "须为小写字母/数字/连字符"
            }
        }
    })

// 替身与装配辅助（文件级私有 = 原类成员的等价搬移，不依赖 spec 作用域）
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
