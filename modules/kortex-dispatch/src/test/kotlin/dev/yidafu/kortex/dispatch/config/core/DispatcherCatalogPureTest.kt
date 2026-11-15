package dev.yidafu.kortex.dispatch.config.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatcherConfigSchemas
import dev.yidafu.kortex.dispatch.api.DispatcherKeyCatalogs
import dev.yidafu.kortex.dispatch.api.StepOp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/*
 * 目录分组派生纯函数（分派器目录页 2026-11-15——三族词表与插件归族零硬编码面；
 * 装配/引用/决策查询面走 DispatchDomainIT 真库）。
 */
class DispatcherCatalogPureTest {
    @Test
    fun `分组派生 收窄型仅INTERSECT 生成型含REPLACE或UNION 特殊批闸门控`() {
        assertEquals(
            DispatcherFamilyKind.NARROWING,
            DispatcherCatalogService.familyOf(BuiltinDispatcherKeys.ACTIVE, setOf(StepOp.INTERSECT)),
        )
        assertEquals(
            DispatcherFamilyKind.GENERATING,
            DispatcherCatalogService.familyOf(BuiltinDispatcherKeys.ORG, setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT)),
        )
        assertEquals(
            DispatcherFamilyKind.GENERATING,
            DispatcherCatalogService.familyOf(BuiltinDispatcherKeys.PERSON, setOf(StepOp.REPLACE, StepOp.UNION)),
        )
        assertEquals(
            DispatcherFamilyKind.SPECIAL,
            DispatcherCatalogService.familyOf(BuiltinDispatcherKeys.CAPACITY, setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT)),
        )
        assertEquals(
            DispatcherFamilyKind.SPECIAL,
            DispatcherCatalogService.familyOf(BuiltinDispatcherKeys.GRID, setOf(StepOp.REPLACE, StepOp.UNION)),
        )
    }

    @Test
    fun `分组派生 插件类型按op词表自然归族`() {
        assertEquals(
            DispatcherFamilyKind.NARROWING,
            DispatcherCatalogService.familyOf("plugin-only-narrow", setOf(StepOp.INTERSECT)),
        )
        assertEquals(
            DispatcherFamilyKind.GENERATING,
            DispatcherCatalogService.familyOf("plugin-custom", setOf(StepOp.REPLACE)),
        )
    }

    @Test
    fun `字段级configSchema建构器 注解词表与null形`() {
        val schema =
            DispatcherConfigSchemas.objectSchema(
                "网格派单",
                mapOf(
                    "mode" to DispatcherConfigSchemas.modeEnum("网格模式", listOf("GRID_MEMBER", "DISTRICT_CREW")),
                    "regionKey" to DispatcherConfigSchemas.keySet("命中网格键", DispatcherKeyCatalogs.REGION, single = true),
                    "usernames" to DispatcherConfigSchemas.keySet("指定人员", DispatcherKeyCatalogs.PERSON, alias = "target_username"),
                    "crewTreeKeys" to DispatcherConfigSchemas.treeKeySet("树限定", DispatcherKeyCatalogs.CREW_TREE),
                    "geoListKeys" to DispatcherConfigSchemas.regionListKeySet("区域列表限定"),
                    "regionCode" to DispatcherConfigSchemas.text("区划码"),
                    "expression" to DispatcherConfigSchemas.script("脚本"),
                    "capacityLimit" to DispatcherConfigSchemas.int("上限"),
                    "exempt" to DispatcherConfigSchemas.bool("豁免"),
                    "routes" to
                        DispatcherConfigSchemas.rowsEditor(
                            "路由表",
                            buildJsonObject { put("when", DispatcherConfigSchemas.script("条件")) },
                        ),
                ),
            )
        assertEquals("\"object\"", schema["type"].toString())
        val properties = schema["properties"] as JsonObject
        assertEquals(10, properties.size)
        assertEquals(
            listOf("GRID_MEMBER", "DISTRICT_CREW"),
            (properties["mode"] as JsonObject)["enum"]
                ?.let { it as kotlinx.serialization.json.JsonArray }
                ?.map { it.toString().trim('"') },
        )
        assertEquals("true", (properties["mode"] as JsonObject)["x-mode"].toString())
        assertEquals("true", (properties["regionKey"] as JsonObject)["x-single"].toString())
        assertEquals("\"REGION\"", (properties["regionKey"] as JsonObject)["x-keyCatalog"].toString())
        assertEquals("\"target_username\"", (properties["usernames"] as JsonObject)["x-alias"].toString())
        assertEquals("\"CREW_TREE\"", (properties["crewTreeKeys"] as JsonObject)["x-treeKeyCatalog"].toString())
        assertEquals("\"REGION_LIST\"", (properties["geoListKeys"] as JsonObject)["x-listKeyCatalog"].toString())
        assertEquals("true", (properties["expression"] as JsonObject)["x-script"].toString())
        assertEquals("true", (properties["routes"] as JsonObject)["x-rowsEditor"].toString())
        assertEquals("\"boolean\"", (properties["exempt"] as JsonObject)["type"].toString())
        assertEquals("\"integer\"", (properties["capacityLimit"] as JsonObject)["type"].toString())
        assertEquals("\"null\"", DispatcherConfigSchemas.nullSchema()["type"].toString())
    }
}
