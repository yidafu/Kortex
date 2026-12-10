package dev.yidafu.kortex.message.template.core

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/*
 * 模板渲染纯函数单测（双模式语义 + 占位正则 + 缺键异常承载面）。
 */
class TemplateRendererTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("render 宽松——已知键替换未知键保留原样") {
            val out = TemplateRenderer.render("工单 {{businessKey}}（{{title}}）含未知 {{ghost}}", mapOf("businessKey" to "BK-1", "title" to "告警"))
            out shouldBe "工单 BK-1（告警）含未知 {{ghost}}"
        }

        test("render 空白容忍占位内空格") {
            val out = TemplateRenderer.render("A {{ title }} B", mapOf("title" to "t"))
            out shouldBe "A t B"
        }

        test("renderStrict 残留占位抛异常且 missingKeys 去重保序") {
            val ex =
                shouldThrow<TemplateRenderException> {
                    TemplateRenderer.renderStrict("{{b}}-{{a}}-{{b}}-{{ok}}", mapOf("ok" to "1"))
                }
            withClue("missingKeys 去重保序") { ex.missingKeys shouldBe listOf("b", "a") }
            ex.message!!.shouldContain("b,a")
        }

        test("renderStrict 全键在位整文替换") {
            val out = TemplateRenderer.renderStrict("{{a}}/{{b}}", mapOf("a" to "1", "b" to "2"))
            out shouldBe "1/2"
        }

        test("占位正则边界——下划线点号合法与非法形态不匹配") {
            // 合法键集 a-zA-Z0-9_.
            TemplateRenderer.render("{{dispatch.handler_x.1}}", mapOf("dispatch.handler_x.1" to "x")) shouldBe "x"
            // 非法形态（连字符/空键/花括号单层）不消费——原样保留
            val raw = "A {{a-b}} B {{}} C {single} D"
            TemplateRenderer.render(raw, emptyMap()) shouldBe raw
        }
    })
