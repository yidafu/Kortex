package dev.yidafu.kortex.dispatch.infra

import dev.yidafu.kortex.dispatch.api.ExpressionEvaluator
import dev.yidafu.kortex.script.BoundScriptEvaluator
import org.springframework.stereotype.Component

/*
 * 表达式求值端口适配（D2 单栈：condition_script / EXPRESSION 分派器 / kx:* 上下文共用
 * kortex-script 求值底座——分派域核心设计 §2.4.5 端口表「表单域 P3 共用同一门面」）。
 * 异常不在此收口——调用面按「表达式异常 = 空结果」语义消化（§2.4.3 EXPRESSION 行）。
 */

@Component
class ScriptExpressionEvaluator(
    private val evaluator: BoundScriptEvaluator,
) : ExpressionEvaluator {
    override fun evaluate(
        script: String,
        entryFunction: String,
        variables: Map<String, Any?>,
    ): Any? = evaluator.evaluate(script, entryFunction, variables)

    override fun compile(
        script: String,
        entryFunction: String,
    ): String? = evaluator.compile(script, entryFunction)
}
