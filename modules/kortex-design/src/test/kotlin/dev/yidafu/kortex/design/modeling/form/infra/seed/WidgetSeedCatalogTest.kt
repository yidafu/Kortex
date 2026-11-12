package dev.yidafu.kortex.design.modeling.form.infra.seed

import kotlin.test.Test
import kotlin.test.assertEquals

/** 种子目录结构不变量：24 条 / 键唯一 / 封闭集 20 值 / 默认声明作用域唯一（D20 语义面） */
class WidgetSeedCatalogTest {
    @Test
    fun `二十四条且键唯一`() {
        assertEquals(24, WidgetSeedCatalog.seeds.size)
        assertEquals(
            WidgetSeedCatalog.seeds.size,
            WidgetSeedCatalog.seeds
                .map { it.widgetKey }
                .distinct()
                .size,
        )
    }

    @Test
    fun `dataType 封闭集二十值（与 CompatMatrix 键集同源）`() {
        assertEquals(20, WidgetSeedCatalog.closedDataTypeSet.size)
        assertEquals(
            dev.yidafu.kortex.design.modeling.table.core.CompatMatrix.entries.keys,
            WidgetSeedCatalog.closedDataTypeSet,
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
        assertEquals(4, withSchema.size)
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
