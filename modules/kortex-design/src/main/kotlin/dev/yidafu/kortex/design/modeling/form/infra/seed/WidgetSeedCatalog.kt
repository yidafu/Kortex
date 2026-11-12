package dev.yidafu.kortex.design.modeling.form.infra.seed

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * BUILTIN 组件种子目录（D20；行为对齐原仓 WidgetSeedCatalog.BUILTIN 24 条——键/名称/描述/图标/
 * dataType 集/默认声明/字典形态/configSchema 逐条对照，2026-11-12 A2 取材掘取）。
 * 语义口径：select 为 enum 通用默认（静态选项与平铺字典），tree-select 为 enum × TREE 精确默认。
 */

data class BuiltinWidgetSeed(
    val widgetKey: String,
    val name: String,
    val description: String?,
    val icon: String?,
    val category: String?,
    val sortNo: Int,
    val dataTypes: List<String>,
    val defaultFor: List<String>?, // null = 未声明默认（载体形态对齐原仓 default_for NULL 列）
    val dictStructure: String?, // FLAT / TREE / null
    val configSchema: JsonElement?,
)

object WidgetSeedCatalog {
    private fun schema(vararg pairs: Pair<String, JsonElement>): JsonElement =
        buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put("properties", buildJsonObject { pairs.forEach { (k, v) -> put(k, v) } })
        }

    private fun intProp(
        title: String,
        min: Int,
        max: Int,
        default: Int,
    ): JsonElement =
        buildJsonObject {
            put("type", "integer")
            put("title", title)
            put("minimum", min)
            put("maximum", max)
            put("default", default)
        }

    private fun boolProp(
        title: String,
        default: Boolean,
    ): JsonElement =
        buildJsonObject {
            put("type", "boolean")
            put("title", title)
            put("default", default)
        }

    private fun stringProp(title: String): JsonElement =
        buildJsonObject {
            put("type", "string")
            put("title", title)
        }

    private val textareaSchema = schema("rows" to intProp("行数", 2, 30, 3))
    private val amountSchema = schema("uppercase" to boolProp("人民币大写回显", false))
    private val switchSchema = schema("onLabel" to stringProp("开启态文案"), "offLabel" to stringProp("关闭态文案"))
    private val addressSchema = schema("geocodeEnabled" to boolProp("启用地理编码", false))

    val seeds: List<BuiltinWidgetSeed> =
        listOf(
            BuiltinWidgetSeed("input", "单行文本", "string 默认组件", "✎", "基础", 1, listOf("string"), listOf("string"), null, null),
            BuiltinWidgetSeed("textarea", "多行文本", "text 默认组件", "¶", "基础", 2, listOf("text"), listOf("text"), null, textareaSchema),
            BuiltinWidgetSeed(
                "number-input",
                "数字输入",
                "integer/decimal 默认组件；money 可换绑",
                "#",
                "基础",
                3,
                listOf("integer", "decimal", "money"),
                listOf("integer", "decimal"),
                null,
                null,
            ),
            BuiltinWidgetSeed(
                "amount-input",
                "金额输入",
                "money 默认组件（千分位/大写属组件配置）",
                "¥",
                "基础",
                4,
                listOf("money"),
                listOf("money"),
                null,
                amountSchema,
            ),
            BuiltinWidgetSeed("switch", "开关", "boolean 默认组件（两项）", "◉", "基础", 5, listOf("boolean"), listOf("boolean"), null, switchSchema),
            BuiltinWidgetSeed("date-picker", "日期选择", "date 默认组件", "📅", "基础", 6, listOf("date"), listOf("date"), null, null),
            BuiltinWidgetSeed(
                "datetime-picker",
                "日期时间选择",
                "datetime 默认组件（deadline 标记承载）",
                "🕒",
                "基础",
                7,
                listOf("datetime"),
                listOf("datetime"),
                null,
                null,
            ),
            BuiltinWidgetSeed(
                "radio-group",
                "单选组",
                "静态小选项平铺形态（string/boolean/enum）",
                "⦿",
                "基础",
                8,
                listOf("string", "boolean", "enum"),
                null,
                "FLAT",
                null,
            ),
            BuiltinWidgetSeed("radio-button", "按钮单选组", "enum 平铺字典形态（不识别时按 select 降级）", "▣", "基础", 9, listOf("enum"), null, "FLAT", null),
            BuiltinWidgetSeed(
                "select",
                "下拉选择",
                "enum 通用默认组件（静态选项 + 平铺字典；不识别树形组件时全路径平铺降级）",
                "▾",
                "基础",
                10,
                listOf("string", "boolean", "enum"),
                listOf("enum"),
                null,
                null,
            ),
            BuiltinWidgetSeed(
                "multi-select",
                "多选下拉",
                "enum_multi 默认组件（静态选项 + 平铺字典）",
                "☰",
                "基础",
                11,
                listOf("enum_multi"),
                listOf("enum_multi"),
                null,
                null,
            ),
            BuiltinWidgetSeed("checkbox-group", "复选组", "enum_multi 平铺字典形态", "☑", "基础", 12, listOf("enum_multi"), null, "FLAT", null),
            BuiltinWidgetSeed("tree-select", "树形选择", "enum × 级联字典（TREE）默认组件", "⑂", "基础", 13, listOf("enum"), listOf("enum"), "TREE", null),
            BuiltinWidgetSeed("cascade-select", "级联选择", "enum × 级联字典（TREE）多级 select 联动", "⤵", "基础", 14, listOf("enum"), null, "TREE", null),
            BuiltinWidgetSeed(
                "multi-tree-select",
                "树形多选",
                "enum_multi × 级联字典（TREE，P1）",
                "⑂+",
                "基础",
                15,
                listOf("enum_multi"),
                null,
                "TREE",
                null,
            ),
            BuiltinWidgetSeed(
                "uploader",
                "附件上传",
                "attachment 默认组件（文件契约随 M4）",
                "📎",
                "基础",
                16,
                listOf("attachment"),
                listOf("attachment"),
                null,
                null,
            ),
            BuiltinWidgetSeed(
                "rich-editor",
                "富文本编辑器",
                "richtext 默认组件（P1；XSS 白名单消毒属渲染端）",
                "✍",
                "基础",
                17,
                listOf("richtext"),
                listOf("richtext"),
                null,
                null,
            ),
            BuiltinWidgetSeed(
                "person-picker",
                "人员选择",
                "person/person_multi 默认组件",
                "👤",
                "选人",
                1,
                listOf("person", "person_multi"),
                listOf("person", "person_multi"),
                null,
                null,
            ),
            BuiltinWidgetSeed(
                "org-picker",
                "组织选择",
                "org/org_multi 默认组件（选班组 = org + 范围限定）",
                "🏢",
                "选人",
                2,
                listOf("org", "org_multi"),
                listOf("org", "org_multi"),
                null,
                null,
            ),
            BuiltinWidgetSeed(
                "map-picker",
                "地图选点",
                "geo_point 默认组件（坐标 + 坐标系标识）",
                "📍",
                "地理",
                1,
                listOf("geo_point"),
                listOf("geo_point"),
                null,
                null,
            ),
            BuiltinWidgetSeed("geolocation", "定位", "geo_point 可换绑组件（设备定位）", "◎", "地理", 2, listOf("geo_point"), null, null, null),
            BuiltinWidgetSeed(
                "address-input",
                "地址输入",
                "address 默认组件（文本地址，可选地理编码）",
                "🏠",
                "地理",
                3,
                listOf("address"),
                listOf("address"),
                null,
                addressSchema,
            ),
            BuiltinWidgetSeed(
                "region-cascader",
                "区域级联",
                "region 默认组件（行政区划级联，区划码）",
                "🗺",
                "地理",
                4,
                listOf("region"),
                listOf("region"),
                null,
                null,
            ),
            BuiltinWidgetSeed(
                "table-editor",
                "子表编辑",
                "subtable 默认组件（行展示形态属组件配置）",
                "▦",
                "结构",
                1,
                listOf("subtable"),
                listOf("subtable"),
                null,
                null,
            ),
        )

    /** dataType 封闭集（20 值；与 CompatMatrix.entries 键集同源——覆盖度断言供测试消费） */
    val closedDataTypeSet: Set<String> = buildSet { seeds.forEach { addAll(it.dataTypes) } }
}
