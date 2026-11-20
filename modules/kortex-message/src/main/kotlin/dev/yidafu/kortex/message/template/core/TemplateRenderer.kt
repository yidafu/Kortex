package dev.yidafu.kortex.message.template.core

/*
 * 模板渲染纯函数（消息通知域核心设计 §2.5.2——原仓 TemplateRenderer.kt:33-89 签名不动；
 * 无状态 object）。占位符 `{{key}}`；双模式：render 宽松（已知键替换、未知键保留原样可排查
 * ——预览 / C-36 第三级原文兜底态消费）/ renderStrict 严格（宽松替换后产物仍含 `{{...}}` 残留
 * = 上下文缺键即抛 TemplateRenderException〔missingKeys 去重保序〕——投递面唯一消费方，C-36
 * 裁定：残留占位为常见运营错误须投递面拦截）。
 * 缺省值与转义语义（如实声明，防过度预期）：无「变量缺省值替换」机制；无转义层——占位替换
 * 为纯文本替换，渠道侧转义由渠道适配器承担（站内信纯文本）。
 */
object TemplateRenderer {
    /** 占位正则（原仓 TemplateRenderer.kt:33 同式——键集 a-zA-Z0-9_.） */
    private val PLACEHOLDER = Regex("""\{\{\s*([a-zA-Z0-9_.]+)\s*}}""")

    /** 宽松渲染：已知键替换、未知键保留原样（test-send 预览态 / 原文兜底态） */
    fun render(
        template: String,
        context: Map<String, String?>,
    ): String = PLACEHOLDER.replace(template) { match -> context[match.groupValues[1]] ?: match.value }

    /** 严格渲染：残留占位 = 上下文缺键即抛（missingKeys 去重保序）——投递面唯一消费方 */
    fun renderStrict(
        template: String,
        context: Map<String, String?>,
    ): String {
        val missing = LinkedHashSet<String>()
        val rendered =
            PLACEHOLDER.replace(template) { match ->
                val key = match.groupValues[1]
                val value = context[key]
                if (value == null) {
                    missing.add(key)
                    match.value
                } else {
                    value
                }
            }
        if (missing.isNotEmpty()) throw TemplateRenderException(missing.toList())
        return rendered
    }
}

/** 严格渲染缺键异常（missingKeys 去重保序；投递面按回退链消化，消息不丢——C-36 验收 3） */
class TemplateRenderException(
    val missingKeys: List<String>,
) : RuntimeException("模板渲染缺键（投递面拦截）：${missingKeys.joinToString(",")}")
