package dev.yidafu.kortex.design.modeling.form.core.port

import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptLimits
import org.springframework.stereotype.Component

/*
 * 表达式求值端口（表单域 §2.7.1 端口表 ScriptEvaluator 行；供给方 = kortex-script
 * BoundScriptEvaluator——P3.1 底座，2026-11-12 A3 批接线）：
 * 发布校验 #9 编译 + 零值试算（结果丢弃仅验形态）；运行态 E6/E2 求值随 A4 共用底座。
 */

interface ScriptEvaluator {
    /** 编译校验：通过 null；失败返回可直接进校验清单的错误文案 */
    fun compile(script: String): String?

    /** 零值试算（发布期空转——异常即文案，返回值丢弃仅验形态） */
    fun evaluate(
        script: String,
        variables: Map<String, Any?>,
    ): Any?
}

@Component
class QuickJsScriptEvaluatorAdapter(
    private val evaluator: BoundScriptEvaluator,
) : ScriptEvaluator {
    override fun compile(script: String): String? = evaluator.compile(script, limits = ScriptLimits.DEFAULT)

    override fun evaluate(
        script: String,
        variables: Map<String, Any?>,
    ): Any? = evaluator.evaluate(script, variables = variables, limits = ScriptLimits.DEFAULT)
}
