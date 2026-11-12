package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs
import dev.yidafu.kortex.design.modeling.table.core.CompatMatrix
import org.springframework.stereotype.Component

/*
 * #12 绑定完备性（R6 增补，§4.10.1 ⑥）：强制全绑定（无 ext_json 兜底）+ 引用表 ACTIVE +
 * dataType↔列类型相容（CompatMatrix 同源）+ 跨 form_key 共表拦截（owner_form_key）。
 * subtable 字段豁免列绑定——整表绑定形态随绑定编辑器批（P5.4/C6）定案，本条暂不校验。
 */
@Component
class Check12Bindings : FormPublishCheck {
    override val order: Int = 12

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        val bindingByField = ctx.bindings.associateBy { it.fieldKey }
        val entryByName = ctx.tableEntries.associateBy { it.tableName }
        val issues = mutableListOf<PublishIssueValue>()
        for (row in ctx.rows) {
            if (row.dataType == FieldKeySpecs.DATA_TYPE_SUBTABLE) continue
            val binding = bindingByField[row.fieldKey]
            if (binding == null) {
                issues += PublishIssueValue.error("12", "字段未绑定列：${row.fieldKey}（强制全绑定，R6）", row.fieldKey)
                continue
            }
            val entry = entryByName[binding.tableName]
            when {
                entry == null ->
                    issues +=
                        PublishIssueValue.error(
                            "12",
                            "绑定表未注册：${binding.tableName}（字段 ${row.fieldKey}）",
                            row.fieldKey,
                        )
                entry.status != TableStatus.ACTIVE ->
                    issues +=
                        PublishIssueValue.error(
                            "12",
                            "绑定表非 ACTIVE（当前 ${entry.status}）：${binding.tableName}",
                            row.fieldKey,
                        )
                entry.ownerFormKey != null && entry.ownerFormKey != ctx.def.formKey ->
                    issues +=
                        PublishIssueValue.error(
                            "12",
                            "跨 form_key 共表拦截：${binding.tableName} 已被 ${entry.ownerFormKey} 绑定（42249 语义）",
                            row.fieldKey,
                        )
                else -> {
                    val column = entry.structureDef.columnOf(binding.columnName)
                    when {
                        column == null ->
                            issues +=
                                PublishIssueValue.error(
                                    "12",
                                    "绑定列不存在：${binding.tableName}.${binding.columnName}（字段 ${row.fieldKey}）",
                                    row.fieldKey,
                                )
                        !CompatMatrix.isCompatible(row.dataType, column.columnType) ->
                            issues +=
                                PublishIssueValue.error(
                                    "12",
                                    "类型不相容：${row.dataType} ↔ ${binding.tableName}.${binding.columnName}" +
                                        "（${column.columnType}，字段 ${row.fieldKey}）",
                                    row.fieldKey,
                                )
                    }
                }
            }
        }
        return issues
    }
}
