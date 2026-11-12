package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs
import dev.yidafu.kortex.design.modeling.form.core.spec.toSaveCmd
import org.springframework.stereotype.Component

/** #1 字段 key 唯一合法（段级正则/路径/唯一/保留字/平台前缀/父存在——与草稿保存双闸同源谓词） */
@Component
class Check01Keys : FormPublishCheck {
    override val order: Int = 1

    override fun check(ctx: PublishContext): List<PublishIssueValue> =
        FieldKeySpecs.keyIssues(ctx.rows.map { it.toSaveCmd() }).map {
            PublishIssueValue.error("1", it.message, it.field)
        }
}
