package dev.yidafu.kortex.design.modeling.form.core.publish

import org.springframework.stereotype.Component

/** #5 组件兼容：ENABLED ∧ dataTypes ⊇ dataType（按键点查全量覆盖——U3 首页取样误报修正） */
@Component
class Check05WidgetCompat : FormPublishCheck {
    override val order: Int = 5

    override fun check(ctx: PublishContext): List<PublishIssueValue> =
        ctx.rows.flatMap { row ->
            val widget = ctx.enabledWidget(row.widget)
            when {
                widget == null -> {
                    listOf(PublishIssueValue.error("5", "组件不存在或已停用：${row.widget}（字段 ${row.fieldKey}）", row.fieldKey))
                }

                row.dataType !in widget.dataTypes -> {
                    listOf(
                        PublishIssueValue.error(
                            "5",
                            "组件 ${row.widget} 不兼容 dataType ${row.dataType}（字段 ${row.fieldKey}）",
                            row.fieldKey,
                        ),
                    )
                }

                else -> {
                    emptyList()
                }
            }
        }
}
