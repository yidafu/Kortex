package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.modeling.form.core.flowform.ORDER_TABLE
import dev.yidafu.kortex.design.modeling.form.core.flowform.SUB_BLOCK_PREFIX
import dev.yidafu.kortex.design.modeling.form.core.flowform.isOrderWhitelisted
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs
import dev.yidafu.kortex.design.modeling.form.domain.table.FieldBindingRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.form.domain.table.TableGroupRole
import org.springframework.stereotype.Component

/*
 *  块与字段来源列校验（R15-2，checkId=17 severity=E，step="3" 块口径）：
 * 块目录非空（表组在场时）；每块 ≥1 字段；表列字段来源表在表组内；派生持久字段已绑列
 * （强制全绑定既有语义——Check12 同判，本检查为流程表单定位面重复报，step 定位归 ③块）；
 * 子表块容器存在（SUB 表组行必须有归属其块的 subtable 容器字段）；无悬空 fieldKey
 * （绑定行 fieldKey 必须在字段行集内）；平台字段绑 ORDER 白名单列 / 业务字段禁绑管控列
 * （ORDER 根绑定列 ∈ 白名单封闭集为唯一判据，管控列禁绑即白名单反向语义）。
 * 整表声明行（主表 fieldKey="" / subtable 容器 columnName=""）不是列绑定，不参与来源面与悬空判定。
 * 独立表单零回归：表组草稿行空 = 非流程表单，本检查跳过（空目录阻断由 #13 既有闸承接）。
 */
@Component
class Check17BlockColumns : FormPublishCheck {
    override val order: Int = 17

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        if (ctx.tableGroup.isEmpty()) return emptyList()
        val issues = mutableListOf<PublishIssueValue>()
        if (ctx.blocks.isEmpty()) {
            issues += issue("表组在场但块目录为空（从表列生成或手工建块）")
        }
        val knownBlocks = ctx.blocks.map { it.blockKey }.toSet()
        issues += blockIssues(ctx)
        issues += subtableContainerIssues(ctx, knownBlocks)

        val rowByField = ctx.rows.associateBy { it.fieldKey }
        val groupTables = ctx.tableGroup.map { it.tableName }.toSet()
        for (binding in ctx.bindings) {
            bindingSourceIssue(binding, rowByField, groupTables)?.let { issues += it }
        }
        issues += unboundIssues(ctx, ctx.bindings.associateBy { it.fieldKey })
        return issues
    }

    /** 每块 ≥1 字段（子表列随容器整块归属——只数根级：叶子与容器，parentFieldKey 非空豁免） */
    private fun blockIssues(ctx: PublishContext): List<PublishIssueValue> =
        ctx.blocks
            .filter { block -> ctx.rows.none { it.parentFieldKey == null && it.groupName == block.blockKey } }
            .map { block -> issue("块无字段：${block.blockKey}（${block.title}）", blockKey = block.blockKey) }

    /** SUB 表组行 → 归属其块的 subtable 容器必须存在（子表块容器存在） */
    private fun subtableContainerIssues(
        ctx: PublishContext,
        knownBlocks: Set<String>,
    ): List<PublishIssueValue> {
        val containers =
            ctx.rows
                .filter { it.parentFieldKey == null && it.dataType == FieldKeySpecs.DATA_TYPE_SUBTABLE }
                .associateBy { it.groupName }
        return ctx.tableGroup.filter { it.role == TableGroupRole.SUB }.mapNotNull { row ->
            val blockKey = subBlockKeyOf(row.tableName)
            when {
                blockKey !in containers -> {
                    issue("子表块缺容器字段：$blockKey（${row.tableName}）", tableName = row.tableName)
                }

                blockKey !in knownBlocks -> {
                    issue("子表容器归属块不在目录：$blockKey", blockKey = blockKey, tableName = row.tableName)
                }

                else -> {
                    null
                }
            }
        }
    }

    /** 绑定行来源面单臂（悬空 / ORDER 白名单 / 表组内）；声明行返回 null（非列绑定） */
    private fun bindingSourceIssue(
        binding: FieldBindingRow,
        rowByField: Map<String, FormFieldRow>,
        groupTables: Set<String>,
    ): PublishIssueValue? {
        if (binding.isDeclaration) return null
        if (binding.fieldKey !in rowByField) {
            return issue(
                "绑定悬空（字段行不存在）：${binding.fieldKey}",
                fieldKey = binding.fieldKey,
                tableName = binding.tableName,
            )
        }
        if (binding.tableName == ORDER_TABLE) {
            return if (isOrderWhitelisted(binding.columnName)) {
                null
            } else {
                issue(
                    "ORDER 根绑定列不在白名单（管控列禁绑）：${binding.fieldKey} → ${binding.tableName}.${binding.columnName}",
                    fieldKey = binding.fieldKey,
                    tableName = binding.tableName,
                )
            }
        }
        if (binding.tableName in groupTables) return null
        return issue(
            "字段来源表不在表组内：${binding.fieldKey} → ${binding.tableName}",
            fieldKey = binding.fieldKey,
            tableName = binding.tableName,
        )
    }

    /** 派生持久字段已绑列（强制全绑定既有语义——非持久字段豁免为 R15 后续批次词表面，本批全量要求） */
    private fun unboundIssues(
        ctx: PublishContext,
        bindingByField: Map<String, FieldBindingRow>,
    ): List<PublishIssueValue> =
        ctx.rows
            .filter {
                it.dataType != FieldKeySpecs.DATA_TYPE_SUBTABLE &&
                    it.parentFieldKey == null &&
                    it.fieldKey !in bindingByField
            }.map { row -> issue("字段未绑定列（强制全绑定，R6）：${row.fieldKey}", fieldKey = row.fieldKey) }

    /** 块面 issue（step="3" 块步骤口径——issue 定位结构）*/
    private fun issue(
        message: String,
        fieldKey: String? = null,
        blockKey: String? = null,
        tableName: String? = null,
    ): PublishIssueValue = PublishIssueValue(CHECK_ID, "ERROR", fieldKey, message, step = STEP, blockKey = blockKey, tableName = tableName)

    companion object {
        const val CHECK_ID = "17"
        const val STEP = "3"

        /** 子表容器字段归属块键推导（生成规则同源——sub_<tableName>）*/
        fun subBlockKeyOf(tableName: String): String = "$SUB_BLOCK_PREFIX$tableName"
    }
}
