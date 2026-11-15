package dev.yidafu.kortex.script

import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** E17 注册面：注册期校验六条（启动 fail-fast）+ 插件启停过滤 + 键归一 */
class ScriptFunctionRegistryTest {
    private fun registry(contributors: List<ScriptFunctionContributor>): ScriptFunctionRegistry =
        ScriptFunctionRegistry(SpiRegistry(PluginStateSource { true }), contributors)

    private fun fn(
        namespace: String = "kx",
        name: String = "dist",
        arity: Int = 1,
    ): ScriptFunction = ScriptFunction(namespace, name, arity) { HostResult.Num(1.0) }

    @Test
    fun `伴生常量直断言（词表单一出处）`() {
        assertTrue(ScriptFunctionRegistry.JS_IDENTIFIER.matches("abc_1"))
        assertTrue(!ScriptFunctionRegistry.JS_IDENTIFIER.matches("9x"))
        // 2026-11-15 批次 3：保留键全集扩到原型链危险键，字面量黄金向量见 ScriptFunctionAllowlistGuardTest
        assertEquals(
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
            ),
            ScriptFunctionRegistry.RESERVED_KEYS,
        )
    }

    @Test
    fun `空贡献方与函数全集`() {
        val r = registry(emptyList())
        assertTrue(r.functions().isEmpty())
        assertTrue(r.functionNames().isEmpty())
    }

    @Test
    fun `正常注册与全名集合`() {
        val r =
            registry(
                listOf(ScriptFunctionContributor { listOf(fn(name = "dist"), fn(name = "len")) }),
            )
        assertEquals(setOf("kx.dist", "kx.len"), r.functionNames())
    }

    @Test
    fun `校验六条逐项拒绝`() {
        fun assertRejected(
            reason: String,
            block: () -> Unit,
        ) {
            val ex = assertFailsWith<IllegalArgumentException>(block = block)
            assertTrue(ex.message.orEmpty().contains(reason), "实际：${ex.message}")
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

    @Test
    fun `跨贡献方同名拒绝`() {
        val ex =
            assertFailsWith<IllegalStateException> {
                registry(
                    listOf(
                        ScriptFunctionContributor { listOf(fn(name = "dist")) },
                        ScriptFunctionContributor { listOf(fn(name = "dist")) },
                    ),
                )
            }
        assertTrue(ex.message!!.contains("kx.dist"))
    }

    @Test
    fun `同型贡献方两实例注册键撞车由 SpiRegistry 拒绝`() {
        // 两实例函数名必须不同：同名会被更前面的 seenKeys 检查拦下，SpiRegistry 分支根本到不了
        class Dup(
            private val fnName: String,
        ) : ScriptFunctionContributor {
            override fun functions(): List<ScriptFunction> = listOf(fn(name = fnName))
        }
        val ex = assertFailsWith<IllegalStateException> { registry(listOf(Dup("a"), Dup("b"))) }
        assertTrue(ex.message.orEmpty().contains("重复注册"), "实际：${ex.message}")
        assertTrue(ex.message.orEmpty().contains("key=dup"), "异常须回显撞车的注册键：${ex.message}")
    }

    @Test
    fun `空命名空间缺省 kx 与匿名贡献方键归一`() {
        val anonymous = ScriptFunctionContributor { listOf(fn(namespace = "", name = "viaAnon")) }
        val r = registry(listOf(anonymous))
        assertEquals(setOf("kx.viaAnon"), r.functionNames())
    }

    @Test
    fun `外来实现注册在同 typeKey 下被函数面跳过`() {
        val spi = SpiRegistry(PluginStateSource { true })
        spi.register(
            dev.yidafu.kortex.common.spi.SpiTypeKeys.SCRIPT_FUNCTION_CONTRIBUTOR,
            key = "foreign-entry",
            implementation = "不是贡献方",
        )
        val r = ScriptFunctionRegistry(spi, emptyList())
        assertTrue(r.functions().isEmpty())
    }

    @Test
    fun `插件来源贡献方停用即整体过滤`() {
        val spi = SpiRegistry(PluginStateSource { false })
        val contributor = ScriptFunctionContributor { listOf(fn(name = "p1")) }
        spi.register(
            dev.yidafu.kortex.common.spi.SpiTypeKeys.SCRIPT_FUNCTION_CONTRIBUTOR,
            key = "plugin-contrib",
            implementation = contributor,
            source = SpiSource.Plugin("p1", "1.0"),
        )
        val r = ScriptFunctionRegistry(spi, emptyList())
        assertTrue(r.functions().isEmpty())
    }
}

/** 限额护栏上下界（P3.1 门禁：配额隔离面的构造侧防线） */
class ScriptLimitsTest {
    @Test
    fun `缺省与上下界护栏`() {
        assertEquals(100, ScriptLimits.DEFAULT.timeoutMillis)
        assertEquals(32L * 1024 * 1024, ScriptLimits.DEFAULT.memoryLimitBytes)
        assertEquals(64L * 1024, ScriptLimits.DEFAULT.scriptMaxBytes)
        assertFailsWith<IllegalArgumentException> {
            ScriptLimits(
                timeoutMillis = 0,
                memoryLimitBytes = 32L shl 20,
                scriptMaxBytes =
                    64L shl 10,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            ScriptLimits(
                timeoutMillis = 60_001,
                memoryLimitBytes = 32L shl 20,
                scriptMaxBytes =
                    64L shl 10,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            ScriptLimits(
                timeoutMillis = 1,
                memoryLimitBytes = 512L * 1024,
                scriptMaxBytes =
                    64L shl 10,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            ScriptLimits(
                timeoutMillis = 1,
                memoryLimitBytes = 257L shl 20,
                scriptMaxBytes =
                    64L shl 10,
            )
        }
        assertFailsWith<IllegalArgumentException> { ScriptLimits(timeoutMillis = 1, memoryLimitBytes = 32L shl 20, scriptMaxBytes = 0) }
        assertFailsWith<IllegalArgumentException> {
            ScriptLimits(
                timeoutMillis = 1,
                memoryLimitBytes = 32L shl 20,
                scriptMaxBytes =
                    2L shl 20 + 1,
            )
        }
    }
}
