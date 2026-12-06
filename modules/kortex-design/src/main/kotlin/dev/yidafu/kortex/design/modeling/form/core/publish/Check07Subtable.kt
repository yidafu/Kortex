package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs
import org.springframework.stereotype.Component

/*
 * #7 子表两层（SUBTABLE 禁嵌 / 子列仅可挂子表字段下——M07 §12.2 D40）：
 * 与 #1 父存在性双闸；本条按行集结构独立兜底（含三层嵌套检测）。
 */
@Component
class Check07Subtable : FormPublishCheck {
    override val order: Int = 7

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        val byKey = ctx.rows.associateBy { it.fieldKey }
        return ctx.rows.flatMap { row ->
            val parentKey = row.parentFieldKey ?: return@flatMap emptyList<PublishIssueValue>()
            val parent = byKey[parentKey]
            when {
                parent == null -> {
                    listOf(PublishIssueValue.error("7", "子表列父字段不存在：$parentKey（字段 ${row.fieldKey}）", row.fieldKey))
                }

                parent.dataType != FieldKeySpecs.DATA_TYPE_SUBTABLE -> {
                    listOf(PublishIssueValue.error("7", "仅子表字段可挂子列（父字段 $parentKey 非 subtable）", row.fieldKey))
                }

                parent.parentFieldKey != null -> {
                    listOf(PublishIssueValue.error("7", "子表仅两层（字段 ${row.fieldKey} 为第三层嵌套）", row.fieldKey))
                }

                else -> {
                    emptyList()
                }
            }
        }
    }
}
