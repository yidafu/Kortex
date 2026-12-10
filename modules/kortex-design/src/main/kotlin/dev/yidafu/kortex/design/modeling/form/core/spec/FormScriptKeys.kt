package dev.yidafu.kortex.design.modeling.form.core.spec

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * 表单脚本三键（E6；行为对齐原仓 kortex-api FormScriptKeys）：
 * ext_json 自由 JSON 内的三个脚本键（入口恒 function evaluate(ctx)），旧表达式键残留 = 发布期
 * ERROR（促改写不自动翻译）。
 */

object FormScriptKeys {
    const val VALIDATE = "validateScript"

    const val COMPUTE = "computeScript"

    const val DEFAULT_VALUE = "defaultValueScript"

    val ALL = listOf(VALIDATE, COMPUTE, DEFAULT_VALUE)

    /** 旧表达式键（退役清单——命中即发布 ERROR） */
    val LEGACY_EXPRESSION_KEYS = listOf("validateExpression", "computeRule", "defaultValueExpression", "conditionExpression")

    /** 取脚本键文本（空白 = 未配置） */
    fun scriptOf(
        config: JsonElement?,
        key: String,
    ): String? {
        val obj = config as? JsonObject ?: return null
        val value = obj[key] as? JsonPrimitive ?: return null
        if (!value.isString) return null
        return value.content.takeIf { it.isNotBlank() }
    }

    /** 递归扫描旧表达式键残留（嵌套配置内命中同样拦截——原仓口径） */
    fun legacyKeyOf(element: JsonElement): String? =
        when (element) {
            is JsonObject -> {
                element.keys.firstOrNull { it in LEGACY_EXPRESSION_KEYS }
                    ?: element.values.firstNotNullOfOrNull { legacyKeyOf(it) }
            }

            is JsonArray -> {
                element.firstNotNullOfOrNull { legacyKeyOf(it) }
            }

            else -> {
                null
            }
        }
}
