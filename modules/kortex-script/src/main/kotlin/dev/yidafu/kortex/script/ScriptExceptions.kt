package dev.yidafu.kortex.script

/*
 * 求值异常族（契约②异常通道；错误码映射归消费面——运行态写面 40958/40957 随 A4 落码）：
 * - ScriptRejectException = 脚本侧结构化拒绝（KxError 预注入构造器 → KX-ERR: 前缀还原）——
 *   messageKey + 文本封闭面，不开放脚本自选五位错误码/HTTP 状态；
 * - ScriptEvaluationException = 求值失败（语法/超时/内存/未注册函数/宿主缺陷）——消费面按域降级。
 */

/** 脚本结构化拒绝（validateScript 拒绝 = 字段校验失败；buildWriteData 拒绝 = 40957——映射归消费面） */
class ScriptRejectException(
    val messageKey: String,
    val detail: String,
) : RuntimeException("KX-ERR:$messageKey:$detail")

/** 求值失败（超时/内存超限/语法错/调用未注册函数/宿主实现缺陷——原样 message 透出） */
class ScriptEvaluationException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
