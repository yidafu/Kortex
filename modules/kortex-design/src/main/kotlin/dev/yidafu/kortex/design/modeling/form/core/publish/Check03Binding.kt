package dev.yidafu.kortex.design.modeling.form.core.publish

import org.springframework.stereotype.Component

/*
 * #3/#4 工单类型绑定与业务前缀（WoTypeQueryPort 惰性供给；AABBCC 层级与 ancestryEnabled 组合）：
 * 恰好绑定 1 个 + 限二/三级 + 节点及祖先启用（#4）+ 绑定节点有 prefix（#3）。
 */
@Component
class Check03Binding : FormPublishCheck {
    override val order: Int = 3

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        val code = ctx.def.woTypeCode ?: return listOf(PublishIssueValue.error("4", "未绑定工单类型节点（发布校验恰好 1 个）"))
        val woType = ctx.woType ?: return listOf(PublishIssueValue.error("4", "绑定节点不存在：$code"))
        return when {
            woType.level < 2 -> listOf(PublishIssueValue.error("4", "绑定节点限二级/三级（当前 ${woType.level} 级）：$code"))
            !ctx.woTypeLaunchable -> listOf(PublishIssueValue.error("4", "绑定节点不可发起（节点或祖先已停用）：$code"))
            woType.prefix == null -> listOf(PublishIssueValue.error("3", "绑定节点缺少业务前缀：$code"))
            else -> emptyList()
        }
    }
}
