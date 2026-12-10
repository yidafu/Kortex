package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.modeling.form.core.port.ScriptEvaluator
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormSource
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** #9 脚本三键与旧键拦截（行为对齐原仓 checkScripts：编译/零值试算/legacy 递归扫描） */

class Check09ScriptsTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun field(ext: JsonElement?) =
            FormFieldRow(
                1L,
                "f",
                "amount",
                null,
                "金额",
                "decimal",
                "number-input",
                false,
                false,
                false,
                null,
                true,
                null,
                "NONE",
                0,
                null,
                false,
                ext,
                0,
                "t",
                OffsetDateTime.now(),
                "t",
                OffsetDateTime.now(),
            )

        fun ctxOf(row: FormFieldRow) =
            PublishContext(
                FormDefRow(
                    1L,
                    "f",
                    "表单",
                    null,
                    null,
                    null,
                    FormStatus.DRAFT,
                    0,
                    false,
                    false,
                    FormSource.CUSTOM,
                    0,
                    "t",
                    OffsetDateTime.now(),
                    "t",
                    OffsetDateTime.now(),
                ),
                listOf(row),
                emptyList(),
                emptyList(),
                null,
                false,
                { null },
                null,
                emptyList(),
            )
        test("无脚本与空 ext 直过") {
            val check = Check09Scripts(FakeEvaluator())
            (check.check(ctxOf(field(null))).isEmpty()) shouldBe true
            (check.check(ctxOf(field(buildJsonObject { put("label", "x") }))).isEmpty()) shouldBe true
            (check.check(ctxOf(field(buildJsonObject { put("computeScript", "  ") }))).isEmpty()) shouldBe true // 空白 = 未配置
        }
        test("编译失败文案进 issue") {
            val check = Check09Scripts(FakeEvaluator(compileResult = "SyntaxError: expecting ';'"))
            val issues = check.check(ctxOf(field(buildJsonObject { put("computeScript", "function evaluate(ctx){") })))
            (issues.size) shouldBe (1)
            (issues.first().checkId) shouldBe ("9")
            (issues.first().message.contains("SyntaxError")) shouldBe true
            (issues.first().message.contains("computeScript")) shouldBe true
            (issues.first().message.contains("amount")) shouldBe true
        }
        test("试算异常文案进 issue") {
            val check =
                Check09Scripts(
                    FakeEvaluator(evaluateAction = { throw IllegalStateException("脚本求值超时（100ms）") }),
                )
            val issues = check.check(ctxOf(field(buildJsonObject { put("validateScript", "function evaluate(ctx){ while(true){} }") })))
            (issues.size) shouldBe (1)
            (issues.first().message.contains("超时")) shouldBe true
        }
        test("试算正常返回值丢弃零 issue") {
            val check = Check09Scripts(FakeEvaluator(evaluateAction = { "任意值" }))
            (
                check
                    .check(
                        ctxOf(field(buildJsonObject { put("defaultValueScript", "function evaluate(ctx){ return 1 }") })),
                    ).isEmpty()
            ) shouldBe
                true
        }
        test("旧表达式键递归拦截（嵌套同样命中）") {
            val check = Check09Scripts(FakeEvaluator())
            val ext = buildJsonObject { put("nested", buildJsonObject { put("computeRule", "amount * 0.13") }) }
            val issues = check.check(ctxOf(field(ext)))
            (issues.size) shouldBe (1)
            (issues.first().message.contains("computeRule")) shouldBe true
            (issues.first().message.contains("请改写为 function evaluate(ctx)")) shouldBe true
        }
        test("试算 null 回值零 issue（形态校验只看异常）") {
            val check = Check09Scripts(FakeEvaluator(evaluateAction = { null }))
            (check.check(ctxOf(field(buildJsonObject { put("validateScript", "function evaluate(ctx){ return }") }))).isEmpty()) shouldBe
                true
        }
        test("样例值全 dataType 臂") {
            val check = Check09Scripts(FakeEvaluator())
            (check.sampleByType("integer")) shouldBe (1)
            (check.sampleByType("decimal")) shouldBe (1)
            (check.sampleByType("money")) shouldBe (1)
            (check.sampleByType("boolean")) shouldBe (true)
            (check.sampleByType("date")) shouldBe ("2026-01-01T00:00:00Z")
            (check.sampleByType("datetime")) shouldBe ("2026-01-01T00:00:00Z")
            (check.sampleByType("string")) shouldBe ("sample")
            (check.sampleByType("subtable")) shouldBe ("sample")
        }
        test("truncate 上限") {
            val check = Check09Scripts(FakeEvaluator())
            (check.truncate("x")) shouldBe ("x")
            (check.truncate("x".repeat(80)).length) shouldBe (65) // 64 + 省略号
        }
    })

private class FakeEvaluator(
    private val compileResult: String? = null,
    private val evaluateAction: () -> Any? = { null },
) : ScriptEvaluator {
    override fun compile(script: String): String? = compileResult

    override fun evaluate(
        script: String,
        variables: Map<String, Any?>,
    ): Any? = evaluateAction()
}
