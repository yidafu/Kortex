package dev.yidafu.kortex.script

import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/*
 * 宿主函数白名单自动化守卫（2026-11-15 审查批次 3）。
 *
 * 此前注册期规则只被「引用生产常量」的自证断言覆盖：把 JS_IDENTIFIER 放宽成 `.*`、把
 * RESERVED_KEYS 删空，既有测试仍可全绿，而沙箱的宿主函数面就此失守。本文件用**离线冻结
 * 黄金向量**钉死规则本身，并对每个保留键做 name / namespace 双面注册拒绝的阳性对照，
 * 最后在真 QuickJS 求值侧确认「只暴露已注册函数」。新增/删除保留键必须同步改这里的向量。
 *
 * 黄金向量的清单与常量逐字冻结——只换断言框架写法，不动任何期望值。
 */
class ScriptFunctionAllowlistGuardTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        /** JS 标识符规则冻结向量：$ 与下划线开头允许，其余非标识符形态一律拒绝 */
        val identifierGolden =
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
        val reservedGolden =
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

        fun registryOf(fns: List<ScriptFunction>): ScriptFunctionRegistry =
            ScriptFunctionRegistry(
                SpiRegistry(PluginStateSource { true }),
                listOf(ScriptFunctionContributor { fns }),
            )

        test("JS 标识符规则黄金向量（防止白名单被放宽成任意字符串）") {
            identifierGolden.forEach { (candidate, allowed) ->
                ScriptFunctionRegistry.JS_IDENTIFIER
                    .matches(candidate)
                    .shouldBe(allowed, "JS_IDENTIFIER 对 [$candidate] 的判定偏离冻结向量")
            }
        }

        test("保留键全集冻结（增删都须显式评审）") {
            withClue("保留键集合与冻结向量不一致") {
                ScriptFunctionRegistry.RESERVED_KEYS shouldBe reservedGolden
            }
        }

        test("每个保留键在 name 与 namespace 双面都被注册期拒绝（阳性对照）") {
            reservedGolden.forEach { key ->
                listOf(
                    "name" to ScriptFunction("kx", key, 0) { HostResult.Null },
                    "namespace" to ScriptFunction(key, "safe", 0) { HostResult.Null },
                ).forEach { (side, fn) ->
                    val ex = shouldThrow<IllegalArgumentException> { registryOf(listOf(fn)) }
                    withClue("[$side=$key] 拒绝原因须指明保留键，实际：${ex.message}") {
                        ex.message.orEmpty().shouldContain("保留键")
                    }
                }
            }
        }

        test("合法键仍可注册（白名单不得收得过死）") {
            val legal = listOf("dist", "_private", "\$dollar", "a1_B2")
            val fns = legal.map { name -> ScriptFunction("kx", name, 0) { HostResult.Null } }
            registryOf(fns).functionNames() shouldBe legal.map { "kx.$it" }.toSet()
        }

        test("求值侧只暴露已注册宿主函数（未注册函数与命名空间不可达）") {
            val evaluator =
                BoundScriptEvaluator(
                    registryOf(listOf(ScriptFunction("kx", "safe", 0) { HostResult.Num(7.0) })),
                )
            val hit = evaluator.evaluate("function evaluate(ctx){ return kx.safe() }")
            (hit as Number).toDouble().shouldBe(7.0, "已注册宿主函数必须可调用")
            // 沙箱拒绝面无错误码（ScriptExceptions 纯 message 载体）——钉生产归口前缀「脚本求值失败：」
            // （BoundScriptEvaluator.kt:80：QuickJsException 非 KX-ERR 臂；拒收态另走 ScriptRejectException）。
            // 登记：QuickJS 实测文案不回显被拒函数名（"TypeError: not a function"），标识符无从钉；
            // 「只暴露已注册函数」的判别力由上方阳性对照（kx.safe 可调用）+ 本臂仅函数名不同承载。
            val unknownFn =
                shouldThrow<ScriptEvaluationException> {
                    evaluator.evaluate("function evaluate(ctx){ return kx.nope() }")
                }
            withClue("未注册函数臂实际：${unknownFn.message}") {
                unknownFn.message.orEmpty().shouldContain("脚本求值失败：")
            }
            val unknownNs =
                shouldThrow<ScriptEvaluationException> {
                    evaluator.evaluate("function evaluate(ctx){ return other.safe() }")
                }
            withClue("未知命名空间臂实际：${unknownNs.message}") {
                unknownNs.message.orEmpty().shouldContain("脚本求值失败：")
            }
            withClue("未知命名空间臂须回显被拒命名空间：${unknownNs.message}") {
                unknownNs.message.orEmpty().shouldContain("other")
            }
        }
    })
