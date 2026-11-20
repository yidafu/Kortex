package dev.yidafu.kortex.message.rule.core

/*
 * 表达式求值端口（消息通知域核心设计 §2.5.7 端口表 ExpressionEvaluator 行——D2 ②栈 QuickJS
 * 共用门面；condition_script 与 EXPRESSION 接收人同栈，缺省限额 100ms/32MB/64KB）。
 * 接口缝保留（Tier-2 message.routing 同族——替换实现经装配层注入，§2.5.1 两段分离口径）；
 * 默认实现 = infra/ScriptExpressionEvaluator（kortex-script BoundScriptEvaluator 适配）。
 *
 * 求值异常语义（§2.5.1）：条件脚本异常/超时 = 不匹配（fail-closed——缺席放行会让全部条件规则
 * 失控误发）；EXPRESSION 接收人异常 = 空集（EMPTY_RECIPIENTS 留痕）。判别面归 [ExpressionVerdict]。
 */
interface ExpressionEvaluator {
    /**
     * 求值（ctx 扁平面变量注入；入口恒 function evaluate(ctx){...}）。
     * 抛出面 = 求值失败/超时（ScriptEvaluationException 族）——调用方按 fail-closed 消化。
     */
    fun evaluate(
        script: String,
        variables: Map<String, Any?>,
    ): Any?
}

/**
 * 求值结果判别纯函数（§2.5.1 条件脚本语义）：null = 不匹配；Boolean 直读；数字非零；
 * 字符串宽容 "true"/"1"；其余形态不匹配（fail-closed 缺省臂）。
 */
object ExpressionVerdict {
    fun normalize(raw: Any?): Boolean =
        when (raw) {
            null -> false
            is Boolean -> raw
            is Double -> raw != 0.0
            is String -> raw.equals("true", ignoreCase = true) || raw == "1"
            else -> false
        }
}
