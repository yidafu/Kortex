package dev.yidafu.kortex.dispatch.config.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatcherConfigSchemas
import dev.yidafu.kortex.dispatch.api.DispatcherKeyCatalogs
import dev.yidafu.kortex.dispatch.api.StepOp
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 目录分组派生纯函数（分派器目录页 2026-11-15——三族词表与插件归族零硬编码面；
 * 装配/引用/决策查询面走 DispatchDomainIT 真库）。
 */
class DispatcherCatalogPureTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("分组派生 收窄型仅INTERSECT 生成型含REPLACE或UNION 特殊批闸门控") {
            DispatcherCatalogService.familyOf(BuiltinDispatcherKeys.ACTIVE, setOf(StepOp.INTERSECT)) shouldBe
                DispatcherFamilyKind.NARROWING
            DispatcherCatalogService.familyOf(BuiltinDispatcherKeys.ORG, setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT)) shouldBe
                DispatcherFamilyKind.GENERATING
            DispatcherCatalogService.familyOf(BuiltinDispatcherKeys.PERSON, setOf(StepOp.REPLACE, StepOp.UNION)) shouldBe
                DispatcherFamilyKind.GENERATING
            DispatcherCatalogService.familyOf(
                BuiltinDispatcherKeys.CAPACITY,
                setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT),
            ) shouldBe
                DispatcherFamilyKind.SPECIAL
            DispatcherCatalogService.familyOf(BuiltinDispatcherKeys.GRID, setOf(StepOp.REPLACE, StepOp.UNION)) shouldBe
                DispatcherFamilyKind.SPECIAL
        }

        test("分组派生 插件类型按op词表自然归族") {
            DispatcherCatalogService.familyOf("plugin-only-narrow", setOf(StepOp.INTERSECT)) shouldBe
                DispatcherFamilyKind.NARROWING
            DispatcherCatalogService.familyOf("plugin-custom", setOf(StepOp.REPLACE)) shouldBe
                DispatcherFamilyKind.GENERATING
        }

        test("字段级configSchema建构器 注解词表与null形") {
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
            schema["type"].toString() shouldBe "\"object\""
            val properties = schema["properties"] as JsonObject
            properties.size shouldBe 10
            (properties["mode"] as JsonObject)["enum"]
                ?.let { it as JsonArray }
                ?.map { it.toString().trim('"') } shouldBe listOf("GRID_MEMBER", "DISTRICT_CREW")
            (properties["mode"] as JsonObject)["x-mode"].toString() shouldBe "true"
            (properties["regionKey"] as JsonObject)["x-single"].toString() shouldBe "true"
            (properties["regionKey"] as JsonObject)["x-keyCatalog"].toString() shouldBe "\"REGION\""
            (properties["usernames"] as JsonObject)["x-alias"].toString() shouldBe "\"target_username\""
            (properties["crewTreeKeys"] as JsonObject)["x-treeKeyCatalog"].toString() shouldBe "\"CREW_TREE\""
            (properties["geoListKeys"] as JsonObject)["x-listKeyCatalog"].toString() shouldBe "\"REGION_LIST\""
            (properties["expression"] as JsonObject)["x-script"].toString() shouldBe "true"
            (properties["routes"] as JsonObject)["x-rowsEditor"].toString() shouldBe "true"
            (properties["exempt"] as JsonObject)["type"].toString() shouldBe "\"boolean\""
            (properties["capacityLimit"] as JsonObject)["type"].toString() shouldBe "\"integer\""
            DispatcherConfigSchemas.nullSchema()["type"].toString() shouldBe "\"null\""
        }
    })
