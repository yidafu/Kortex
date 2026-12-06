package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.TableStatus
import org.springframework.stereotype.Component

/*
 * #11 表结构漂移闸（R6 换轨，承原仓 checkSchemaDrift）：引用表 ACTIVE ∧ 非 CONSISTENT → 阻断
 * （提示 drift-check）。平台域表（kx_work_order 等）经绑定写面拒绑（§4.10.4 定案⑥ ORDER 不可绑定）
 * ——不存在平台表绑定态，无 driftExcluded 分支面。
 */
@Component
class Check11SchemaDrift : FormPublishCheck {
    override val order: Int = 11

    override fun check(ctx: PublishContext): List<PublishIssueValue> =
        ctx.tableEntries.flatMap { entry ->
            when {
                entry.status != TableStatus.ACTIVE -> {
                    listOf(PublishIssueValue.error("11", "引用表非 ACTIVE（当前 ${entry.status}）：${entry.tableName}"))
                }

                entry.driftStatus != DriftStatus.CONSISTENT -> {
                    listOf(
                        PublishIssueValue.error(
                            "11",
                            "引用表结构漂移未复核（${entry.driftStatus}）：${entry.tableName}——请先执行 drift-check",
                        ),
                    )
                }

                else -> {
                    emptyList()
                }
            }
        }
}
