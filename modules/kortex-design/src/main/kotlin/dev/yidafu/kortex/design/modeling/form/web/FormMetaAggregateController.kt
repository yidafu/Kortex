package dev.yidafu.kortex.design.modeling.form.web

import dev.yidafu.kortex.design.api.model.FormDataTypeMeta
import dev.yidafu.kortex.design.api.model.FormMetaAggregate
import dev.yidafu.kortex.design.api.model.FormWidgetMeta
import dev.yidafu.kortex.design.api.rest.AggregateFormMetaApi
import dev.yidafu.kortex.design.modeling.form.core.widget.WidgetRegistryService
import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetRow
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import kotlinx.serialization.json.JsonNull
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * GET /form-meta 聚合（F-M11-03：kx_form_widget 注册表 ENABLED 条目导出 + 校验规则类型封闭集——
 * 第三方前端动态渲染与未知组件按 dataType 默认组件降级（D20）的元数据依据；与 /form-widgets 管理面
 * 双通道并存）。C9 补落：契约既有、控制器缺位（40401）——P6.1 E2E 实证 AddFieldDialog 添加钮
 * 恒禁用（widget 元数据空），设计器无法添加任何字段。
 * 词表口径：dataType 族小写字面值直发（C9 修正——生成枚举 kotlinx 发射条目名与词表大小写漂移，
 * spec 已改裸字符串承载）；source/status 族条目名 = 词表值（BUILTIN/ENABLED 等），经值映射表防漂移。
 */

@RestController
class FormMetaAggregateController(
    private val registry: WidgetRegistryService,
) : AggregateFormMetaApi {
    override fun getFormMeta(): ResponseEntity<FormMetaAggregate> {
        // ENABLED 全量（管理面整表预取口径同 §4-1——注册表量级 = 24 BUILTIN 起步，一页足够）
        val enabled = registry.list(1, 200, null, WidgetStatus.ENABLED, null, null).first
        val widgets = enabled.mapNotNull { it.toWireMeta() }
        val dataTypes =
            enabled
                .flatMap { it.dataTypes }
                .distinct()
                .map { raw ->
                    FormDataTypeMeta(
                        dataType = raw,
                        widgetKeys = enabled.filter { raw in it.dataTypes }.map { it.widgetKey },
                        // 默认组件 = 通用作用域兜底（dictStructure = null 精确档缺位时——§5.4 作用域语义）
                        defaultWidget = registry.resolveDefault(raw, null)?.widgetKey,
                    )
                }
        return ResponseEntity.ok(
            FormMetaAggregate(
                dataTypes = dataTypes,
                widgets = widgets,
                validationRuleTypes = VALIDATION_RULE_TYPES,
            ),
        )
    }

    private fun FormWidgetRow.toWireMeta(): FormWidgetMeta? {
        val source = sourceWireByValue[source.name] ?: return null
        val status = statusWireByValue[status.name] ?: return null
        return FormWidgetMeta(
            widgetKey = widgetKey,
            name = name,
            dataTypes = dataTypes,
            source = source,
            status = status,
            description = description,
            icon = icon,
            category = category,
            sortNo = sortNo,
            defaultFor = defaultFor,
            dictStructure = dictStructure?.let { dictStructureWireByValue[it] },
            configSchema = configSchema ?: JsonNull,
        )
    }

    companion object {
        /** 校验规则类型封闭集（服务端 BusinessValidationRule 消费键——spec 描述行同源） */
        val VALIDATION_RULE_TYPES =
            listOf(
                "required",
                "minLength",
                "maxLength",
                "min",
                "max",
                "pattern",
                "dict",
                "validateScript",
            )

        private val sourceWireByValue = FormWidgetMeta.Source.entries.associateBy { it.value }
        private val statusWireByValue = FormWidgetMeta.Status.entries.associateBy { it.value }
        private val dictStructureWireByValue = FormWidgetMeta.DictStructure.entries.associateBy { it.value }
    }
}
