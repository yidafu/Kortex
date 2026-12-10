package dev.yidafu.kortex.script

import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.runBlocking

/*
 * 沙箱行为面（P3.1 验证门禁 = 超时/配额/异常隔离；互操作三契约逐条钉死）：
 * 真 QuickJS 运行时（JNI——无容器依赖），行为基线对齐原仓 ScriptEvaluatorTest。
 */

class BoundScriptEvaluatorTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun limits(
            timeoutMillis: Long = 100,
            memoryLimitBytes: Long = 32L * 1024 * 1024,
            scriptMaxBytes: Long = 64L * 1024,
        ) = ScriptLimits(timeoutMillis, memoryLimitBytes, scriptMaxBytes)

        fun evaluator(contributors: List<ScriptFunctionContributor> = emptyList()): BoundScriptEvaluator =
            BoundScriptEvaluator(ScriptFunctionRegistry(SpiRegistry(PluginStateSource { true }), contributors))

        val ok = "function evaluate(ctx){ return ctx.amount * 2 }"

        /** number 回值按 Number 收口（JNI 整数实参以 Long 到达——契约①防御同款） */
        fun num(value: Any?): Double = (value as Number).toDouble()

        test("求值基础形态（number 权威载体 Double）") {
            val e = evaluator()
            num(e.evaluate("function evaluate(ctx){ return 1 + 2 }")) shouldBe 3.0
            e.evaluate("function evaluate(ctx){ return '文本' }") shouldBe "文本"
            e.evaluate("function evaluate(ctx){ return ctx.amount > 0 }", variables = mapOf("amount" to 1)) shouldBe true
            e.evaluate("function evaluate(ctx){ return undefined }").shouldBeNull()
            e.evaluate("var evaluate = 1;", variables = emptyMap()).shouldBeNull() // 入口非函数 → undefined → null
        }

        test("ctx 扁平面与 payload 通道") {
            val e = evaluator()
            e.evaluate(
                "function evaluate(ctx){ return Object.keys(JSON.parse(ctx.payload)).filter(k => k !== 'initiator').sort().join(',') }",
                variables = mapOf("b" to 1, "a" to "x", "initiator" to "u"),
            ) shouldBe "a,b"
            // null 变量缺席（B3 继承：不注入 → undefined）
            e.evaluate(
                "function evaluate(ctx){ return ctx.gone === undefined ? 'missing' : 'present' }",
                variables = mapOf("gone" to null),
            ) shouldBe "missing"
            // 集合 = JSON 文本唯一过界形态
            num(
                e.evaluate(
                    "function evaluate(ctx){ return JSON.parse(ctx.tags).length }",
                    variables = mapOf("tags" to listOf("a", "b")),
                ),
            ) shouldBe 2.0
            // BigDecimal 降 Double
            num(e.evaluate(ok, variables = mapOf("amount" to BigDecimal("3")))) shouldBe 6.0
            // Map 变量 → 对象 JSON
            e.evaluate(
                "function evaluate(ctx){ return JSON.parse(ctx.meta).k }",
                variables = mapOf("meta" to mapOf("k" to "v")),
            ) shouldBe "v"
            // 其余类型 toString
            e.evaluate(
                "function evaluate(ctx){ return ctx.dur }",
                variables =
                    mapOf(
                        "dur" to Duration.ofSeconds(1),
                    ),
            ) shouldBe "PT1S"
        }

        test("超时中断且损害不跨求值传播") {
            val e = evaluator()
            val ex =
                shouldThrow<ScriptEvaluationException> {
                    e.evaluate(
                        "function evaluate(ctx){ while (true) { } }",
                        limits = limits(timeoutMillis = 50),
                    )
                }
            ex.message!!.shouldContain("超时")
            num(e.evaluate("function evaluate(ctx){ return 1 + 2 }")) shouldBe 3.0
        }

        test("内存超限中断") {
            val e = evaluator()
            shouldThrow<ScriptEvaluationException> {
                e.evaluate(
                    "function evaluate(ctx){ var a = []; while (true) { a.push(new Array(10000).fill('x')); } return 1 }",
                    limits = limits(timeoutMillis = 5_000, memoryLimitBytes = 2L * 1024 * 1024),
                )
            }
            num(e.evaluate("function evaluate(ctx){ return 1 + 2 }")) shouldBe 3.0
        }

        test("编译校验四形态") {
            val e = evaluator()
            e.compile("function evaluate(ctx){ return 1 }").shouldBeNull()
            e.compile("function evaluate(ctx){")!!.shouldContain("SyntaxError") // 语法错
            e.compile("var x = 1;")!!.shouldContain("入口缺失")
            e.compile("function evaluate(ctx){ return Math.random() }")!!.shouldContain("不可复现")
            e
                .compile("function evaluate(ctx){ return 1 }", limits = limits(scriptMaxBytes = 8))!!
                .shouldContain("体积超上限")
        }

        test("KxError 结构化拒绝还原") {
            val e = evaluator()
            val ex =
                shouldThrow<ScriptRejectException> {
                    e.evaluate("function evaluate(ctx){ throw new KxError('form.field.range', '值必须大于 0') }")
                }
            ex.messageKey shouldBe "form.field.range"
            ex.detail shouldBe "值必须大于 0"
        }

        test("未注册函数与未注册命名空间") {
            val e = evaluator()
            val ex = shouldThrow<ScriptEvaluationException> { e.evaluate("function evaluate(ctx){ return kx.nope(1) }") }
            ex.message!!.shouldContain("求值失败")
        }

        test("宿主函数值域五型（契约①）") {
            val e =
                evaluator(
                    listOf(
                        ScriptFunctionContributor {
                            listOf(
                                ScriptFunction("kx", "dist", 2) { HostResult.Num(42.5) },
                                ScriptFunction("kx", "label", 0) { HostResult.Text("标签") },
                                ScriptFunction("kx", "flag", 0) { HostResult.Flag(true) },
                                ScriptFunction("kx", "maybe", 0) { HostResult.Null },
                                ScriptFunction("kx", "data", 0) { HostResult.Json("""{"n":2}""") },
                                ScriptFunction("", "fallbackNs", 0) { HostResult.Num(1.0) }, // 空命名空间 → 缺省 kx
                            )
                        },
                    ),
                )
            num(e.evaluate("function evaluate(ctx){ return kx.dist(1, 2) }")) shouldBe 42.5
            e.evaluate("function evaluate(ctx){ return kx.label() + kx.dist(0, 0) }") shouldBe "标签42.5"
            e.evaluate("function evaluate(ctx){ return kx.flag() }") shouldBe true
            e.evaluate("function evaluate(ctx){ return kx.maybe() }").shouldBeNull()
            num(e.evaluate("function evaluate(ctx){ return JSON.parse(kx.data()).n }")) shouldBe 2.0
            num(e.evaluate("function evaluate(ctx){ return kx.fallbackNs() }")) shouldBe 1.0
        }

        test("宿主异常透传脚本侧可捕获（契约② KX-HOST-ERR）") {
            val e =
                evaluator(
                    listOf(
                        ScriptFunctionContributor {
                            listOf(
                                ScriptFunction("kx", "boom", 0) { throw IllegalStateException("越域拒绝") },
                                ScriptFunction("kx", "badArg", 1) { args ->
                                    throw IllegalArgumentException("dist.参数名：入参 ${args.firstOrNull()}")
                                },
                            )
                        },
                    ),
                )
            // 脚本捕获宿主异常（前缀可辨）→ 返回值照常（纯函数语义接受）
            val caught =
                e.evaluate(
                    """
                    function evaluate(ctx){
                      try { kx.boom() } catch (e) {
                        return String(e.message).indexOf('KX-HOST-ERR') >= 0 ? 'host-err' : 'other';
                      }
                    }
                    """.trimIndent(),
                )
            caught shouldBe "host-err"
            // 未捕获重抛 → Kotlin 侧求值失败（保底不还原、message 可读）
            val rethrow = shouldThrow<ScriptEvaluationException> { e.evaluate("function evaluate(ctx){ return kx.boom() }") }
            (rethrow.message!!.contains("KX-HOST-ERR") || rethrow.message!!.contains("越域拒绝")) shouldBe true
            // 入参缺陷（IllegalArgumentException 携 函数名.参数名）同样透传
            val badArg = shouldThrow<ScriptEvaluationException> { e.evaluate("function evaluate(ctx){ return kx.badArg('x') }") }
            (badArg.message!!.contains("dist.参数名") || badArg.message!!.contains("KX-HOST-ERR")) shouldBe true
        }

        test("并发求值上下文互不串味（契约④）") {
            val e = evaluator()
            // 结果收集回主线程断言（2026-12-06 审查修复：worker 线程体内断言失败会被 join() 静默吞掉——契约④零正向验证）
            val results = ConcurrentLinkedQueue<Pair<Int, Double>>()
            val threads =
                (1..4).map { i ->
                    Thread {
                        repeat(5) {
                            results.add(i to num(e.evaluate(ok, variables = mapOf("amount" to i))))
                        }
                    }
                }
            threads.forEach { it.start() }
            threads.forEach { it.join() }
            results.size.shouldBe(20, "20 次并发求值须全部返回（线程内抛错即缺额）")
            results.forEach { (amount, value) ->
                value.shouldBe((amount * 2).toDouble(), "ctx 变量串味：amount=$amount")
            }
        }

        test("buildWriteData 入口共用底座（E2 面）") {
            val e = evaluator()
            val r =
                e.evaluate(
                    "function buildWriteData(ctx){ return ctx.qty * 3 }",
                    entryFunction = "buildWriteData",
                    variables =
                        mapOf(
                            "qty" to 2,
                        ),
                )
            num(r) shouldBe 6.0
            e.evaluate("function buildWriteData(ctx){ return 1 }").shouldBeNull() // evaluate 入口缺席 → undefined
            e.compile("function buildWriteData(ctx){ return 1 }", entryFunction = "buildWriteData").shouldBeNull()
        }

        test("jsonLiteral 递归复合值") {
            val e = evaluator()
            val r =
                e.evaluate(
                    "function evaluate(ctx){ return JSON.parse(ctx.grid).rows.filter(r => r.on).length }",
                    variables = mapOf("grid" to mapOf("rows" to listOf(mapOf("on" to true), mapOf("on" to false)))),
                )
            num(r) shouldBe 1.0
        }

        test("值域全类型过界（契约①全臂）") {
            val e = evaluator()
            val vars: Map<String, Any?> =
                mapOf(
                    "i" to 1,
                    "l" to 2L,
                    "f" to 0.5f,
                    "d" to 1.5,
                    "b" to true,
                    "s" to "x",
                    "bi" to BigInteger("3"),
                    "bd" to BigDecimal("2.5"),
                    "arr" to arrayOf("1", "2"), // Array<*> 臂（原始类型数组不经 Array 分支且 detekt 拒装箱）
                    "payload" to "直连键被扁平面跳过",
                )
            e.evaluate(
                "function evaluate(ctx){ return [typeof ctx.i, typeof ctx.l, typeof ctx.f, typeof ctx.d, typeof ctx.bi, typeof ctx.bd, typeof ctx.b, typeof ctx.s].join(',') }",
                variables = vars,
            ) shouldBe "number,number,number,number,number,number,boolean,string"
            // payload 键被扁平面跳过（保留 JSON 通道原义）+ 数组 JSON 文本 + Long/Float/BigInteger 的 jsonLiteral 臂
            e.evaluate(
                "function evaluate(ctx){ const p = JSON.parse(ctx.payload); return [typeof p.arr, p.l + p.f, p.bi].join('|') }",
                variables = vars,
            ) shouldBe "object|2.5|3"
            num(e.evaluate("function evaluate(ctx){ return JSON.parse(ctx.arr).length }", variables = vars)) shouldBe 2.0
        }

        test("null 与空 message 异常面") {
            val e = evaluator()
            // 无 message 的原生 Error → QuickJsException.message 为 null → orEmpty 空串走通用失败
            shouldThrow<ScriptEvaluationException> { e.evaluate("function evaluate(ctx){ throw new Error() }") }
            e.compile("function evaluate(ctx){ throw new Error() }")!!.shouldContain("Error") // 编译侧同臂（探针期抛出）
            // 宿主异常空 message → KX-HOST-ERR 前缀保底可辨
            val boom =
                evaluator(
                    listOf(ScriptFunctionContributor { listOf(ScriptFunction("kx", "boom", 0) { throw IllegalStateException("") }) }),
                )
            boom.compile("function evaluate(ctx){ return kx.boom() }") shouldBe "KX-HOST-ERR:"
        }

        test("重复关闭容错（internal 测试缝）") {
            val e = evaluator()
            runBlocking {
                val js = e.createRuntime()
                // 关停臂语义 = 不抛（closeQuietly 内部 runCatching 吞原生 close 异常）；裸调用即失败可见面——
                // 抛出即红并带原生栈。不用 assertDoesNotThrow 包裹：该断言只收非 suspend 块，
                // 而 createRuntime/closeQuietly 是 internal suspend fun（BoundScriptEvaluator.kt:147/150）。
                e.closeQuietly(js)
                // 重复关停竞态臂：二次关停幂等不抛（创建锁内的 close 容错面）
                e.closeQuietly(js)
            }
        }

        test("嵌套 null 元素缺席（payload 与数组）") {
            val e = evaluator()
            val r =
                e.evaluate(
                    "function evaluate(ctx){ const p = JSON.parse(ctx.payload); return [p.arr.length, JSON.stringify(p.m)].join('|') }",
                    variables =
                        mapOf(
                            "arr" to listOf(1, null),
                            "m" to mapOf("k" to null, "j" to 1),
                        ),
                )
            r shouldBe "1|{\"j\":1}"
            // 数组含 null 元素：扁平面与 payload 双通道一致缺席（1 + 1 = 2）
            num(
                e.evaluate(
                    "function evaluate(ctx){ return JSON.parse(ctx.a2).length + JSON.parse(ctx.payload).a2.length }",
                    variables = mapOf("a2" to arrayOf("x", null)),
                ),
            ) shouldBe 2.0
        }

        test("裸 Error 转述 KX-ERR 前缀（无冒号形态 detail 空）") {
            val e = evaluator()
            val ex = shouldThrow<ScriptRejectException> { e.evaluate("function evaluate(ctx){ throw new Error('KX-ERR:flat') }") }
            ex.messageKey shouldBe "flat"
            ex.detail shouldBe ""
        }

        test("空 KxError 双空字段") {
            val e = evaluator()
            val ex = shouldThrow<ScriptRejectException> { e.evaluate("function evaluate(ctx){ throw new KxError() }") }
            ex.messageKey shouldBe ""
            ex.detail shouldBe ""
        }

        test("发布试算口径脚本（三键形态）") {
            val e = evaluator()
            val script = "function evaluate(ctx){ return ctx.amount > 100 ? '超标' : '正常' }"
            e.compile(script).shouldBeNull()
            e.evaluate(script, variables = mapOf("amount" to 1, "initiator" to "publish-check")) shouldBe "正常"
        }
    })
