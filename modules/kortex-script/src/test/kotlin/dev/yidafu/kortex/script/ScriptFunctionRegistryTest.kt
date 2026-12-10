package dev.yidafu.kortex.script

import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiSource
import dev.yidafu.kortex.common.spi.SpiTypeKeys
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** E17 注册面：注册期校验六条（启动 fail-fast）+ 插件启停过滤 + 键归一 */
class ScriptFunctionRegistryTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun registry(contributors: List<ScriptFunctionContributor>): ScriptFunctionRegistry =
            ScriptFunctionRegistry(SpiRegistry(PluginStateSource { true }), contributors)

        fun fn(
            namespace: String = "kx",
            name: String = "dist",
            arity: Int = 1,
        ): ScriptFunction = ScriptFunction(namespace, name, arity) { HostResult.Num(1.0) }

        test("伴生常量直断言（词表单一出处）") {
            ScriptFunctionRegistry.JS_IDENTIFIER.matches("abc_1").shouldBeTrue()
            ScriptFunctionRegistry.JS_IDENTIFIER.matches("9x").shouldBeFalse()
            // 2026-11-15 批次 3：保留键全集扩到原型链危险键，字面量黄金向量见 ScriptFunctionAllowlistGuardTest
            ScriptFunctionRegistry.RESERVED_KEYS shouldBe
                setOf(
                    "ctx",
                    "payload",
                    "__proto__",
                    "constructor",
                    "prototype",
                    "__defineGetter__",
                    "__defineSetter__",
                    "hasOwnProperty",
                    "toString",
                    "valueOf",
                )
        }

        test("空贡献方与函数全集") {
            val r = registry(emptyList())
            r.functions().shouldBeEmpty()
            r.functionNames().shouldBeEmpty()
        }

        test("正常注册与全名集合") {
            val r =
                registry(
                    listOf(ScriptFunctionContributor { listOf(fn(name = "dist"), fn(name = "len")) }),
                )
            r.functionNames() shouldBe setOf("kx.dist", "kx.len")
        }

        test("校验六条逐项拒绝") {
            fun assertRejected(
                reason: String,
                block: () -> Unit,
            ) {
                val ex = shouldThrow<IllegalArgumentException> { block() }
                withClue("实际：${ex.message}") { ex.message.orEmpty().shouldContain(reason) }
            }
            assertRejected("宿主函数名须为 JS 标识符") {
                registry(listOf(ScriptFunctionContributor { listOf(fn(name = "9bad")) }))
            }
            assertRejected("宿主函数命名空间须为 JS 标识符") {
                registry(listOf(ScriptFunctionContributor { listOf(fn(namespace = "9bad")) }))
            }
            assertRejected("命名空间为保留键") {
                registry(listOf(ScriptFunctionContributor { listOf(fn(namespace = "ctx")) }))
            }
            assertRejected("函数名为保留键") {
                registry(listOf(ScriptFunctionContributor { listOf(fn(name = "payload")) }))
            }
            assertRejected("arity 须 ≥ 0") {
                registry(listOf(ScriptFunctionContributor { listOf(fn(arity = -1)) }))
            }
        }

        test("跨贡献方同名拒绝") {
            val ex =
                shouldThrow<IllegalStateException> {
                    registry(
                        listOf(
                            ScriptFunctionContributor { listOf(fn(name = "dist")) },
                            ScriptFunctionContributor { listOf(fn(name = "dist")) },
                        ),
                    )
                }
            ex.message!!.shouldContain("kx.dist")
        }

        test("同型贡献方两实例注册键撞车由 SpiRegistry 拒绝") {
            // 两实例函数名必须不同：同名会被更前面的 seenKeys 检查拦下，SpiRegistry 分支根本到不了
            class Dup(
                private val fnName: String,
            ) : ScriptFunctionContributor {
                override fun functions(): List<ScriptFunction> = listOf(fn(name = fnName))
            }
            val ex = shouldThrow<IllegalStateException> { registry(listOf(Dup("a"), Dup("b"))) }
            withClue("实际：${ex.message}") { ex.message.orEmpty().shouldContain("重复注册") }
            withClue("异常须回显撞车的注册键：${ex.message}") { ex.message.orEmpty().shouldContain("key=dup") }
        }

        test("空命名空间缺省 kx 与匿名贡献方键归一") {
            val anonymous = ScriptFunctionContributor { listOf(fn(namespace = "", name = "viaAnon")) }
            val r = registry(listOf(anonymous))
            r.functionNames() shouldBe setOf("kx.viaAnon")
        }

        test("外来实现注册在同 typeKey 下被函数面跳过") {
            val spi = SpiRegistry(PluginStateSource { true })
            spi.register(
                SpiTypeKeys.SCRIPT_FUNCTION_CONTRIBUTOR,
                key = "foreign-entry",
                implementation = "不是贡献方",
            )
            val r = ScriptFunctionRegistry(spi, emptyList())
            r.functions().shouldBeEmpty()
        }

        test("插件来源贡献方停用即整体过滤") {
            val spi = SpiRegistry(PluginStateSource { false })
            val contributor = ScriptFunctionContributor { listOf(fn(name = "p1")) }
            spi.register(
                SpiTypeKeys.SCRIPT_FUNCTION_CONTRIBUTOR,
                key = "plugin-contrib",
                implementation = contributor,
                source = SpiSource.Plugin("p1", "1.0"),
            )
            val r = ScriptFunctionRegistry(spi, emptyList())
            r.functions().shouldBeEmpty()
        }
    })

