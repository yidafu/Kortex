package dev.yidafu.kortex.design.modeling.form.core.publish

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.springframework.stereotype.Component

/*
 * #8 条件必填/联动引用字段存在性：ext_json 的 conditions / requiredCondition / linkage
 * 三键下任意 field / fieldKey 字符串值必须 ∈ 当前行集键。
 */
@Component
class Check08Conditions : FormPublishCheck {
    private val conditionKeys = setOf("conditions", "requiredCondition", "linkage")

    override val order: Int = 8

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        val knownKeys = ctx.rows.map { it.fieldKey }.toSet()
        return ctx.rows.flatMap { row ->
            val ext = row.extJson as? JsonObject ?: return@flatMap emptyList<PublishIssueValue>()
            val refs =
                ext.keys.intersect(conditionKeys).flatMap { key -> referencedFields(ext.getValue(key)) }
            refs.filter { it !in knownKeys }.distinct().map { ref ->
                PublishIssueValue.error("8", "条件引用字段不存在：$ref（字段 ${row.fieldKey}）", row.fieldKey)
            }
        }
    }

    /** 递归收集 field / fieldKey 键的字符串值（结构不预设——联动 DSL 形态随 P5.3 定稿） */
    private fun referencedFields(element: JsonElement): List<String> =
        when (element) {
            is JsonObject -> {
                element.entries.flatMap { (key, value) ->
                    when {
                        (key == "field" || key == "fieldKey") && value is JsonPrimitive && value.isString -> {
                            listOf(value.content)
                        }

                        else -> {
                            referencedFields(value)
                        }
                    }
                }
            }

            is JsonArray -> {
                element.flatMap { referencedFields(it) }
            }

            else -> {
                emptyList()
            }
        }
}
