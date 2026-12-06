package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import org.springframework.stereotype.Component

/*
 * #13 块归属（R13 表单侧三条，表单域 §4.14.1/§4.14.3；C7 P6.3 最小批）：
 * 块目录非空 + 根级字段（主表叶子与 subtable 容器）唯一归属一块（R13-a）+ groupName 引用块必须存在。
 * 子表列随容器整块归属（R13-d 子表不拆半），容器下叶子不要求 groupName；
 * deprecated 字段豁免 = ctx.rows 契约（发布编排 includeDeprecated=false，与 #12 同口径）。
 * 块目录来源 = kx_form_layout.layout_tree blocks 段（LayoutBlocks.parse，发布 ctx 预载）。
 */
@Component
class Check13Blocks : FormPublishCheck {
    override val order: Int = 13

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        if (ctx.blocks.isEmpty()) {
            return listOf(PublishIssueValue.error("13", "表单未定义内容块"))
        }
        val knownBlocks: Set<String> = ctx.blocks.map(SnapshotBlock::blockKey).toSet()
        val issues = mutableListOf<PublishIssueValue>()
        for (row in ctx.rows) {
            if (row.parentFieldKey != null) continue // 子表列随容器整块归属（R13-d），不单独要求块
            when (val group = row.groupName) {
                null -> {
                    issues += PublishIssueValue.error("13", "字段未归属内容块：${row.fieldKey}", row.fieldKey)
                }

                !in knownBlocks -> {
                    issues += PublishIssueValue.error("13", "字段引用块不存在：${row.fieldKey} → $group", row.fieldKey)
                }
            }
        }
        return issues
    }
}
