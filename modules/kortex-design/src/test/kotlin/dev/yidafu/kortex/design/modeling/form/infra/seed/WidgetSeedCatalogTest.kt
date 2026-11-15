package dev.yidafu.kortex.design.modeling.form.infra.seed

import kotlin.test.Test
import kotlin.test.assertEquals

/** 种子目录结构不变量：24 条 / 键唯一 / 封闭集 20 值 / 默认声明作用域唯一（D20 语义面） */
class WidgetSeedCatalogTest {
    @Test
    fun `二十四条且键唯一`() {
        // 固定黄金向量（2026-11-15 审查修复）：原断言只查 24 + distinct，
        // 删掉一个真实组件、补一个同名占位键照样绿。这里钉死全表键与顺序。
        val golden =
            listOf(
                "input",
                "textarea",
                "number-input",
                "amount-input",
                "switch",
                "date-picker",
                "datetime-picker",
                "radio-group",
                "radio-button",
                "select",
                "multi-select",
                "checkbox-group",
                "tree-select",
                "cascade-select",
                "multi-tree-select",
                "uploader",
                "rich-editor",
                "person-picker",
                "org-picker",
                "map-picker",
                "geolocation",
                "address-input",
                "region-cascader",
                "table-editor",
            )
        assertEquals(24, golden.size)
        assertEquals(golden.size, golden.toSet().size, "黄金向量自身不得重复")
        assertEquals(golden, WidgetSeedCatalog.seeds.map { it.widgetKey })
    }

    @Test
    fun `dataType 封闭集二十值（与 CompatMatrix 键集同源）`() {
        // 期望值写死，不引用 CompatMatrix.entries.keys 当「期望」——那等于拿生产常量测自己。
        val golden =
            setOf(
                "string",
                "text",
                "integer",
                "decimal",
                "money",
                "boolean",
                "date",
                "datetime",
                "enum",
                "enum_multi",
                "attachment",
                "richtext",
                "person",
                "person_multi",
                "org",
                "org_multi",
                "geo_point",
                "address",
                "region",
                "subtable",
            )
        assertEquals(20, golden.size)
        assertEquals(golden, WidgetSeedCatalog.closedDataTypeSet)
        assertEquals(
            golden,
            dev.yidafu.kortex.design.modeling.table.core.CompatMatrix.entries.keys,
            "种子目录与相容矩阵必须同一封闭集",
        )
    }

    @Test
    fun `默认声明作用域唯一（dataType × 字典形态）`() {
        val scopes = WidgetSeedCatalog.seeds.flatMap { seed -> seed.defaultFor.orEmpty().map { it to seed.dictStructure.orEmpty() } }
        assertEquals(scopes.size, scopes.distinct().size, "默认组件全表唯一（D20）：$scopes")
    }

    @Test
    fun `configSchema 均 object 形态`() {
        val withSchema = WidgetSeedCatalog.seeds.filter { it.configSchema != null }
        // 内容锚：四个带 schema 的组件键要钉死，不能只数 4 个
        assertEquals(listOf("textarea", "amount-input", "switch", "address-input"), withSchema.map { it.widgetKey })
        withSchema.forEach { seed ->
            val obj = seed.configSchema as kotlinx.serialization.json.JsonObject
            assertEquals("object", (obj["type"] as kotlinx.serialization.json.JsonPrimitive).content)
        }
    }

    @Test
    fun `select 为 enum 通用默认 tree-select 为 TREE 精确默认`() {
        val select = WidgetSeedCatalog.seeds.first { it.widgetKey == "select" }
        val treeSelect = WidgetSeedCatalog.seeds.first { it.widgetKey == "tree-select" }
        assertEquals(listOf("enum"), select.defaultFor)
        assertEquals(null, select.dictStructure)
        assertEquals(listOf("enum"), treeSelect.defaultFor)
        assertEquals("TREE", treeSelect.dictStructure)
    }
}
