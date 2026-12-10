package dev.yidafu.kortex.design.modeling.form.core

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 布局节点计数（对象/数组递归展开，标量计 1） */
class FormLayoutCountTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("三类节点与嵌套") {
            countNodes(JsonPrimitive("x")) shouldBe 1
            countNodes(JsonObject(emptyMap())) shouldBe 1
            countNodes(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2)))) shouldBe 3 // 数组自身计 1 + 两标量
            val nested = JsonObject(mapOf("a" to JsonArray(listOf(JsonObject(mapOf("b" to JsonPrimitive(1)))))))
            countNodes(nested) shouldBe 4
        }
    })
