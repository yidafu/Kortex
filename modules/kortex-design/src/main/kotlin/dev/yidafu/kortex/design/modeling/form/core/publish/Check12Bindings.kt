package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.flowform.ORDER_TABLE
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs
import dev.yidafu.kortex.design.modeling.form.domain.table.FieldBindingRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.table.core.CompatMatrix
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import org.springframework.stereotype.Component

/*
 * #12 绑定完备性（R6 增补，§4.10.1 ⑥）：强制全绑定（无 ext_json 兜底）+ 引用表 ACTIVE +
 * dataType↔列类型相容（CompatMatrix 同源）+ 跨 form_key 共表拦截（owner_form_key）。
 * subtable 字段豁免列绑定——整表绑定形态随绑定编辑器批（P5.4/C6）定案，本条暂不校验。
 * 平台字段绑 ORDER 根豁免（2026-11-14 用户裁定①，R15-2）：ORDER structure_def 不随本域维护，
 * 列存在性/相容性不按注册中心投影判——白名单/管控列判据归 Check17（§4.3）。
 */
@Component
class Check12Bindings : FormPublishCheck {
    override val order: Int = 12

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        val bindingByField = ctx.bindings.associateBy { it.fieldKey }
        val entryByName = ctx.tableEntries.associateBy { it.tableName }
        return ctx.rows.flatMap { row -> issuesOf(row, bindingByField[row.fieldKey], entryByName, ctx.def.formKey) }
    }

    /** 单字段绑定 issue 投影（豁免臂返回空集——subtable 整表绑定 / ORDER 根白名单归 #17） */
    private fun issuesOf(
        row: FormFieldRow,
        binding: FieldBindingRow?,
        entryByName: Map<String, TableRegistryRow>,
        formKey: String,
    ): List<PublishIssueValue> {
        if (row.dataType == FieldKeySpecs.DATA_TYPE_SUBTABLE) return emptyList()
        if (binding == null) {
            return listOf(PublishIssueValue.error("12", "字段未绑定列：${row.fieldKey}（强制全绑定，R6）", row.fieldKey))
        }
        if (binding.tableName == ORDER_TABLE) {
            // 平台字段绑 ORDER 根（裁定①）：白名单/管控列判据归 Check17（§4.3），本条零 issue
            return emptyList()
        }
        val entry = entryByName[binding.tableName]
        return when {
            entry == null -> {
                listOf(
                    PublishIssueValue.error("12", "绑定表未注册：${binding.tableName}（字段 ${row.fieldKey}）", row.fieldKey),
                )
            }

            entry.status != TableStatus.ACTIVE -> {
                listOf(
                    PublishIssueValue.error("12", "绑定表非 ACTIVE（当前 ${entry.status}）：${binding.tableName}", row.fieldKey),
                )
            }

            entry.ownerFormKey != null && entry.ownerFormKey != formKey -> {
                listOf(
                    PublishIssueValue.error(
                        "12",
                        "跨 form_key 共表拦截：${binding.tableName} 已被 ${entry.ownerFormKey} 绑定（42249 语义）",
                        row.fieldKey,
                    ),
                )
            }

            else -> {
                columnIssues(row, binding, entry)
            }
        }
    }

    /** 列存在性 + dataType↔列类型相容（CompatMatrix 同源） */
    private fun columnIssues(
        row: FormFieldRow,
        binding: FieldBindingRow,
        entry: TableRegistryRow,
    ): List<PublishIssueValue> {
        val column = entry.structureDef.columnOf(binding.columnName)
        return when {
            column == null -> {
                listOf(
                    PublishIssueValue.error(
                        "12",
                        "绑定列不存在：${binding.tableName}.${binding.columnName}（字段 ${row.fieldKey}）",
                        row.fieldKey,
                    ),
                )
            }

            !CompatMatrix.isCompatible(row.dataType, column.columnType) -> {
                listOf(
                    PublishIssueValue.error(
                        "12",
                        "类型不相容：${row.dataType} ↔ ${binding.tableName}.${binding.columnName}" +
                            "（${column.columnType}，字段 ${row.fieldKey}）",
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
