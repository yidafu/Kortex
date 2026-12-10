package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.design.modeling.form.core.LayoutBlocks
import dev.yidafu.kortex.design.modeling.form.core.widget.WidgetRegistryService
import dev.yidafu.kortex.design.modeling.form.domain.repository.FieldBindingRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormLayoutRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Component

/*
 * 由列生成块落库面（R15-2 B 交付；计划纯函数见 BlockPlanner）：
 * generateIfAbsent = 幂等初始值语义——kx_form_layout 行 blocks 段非空即跳过（已存在块目录不覆盖，
 * 只落表组）；blocks 缺席/空才生成。字段行按绑定来源去重（同源 table.column 已存在 = 跳过不重复生成）
 * + fieldKey 让位（含废弃行），重复保存零重复插。
 * 写面直连仓层（不走 FormLayoutService.saveLayout def-CAS）——表组保存面自带行级 CAS 主锁，
 * 块目录合并/字段行写入为同一草稿写路径子步骤（FormFieldRepository 行写无 CAS 同口径）。
 * 控件解析 = D20 注册表默认组件（resolveDefault）；注册表空缺位降级 [WIDGET_FALLBACK]——
 * 发布校验 #5 相容闸兜底可见，生成面不阻塞。
 */

/** 生成面窄接口（TableGroupService 单测替换缝——R15-1 FlowFormAssetSource 同款口径） */
interface FlowFormBlockGeneration {
    fun generateIfAbsent(
        formKey: String,
        group: List<FormTableGroupRow>,
        registries: Map<String, TableRegistryRow>,
        actor: String,
        now: OffsetDateTime,
    )
}

@Component
class FlowFormBlockGenerator(
    private val fieldRepo: FormFieldRepository,
    private val bindingRepo: FieldBindingRepository,
    private val layoutRepo: FormLayoutRepository,
    private val widgetRegistry: WidgetRegistryService,
    private val audit: AuditRecorder,
) : FlowFormBlockGeneration {
    override fun generateIfAbsent(
        formKey: String,
        group: List<FormTableGroupRow>,
        registries: Map<String, TableRegistryRow>,
        actor: String,
        now: OffsetDateTime,
    ) {
        val existingLayout = layoutRepo.findByKey(formKey)
        if (LayoutBlocks.parse(existingLayout?.layoutTree).isNotEmpty()) return // 已存在块目录不覆盖
        val existingKeys = fieldRepo.listByFormKey(formKey, includeDeprecated = true).map { it.fieldKey }.toSet()
        val existingSources =
            bindingRepo
                .listByFormKey(formKey)
                .filterNot { it.isDeclaration }
                .map { "${it.tableName}.${it.columnName}" }
                .toSet()
        val plan =
            BlockPlanner.plan(
                BlockPlanInput(
                    group = group,
                    registries = registries,
                    existingFieldKeys = existingKeys,
                    existingSources = existingSources,
                    widgetOf = { dataType -> widgetRegistry.resolveDefault(dataType, null)?.widgetKey ?: WIDGET_FALLBACK },
                ),
            )
        plan.fields.forEach { f ->
            fieldRepo.insert(
                formKey,
                f.fieldKey,
                f.parentFieldKey,
                f.label,
                f.dataType,
                f.widget,
                false,
                f.readonly,
                false,
                null,
                true,
                null,
                "NONE",
                f.sortNo,
                f.groupName,
                null,
                actor,
                now,
            )
        }
        plan.bindings.forEach { b -> bindingRepo.insert(formKey, b.fieldKey, b.tableName, b.columnName, actor, now) }
        val merged = mergeBlocks(existingLayout?.layoutTree, plan)
        if (layoutRepo.update(formKey, merged, actor, now) == 0) {
            layoutRepo.insert(formKey, merged, actor, now)
        }
        audit.record(
            AuditEntry(
                "FORM_BLOCKS_GENERATE",
                formKey,
                actor,
                buildJsonObject {
                    put("blocks", plan.blocks.size)
                    put("fields", plan.fields.size)
                },
            ),
        )
    }

    /** 块目录合并：既有 layout_tree 保留其余键，仅覆写 blocks 段（无行 = 空树起步） */
    private fun mergeBlocks(
        existingTree: JsonElement?,
        plan: BlockGenerationPlan,
    ): JsonObject {
        val base = existingTree as? JsonObject ?: JsonObject(emptyMap())
        val blocks =
            JsonArray(
                plan.blocks.map { b ->
                    buildJsonObject {
                        put("blockKey", b.blockKey)
                        put("title", b.title)
                        put("sortNo", b.sortNo)
                    }
                },
            )
        return JsonObject(base + ("blocks" to blocks))
    }

    companion object {
        /** 控件注册表空缺位降级（发布校验 #5 相容闸兜底可见——生成面不阻塞） */
        const val WIDGET_FALLBACK = "input"
    }
}
