package dev.yidafu.kortex.script

import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/*
 * 宿主函数白名单自动化守卫（2026-11-15 审查批次 3）。
 *
 * 此前注册期规则只被「引用生产常量」的自证断言覆盖：把 JS_IDENTIFIER 放宽成 `.*`、把
 * RESERVED_KEYS 删空，既有测试仍可全绿，而沙箱的宿主函数面就此失守。本文件用**离线冻结
 * 黄金向量**钉死规则本身，并对每个保留键做 name / namespace 双面注册拒绝的阳性对照，
 * 最后在真 QuickJS 求值侧确认「只暴露已注册函数」。新增/删除保留键必须同步改这里的向量。
 */
class ScriptFunctionAllowlistGuardTest {
    /** JS 标识符规则冻结向量：$ 与下划线开头允许，其余非标识符形态一律拒绝 */
    private val identifierGolden =
        listOf(
            "dist" to true,
            "_private" to true,
            "\$dollar" to true,
            "a1_B2" to true,
            "kx" to true,
            "" to false,
            "9bad" to false,
            "a-b" to false,
            "a.b" to false,
            "a b" to false,
            "a/b" to false,
            "eval()" to false,
            "<script>" to false,
            "中文" to false,
        )

    /** 保留键冻结全集：ctx/payload 通道键 + 原型链与内建成员危险键 */
    private val reservedGolden =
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

    private fun registryOf(fns: List<ScriptFunction>): ScriptFunctionRegistry =
        ScriptFunctionRegistry(
            SpiRegistry(PluginStateSource { true }),
            listOf(ScriptFunctionContributor { fns }),
        )

    @Test
    fun `JS 标识符规则黄金向量（防止白名单被放宽成任意字符串）`() {
        identifierGolden.forEach { (candidate, allowed) ->
            assertEquals(
                allowed,
                ScriptFunctionRegistry.JS_IDENTIFIER.matches(candidate),
                "JS_IDENTIFIER 对 [$candidate] 的判定偏离冻结向量",
            )
        }
    }

    @Test
    fun `保留键全集冻结（增删都须显式评审）`() {
        assertEquals(reservedGolden, ScriptFunctionRegistry.RESERVED_KEYS, "保留键集合与冻结向量不一致")
    }

    @Test
    fun `每个保留键在 name 与 namespace 双面都被注册期拒绝（阳性对照）`() {
        reservedGolden.forEach { key ->
            listOf(
                "name" to ScriptFunction("kx", key, 0) { HostResult.Null },
                "namespace" to ScriptFunction(key, "safe", 0) { HostResult.Null },
            ).forEach { (side, fn) ->
                val ex =
                    assertFailsWith<IllegalArgumentException>("[$side=$key] 必须被注册期拒绝") {
                        registryOf(listOf(fn))
                    }
                assertTrue(
                    ex.message.orEmpty().contains("保留键"),
                    "[$side=$key] 拒绝原因须指明保留键，实际：${ex.message}",
                )
            }
        }
    }

    @Test
    fun `合法键仍可注册（白名单不得收得过死）`() {
        val legal = listOf("dist", "_private", "\$dollar", "a1_B2")
        val fns = legal.map { name -> ScriptFunction("kx", name, 0) { HostResult.Null } }
        assertEquals(legal.map { "kx.$it" }.toSet(), registryOf(fns).functionNames())
    }

    @Test
    fun `求值侧只暴露已注册宿主函数（未注册函数与命名空间不可达）`() {
        val evaluator =
            BoundScriptEvaluator(
                registryOf(listOf(ScriptFunction("kx", "safe", 0) { HostResult.Num(7.0) })),
            )
        val hit = evaluator.evaluate("function evaluate(ctx){ return kx.safe() }")
        assertEquals(7.0, (hit as Number).toDouble(), "已注册宿主函数必须可调用")
        assertFailsWith<ScriptEvaluationException> {
            evaluator.evaluate("function evaluate(ctx){ return kx.nope() }")
        }
        assertFailsWith<ScriptEvaluationException> {
            evaluator.evaluate("function evaluate(ctx){ return other.safe() }")
        }
    }
}
