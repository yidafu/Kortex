package dev.yidafu.kortex.design.modeling.form.core.spec

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 脚本键集：取键全臂 + 旧键递归扫描（含数组与标量形态） */
class FormScriptKeysTest {
    @Test
    fun `词表常量`() {
        assertEquals(listOf("validateScript", "computeScript", "defaultValueScript"), FormScriptKeys.ALL)
        assertEquals(
            listOf("validateExpression", "computeRule", "defaultValueExpression", "conditionExpression"),
            FormScriptKeys.LEGACY_EXPRESSION_KEYS,
        )
    }

    @Test
    fun `取键全臂`() {
        val ext = buildJsonObject { put("computeScript", "function evaluate(ctx){ return 1 }") }
        assertEquals("function evaluate(ctx){ return 1 }", FormScriptKeys.scriptOf(ext, FormScriptKeys.COMPUTE))
        assertNull(FormScriptKeys.scriptOf(null, FormScriptKeys.COMPUTE)) // null config
        assertNull(FormScriptKeys.scriptOf(JsonPrimitive("scalar"), FormScriptKeys.COMPUTE)) // 非对象
        assertNull(FormScriptKeys.scriptOf(buildJsonObject { put("validateScript", JsonPrimitive(1)) }, FormScriptKeys.VALIDATE)) // 非字符串
        assertNull(FormScriptKeys.scriptOf(buildJsonObject { put("validateScript", "  ") }, FormScriptKeys.VALIDATE)) // 空白
        assertNull(FormScriptKeys.scriptOf(ext, "missingKey")) // 键缺席
    }

    @Test
    fun `旧键递归扫描`() {
        assertNull(FormScriptKeys.legacyKeyOf(buildJsonObject { put("a", 1) }))
        assertNull(FormScriptKeys.legacyKeyOf(JsonPrimitive("x")))
        assertEquals(
            "computeRule",
            FormScriptKeys.legacyKeyOf(buildJsonObject { put("nested", buildJsonObject { put("computeRule", "1") }) }),
        )
        assertEquals(
            "conditionExpression",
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
            ),
        )
        assertNull(
            FormScriptKeys.legacyKeyOf(buildJsonObject { put("list", JsonArray(listOf(JsonPrimitive("x")))) }),
        )
    }
}
