package dev.yidafu.kortex.design.modeling.form.core.spec

import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetRow
import dev.yidafu.kortex.design.modeling.table.core.CompatMatrix
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/*
 * 组件注册表规格谓词族（表单域 §2.4-3 Specification；行为对齐原仓 WidgetRegistryService
 * 校验段 register :95-144 / update :171-195）：
 * 谓词只判不发——违规清单由 WidgetRegistrationService 转域码异常（42238/42239/42240/40921 逐条保留，
 * 键形违规归 42201 参数校验族）。封闭集真相 = CompatMatrix.entries 键集（20 值；§6 共享真相单一出处，
 * seed 目录同源断言由 WidgetSeedCatalogTest 钉死）。
 */

object WidgetSpecs {
    /** kebab-case（小写字母开头，段内 a-z0-9，2–64 位）——统一原仓三处组件键校验（DesignKeys.isValid 同形） */
    private val KEY_PATTERN = Regex("^[a-z][a-z0-9]*(-[a-z0-9]+)*$")

    /** WidgetKeySpec：键形聚检（42201 族） */
    fun keyIssues(widgetKey: String): List<FieldIssue> =
        if (widgetKey.length in 2..64 && KEY_PATTERN.matches(widgetKey)) {
            emptyList()
        } else {
            listOf(FieldIssue("widgetKey", "widget_key 不合法（kebab-case，2-64 位）：$widgetKey"))
        }

    /** DataTypeClosedSetSpec（42238）：至少兼容一个 + 逐值命中 20 值封闭集（D20 封闭集不开放注册） */
    fun dataTypeIssues(
        values: List<String>,
        field: String,
    ): List<FieldIssue> =
        if (values.isEmpty()) {
            listOf(FieldIssue(field, "兼容 dataType 集合不可为空（至少兼容一个 dataType）"))
        } else {
            values.filter { it !in CompatMatrix.entries }.map { FieldIssue(field, "dataType 不在封闭集：$it") }
        }

    /**
     * DefaultForScopeSpec（42239）：① 声明 ∈ data_types；② 同 dataType × 字典形态全表唯一
     * （排除自身行——更新自持声明放行；rowsWithDefault = 库内 default_for 非空行全集）。
     */
    fun defaultForIssues(
        declared: List<String>,
        dataTypes: List<String>,
        dictStructure: String?,
        selfKey: String,
        rowsWithDefault: List<FormWidgetRow>,
    ): List<FieldIssue> {
        val issues = mutableListOf<FieldIssue>()
        for (dataType in declared) {
            if (dataType !in dataTypes) {
                issues += FieldIssue("defaultFor", "默认组件声明须 ∈ 兼容集合：$dataType")
                continue
            }
            val conflict =
                rowsWithDefault.firstOrNull { row ->
                    row.widgetKey != selfKey &&
                        row.dictStructure == dictStructure &&
                        row.defaultFor.orEmpty().contains(dataType)
                }
            if (conflict != null) {
                issues +=
                    FieldIssue(
                        "defaultFor",
                        "dataType $dataType 的默认组件已由 ${conflict.widgetKey} 声明（同 dataType × 字典形态全表唯一）",
                    )
            }
        }
        return issues
    }

    /** ConfigSchemaSpec（42240）：非 null 须为 JSON 对象（载体构造期已保证合法 JSON，此处窄化形态） */
    fun configSchemaIssues(schema: JsonElement?): List<FieldIssue> =
        if (schema == null || schema is JsonObject) {
            emptyList()
        } else {
            listOf(FieldIssue("configSchema", "config_schema 不可解析（须为 JSON 对象）"))
        }

    /** DefaultDisableSpec（40921）：default_for 非空条目停用拒（渲染降级链终点必须可用；停用不删） */
    fun defaultDisableIssue(defaultFor: List<String>?): FieldIssue? =
        if (defaultFor.isNullOrEmpty()) {
            null
        } else {
            FieldIssue("status", "默认组件（default_for = ${defaultFor.joinToString(",")}）不可停用——渲染降级链终点必须可用")
        }
}
