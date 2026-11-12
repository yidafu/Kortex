package dev.yidafu.kortex.design.modeling.form.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 布局节点计数（对象/数组递归展开，标量计 1） */
class FormLayoutCountTest {
    @Test
    fun `三类节点与嵌套`() {
        assertEquals(1, countNodes(JsonPrimitive("x")))
        assertEquals(1, countNodes(JsonObject(emptyMap())))
        assertEquals(3, countNodes(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))))) // 数组自身计 1 + 两标量
        val nested = JsonObject(mapOf("a" to JsonArray(listOf(JsonObject(mapOf("b" to JsonPrimitive(1)))))))
        assertEquals(4, countNodes(nested))
    }
}
