package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.modeling.form.core.port.ScriptEvaluator
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** #9 脚本三键与旧键拦截（行为对齐原仓 checkScripts：编译/零值试算/legacy 递归扫描） */
class Check09ScriptsTest {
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

    private fun field(ext: kotlinx.serialization.json.JsonElement?) =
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

    private fun ctxOf(row: FormFieldRow) =
        PublishContext(
            dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow(
                1L,
                "f",
                "表单",
                null,
                null,
                null,
                dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus.DRAFT,
                0,
                false,
                false,
                dev.yidafu.kortex.design.modeling.form.domain.table.FormSource.CUSTOM,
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

    @Test
    fun `无脚本与空 ext 直过`() {
        val check = Check09Scripts(FakeEvaluator())
        assertTrue(check.check(ctxOf(field(null))).isEmpty())
        assertTrue(check.check(ctxOf(field(buildJsonObject { put("label", "x") }))).isEmpty())
        assertTrue(check.check(ctxOf(field(buildJsonObject { put("computeScript", "  ") }))).isEmpty()) // 空白 = 未配置
    }

    @Test
    fun `编译失败文案进 issue`() {
        val check = Check09Scripts(FakeEvaluator(compileResult = "SyntaxError: expecting ';'"))
        val issues = check.check(ctxOf(field(buildJsonObject { put("computeScript", "function evaluate(ctx){") })))
        assertEquals(1, issues.size)
        assertEquals("9", issues.first().checkId)
        assertTrue(issues.first().message.contains("SyntaxError"))
        assertTrue(issues.first().message.contains("computeScript"))
        assertTrue(issues.first().message.contains("amount"))
    }

    @Test
    fun `试算异常文案进 issue`() {
        val check =
            Check09Scripts(
                FakeEvaluator(evaluateAction = { throw IllegalStateException("脚本求值超时（100ms）") }),
            )
        val issues = check.check(ctxOf(field(buildJsonObject { put("validateScript", "function evaluate(ctx){ while(true){} }") })))
        assertEquals(1, issues.size)
        assertTrue(issues.first().message.contains("超时"))
    }

    @Test
    fun `试算正常返回值丢弃零 issue`() {
        val check = Check09Scripts(FakeEvaluator(evaluateAction = { "任意值" }))
        assertTrue(check.check(ctxOf(field(buildJsonObject { put("defaultValueScript", "function evaluate(ctx){ return 1 }") }))).isEmpty())
    }

    @Test
    fun `旧表达式键递归拦截（嵌套同样命中）`() {
        val check = Check09Scripts(FakeEvaluator())
        val ext = buildJsonObject { put("nested", buildJsonObject { put("computeRule", "amount * 0.13") }) }
        val issues = check.check(ctxOf(field(ext)))
        assertEquals(1, issues.size)
        assertTrue(issues.first().message.contains("computeRule"))
        assertTrue(issues.first().message.contains("请改写为 function evaluate(ctx)"))
    }

    @Test
    fun `试算 null 回值零 issue（形态校验只看异常）`() {
        val check = Check09Scripts(FakeEvaluator(evaluateAction = { null }))
        assertTrue(check.check(ctxOf(field(buildJsonObject { put("validateScript", "function evaluate(ctx){ return }") }))).isEmpty())
    }

    @Test
    fun `样例值全 dataType 臂`() {
        val check = Check09Scripts(FakeEvaluator())
        assertEquals(1, check.sampleByType("integer"))
        assertEquals(1, check.sampleByType("decimal"))
        assertEquals(1, check.sampleByType("money"))
        assertEquals(true, check.sampleByType("boolean"))
        assertEquals("2026-01-01T00:00:00Z", check.sampleByType("date"))
        assertEquals("2026-01-01T00:00:00Z", check.sampleByType("datetime"))
        assertEquals("sample", check.sampleByType("string"))
        assertEquals("sample", check.sampleByType("subtable"))
    }

    @Test
    fun `truncate 上限`() {
        val check = Check09Scripts(FakeEvaluator())
        assertEquals("x", check.truncate("x"))
        assertEquals(65, check.truncate("x".repeat(80)).length) // 64 + 省略号
    }
}
