package dev.yidafu.kortex.message.infra

import dev.yidafu.kortex.message.rule.core.ExpressionEvaluator
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptLimits
import org.springframework.stereotype.Component

/*
 * 表达式求值端口适配（D2 单栈：condition_script / EXPRESSION 接收人共用 kortex-script 求值底座；显式
 * bean 名「messageScriptExpressionEvaluator」——dispatch.infra 同名类默认名冲突，app 装配实证）
 * ——消息通知域核心设计 §2.5.7 端口表 ExpressionEvaluator 行「P3 共用门面」；分派域
 * infra/ScriptExpressionEvaluator 同款形态）。缺省限额 = ScriptLimits.DEFAULT（100ms/32MB/64KB，
 * §2.5-② 匹配段 QuickJS 求值 100ms 超时约束内串行）。异常不在此收口——调用面按
 * 「条件异常 = fail-closed 不匹配 / EXPRESSION 异常 = 空集」语义消化（§2.5.1）。
 */

@Component("messageScriptExpressionEvaluator")
class ScriptExpressionEvaluator(
    private val evaluator: BoundScriptEvaluator,
) : ExpressionEvaluator {
    override fun evaluate(
        script: String,
        variables: Map<String, Any?>,
    ): Any? = evaluator.evaluate(script, BoundScriptEvaluator.DEFAULT_ENTRY, variables, ScriptLimits.DEFAULT)
}
