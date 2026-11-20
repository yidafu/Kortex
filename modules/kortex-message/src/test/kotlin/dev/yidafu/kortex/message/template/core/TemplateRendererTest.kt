package dev.yidafu.kortex.message.template.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/*
 * 模板渲染纯函数单测（消息通知域核心设计 §2.5.2——双模式语义 + 占位正则 + 缺键异常承载面）。
 */
class TemplateRendererTest {
    @Test
    fun `render 宽松——已知键替换未知键保留原样`() {
        val out = TemplateRenderer.render("工单 {{businessKey}}（{{title}}）含未知 {{ghost}}", mapOf("businessKey" to "BK-1", "title" to "告警"))
        assertEquals("工单 BK-1（告警）含未知 {{ghost}}", out)
    }

    @Test
    fun `render 空白容忍占位内空格`() {
        val out = TemplateRenderer.render("A {{ title }} B", mapOf("title" to "t"))
        assertEquals("A t B", out)
    }

    @Test
    fun `renderStrict 残留占位抛异常且 missingKeys 去重保序`() {
        val ex =
            assertFailsWith<TemplateRenderException> {
                TemplateRenderer.renderStrict("{{b}}-{{a}}-{{b}}-{{ok}}", mapOf("ok" to "1"))
            }
        assertEquals(listOf("b", "a"), ex.missingKeys, "missingKeys 去重保序")
        assertTrue(ex.message!!.contains("b,a"))
    }

    @Test
    fun `renderStrict 全键在位整文替换`() {
        val out = TemplateRenderer.renderStrict("{{a}}/{{b}}", mapOf("a" to "1", "b" to "2"))
        assertEquals("1/2", out)
    }

    @Test
    fun `占位正则边界——下划线点号合法与非法形态不匹配`() {
        // 合法键集 a-zA-Z0-9_.
        assertEquals("x", TemplateRenderer.render("{{dispatch.handler_x.1}}", mapOf("dispatch.handler_x.1" to "x")))
        // 非法形态（连字符/空键/花括号单层）不消费——原样保留
        val raw = "A {{a-b}} B {{}} C {single} D"
        assertEquals(raw, TemplateRenderer.render(raw, emptyMap()))
    }
}
