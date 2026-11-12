package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs
import dev.yidafu.kortex.design.modeling.form.core.spec.toSaveCmd
import org.springframework.stereotype.Component

/** #10 截止时间标记（仅 datetime、每表单 ≤1——DeadlineMarkerSpec 与草稿保存双闸共用，42246 语义） */
@Component
class Check10Deadline : FormPublishCheck {
    override val order: Int = 10

    override fun check(ctx: PublishContext): List<PublishIssueValue> =
        FieldKeySpecs.deadlineIssues(ctx.rows.map { it.toSaveCmd() }).map {
            PublishIssueValue.error("10", it.message, it.field)
        }
}
