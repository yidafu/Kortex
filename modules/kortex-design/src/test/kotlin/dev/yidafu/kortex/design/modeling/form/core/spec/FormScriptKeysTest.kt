package dev.yidafu.kortex.design.modeling.form.core.spec

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 脚本键集：取键全臂 + 旧键递归扫描（含数组与标量形态） */
class FormScriptKeysTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("词表常量") {
            FormScriptKeys.ALL shouldBe listOf("validateScript", "computeScript", "defaultValueScript")
            FormScriptKeys.LEGACY_EXPRESSION_KEYS shouldBe
                listOf("validateExpression", "computeRule", "defaultValueExpression", "conditionExpression")
        }

        test("取键全臂") {
            val ext = buildJsonObject { put("computeScript", "function evaluate(ctx){ return 1 }") }
            FormScriptKeys.scriptOf(ext, FormScriptKeys.COMPUTE) shouldBe "function evaluate(ctx){ return 1 }"
            FormScriptKeys.scriptOf(null, FormScriptKeys.COMPUTE).shouldBeNull() // null config
            FormScriptKeys.scriptOf(JsonPrimitive("scalar"), FormScriptKeys.COMPUTE).shouldBeNull() // 非对象
            // 非字符串
            FormScriptKeys.scriptOf(buildJsonObject { put("validateScript", JsonPrimitive(1)) }, FormScriptKeys.VALIDATE).shouldBeNull()
            FormScriptKeys.scriptOf(buildJsonObject { put("validateScript", "  ") }, FormScriptKeys.VALIDATE).shouldBeNull() // 空白
            FormScriptKeys.scriptOf(ext, "missingKey").shouldBeNull() // 键缺席
        }

        test("旧键递归扫描") {
            FormScriptKeys.legacyKeyOf(buildJsonObject { put("a", 1) }).shouldBeNull()
            FormScriptKeys.legacyKeyOf(JsonPrimitive("x")).shouldBeNull()
            FormScriptKeys.legacyKeyOf(buildJsonObject { put("nested", buildJsonObject { put("computeRule", "1") }) }) shouldBe
                "computeRule"
            FormScriptKeys.legacyKeyOf(
                buildJsonObject {
                    put(
                        "list",
                        JsonArray(
                            listOf(
                                JsonPrimitive("先走 null 臂"),
                                buildJsonObject { put("conditionExpression", "1") },
                            ),
                        ),
                    )
                },
            ) shouldBe "conditionExpression"
            FormScriptKeys.legacyKeyOf(buildJsonObject { put("list", JsonArray(listOf(JsonPrimitive("x")))) }).shouldBeNull()
        }
    })
