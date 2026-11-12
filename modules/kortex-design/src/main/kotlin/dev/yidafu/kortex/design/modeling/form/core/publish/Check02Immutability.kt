package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs
import dev.yidafu.kortex.design.modeling.form.core.spec.toSaveCmd
import org.springframework.stereotype.Component

/** #2 已发布字段 dataType 不可变（对比 currentVersion 快照兜底存量；改名 = 新增行 + 旧行废弃） */
@Component
class Check02Immutability : FormPublishCheck {
    override val order: Int = 2

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        val previous = ctx.previousFields ?: return emptyList()
        val publishedTypes = previous.associate { it.fieldKey to it.dataType }
        return FieldKeySpecs
            .immutabilityConflicts(ctx.rows.map { it.toSaveCmd() }, publishedTypes)
            .map { (key, conflict) ->
                PublishIssueValue.error("2", "已发布字段 dataType 不可变：$key（${conflict.first} → ${conflict.second}）", key)
            }
    }
}