/** 限额护栏上下界（P3.1 门禁：配额隔离面的构造侧防线） */
class ScriptLimitsTest :
    FunSpec({
        test("缺省与上下界护栏") {
            ScriptLimits.DEFAULT.timeoutMillis shouldBe 100
            ScriptLimits.DEFAULT.memoryLimitBytes shouldBe 32L * 1024 * 1024
            ScriptLimits.DEFAULT.scriptMaxBytes shouldBe 64L * 1024

            // 六道越界臂逐臂钉文案——关键串逐字抄自 ScriptLimits.kt:15/16-18/19（require 序 =
            // timeoutMillis → memoryLimitBytes → scriptMaxBytes；串内数值即生产常量插值结果）
            fun assertRejected(
                reason: String,
                block: () -> Unit,
            ) {
                val ex = shouldThrow<IllegalArgumentException> { block() }
                withClue("实际：${ex.message}") { ex.message.orEmpty().shouldContain(reason) }
            }
            assertRejected("timeoutMillis 须在 1..60000：0") {
                ScriptLimits(
                    timeoutMillis = 0,
                    memoryLimitBytes = 32L shl 20,
                    scriptMaxBytes = 64L shl 10,
                )
            }
            assertRejected("timeoutMillis 须在 1..60000：60001") {
                ScriptLimits(
                    timeoutMillis = 60_001,
                    memoryLimitBytes = 32L shl 20,
                    scriptMaxBytes = 64L shl 10,
                )
            }
            assertRejected("memoryLimitBytes 须在 1048576..268435456：524288") {
                ScriptLimits(
                    timeoutMillis = 1,
                    memoryLimitBytes = 512L * 1024,
                    scriptMaxBytes = 64L shl 10,
                )
            }
            assertRejected("memoryLimitBytes 须在 1048576..268435456：269484032") {
                ScriptLimits(
                    timeoutMillis = 1,
                    memoryLimitBytes = 257L shl 20,
                    scriptMaxBytes = 64L shl 10,
                )
            }
            assertRejected("scriptMaxBytes 须在 1..1048576：0") {
                ScriptLimits(timeoutMillis = 1, memoryLimitBytes = 32L shl 20, scriptMaxBytes = 0)
            }
            assertRejected("scriptMaxBytes 须在 1..1048576：4194304") {
                // 2L shl 20 + 1 = 2 shl 21（加号先于 infix shl）= 4194304，超 1MB 上界臂
                ScriptLimits(
                    timeoutMillis = 1,
                    memoryLimitBytes = 32L shl 20,
                    scriptMaxBytes = 2L shl 20 + 1,
                )
            }
        }
    })
