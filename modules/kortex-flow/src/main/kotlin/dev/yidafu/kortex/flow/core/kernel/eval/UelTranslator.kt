package dev.yidafu.kortex.flow.core.kernel.eval

/**
 * UEL 子集 → JS 单点翻译器（FL2：T0 条件正文 = UEL 比较子集 `${a == true}` 形态——变量引用 +
 * 比较 / 逻辑，无函数调用；求值单栈 QuickJS 经本翻译器进入，§2.3 表达式栈）。
 *
 * 语法超集在发布期 V4 拦截；运行期残余（防御纵深）抛 [IllegalConditionException] → 50001。
 */
object UelTranslator {
    /** UEL 关键字 → JS 运算符（词边界映射——变量名含关键字子串不受影响） */
    private val keywordOperators =
        mapOf(
            "eq" to "==",
            "ne" to "!=",
            "lt" to "<",
            "gt" to ">",
            "ge" to ">=",
            "le" to "<=",
            "and" to "&&",
            "or" to "||",
            "not" to "!",
            "div" to "/",
            "mod" to "%",
        )

    /** 翻译后 JS 表达式合法字符集（白名单外 = 语法超集拒收；T0 无函数调用面——括号一并拒收） */
    private val jsCharset = Regex("^[A-Za-z0-9_.\\[\\]'\"\\s<>=!&|+\\-*/%,]+$")

    /** T0 不含的 UEL 运算（empty / 关键字 instanceof 等）——显式拒收清单 */
    private val unsupported = Regex("\\b(empty|instanceof|matches|contains)\\b")

    /**
     * `${<UEL 表达式>}` → JS 表达式。
     * @throws IllegalConditionException 非包裹形态 / 空表达式 / 嵌套插值 / 超子集语法
     */
    fun translate(source: String): String {
        val trimmed = source.trim()
        if (!trimmed.startsWith("\${") || !trimmed.endsWith("}")) {
            throw IllegalConditionException("UEL 条件须为 \${...} 包裹形态：$source")
        }
        val body = trimmed.substring(2, trimmed.length - 1).trim()
        if (body.isEmpty()) {
            throw IllegalConditionException("UEL 条件体为空：$source")
        }
        if (body.contains("\${") || body.contains('}')) {
            throw IllegalConditionException("UEL 条件体不允许嵌套插值：$source")
        }
        if (unsupported.containsMatchIn(body)) {
            throw IllegalConditionException("T0 UEL 子集不含该运算符：$source")
        }
        val translated = keywordOperators.entries.fold(body) { acc, (kw, op) -> acc.replace("\\b$kw\\b".toRegex(), " $op ") }
        val normalized = translated.replace(Regex("\\s+"), " ").trim()
        if (!jsCharset.matches(normalized)) {
            throw IllegalConditionException("条件语法超出 T0 UEL 比较子集：$source")
        }
        return normalized
    }
}

/** 条件语法非法（发布期 V4 / 运行期防御 50001 共用异常体） */
class IllegalConditionException(
    message: String,
) : RuntimeException(message)
