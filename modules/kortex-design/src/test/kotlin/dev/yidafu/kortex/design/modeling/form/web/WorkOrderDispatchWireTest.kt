package dev.yidafu.kortex.design.modeling.form.web

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.WorkOrderDispatchRequest
import dev.yidafu.kortex.design.api.WorkOrderDispatchResponse
import dev.yidafu.kortex.design.modeling.form.web.mapper.toWire
import dev.yidafu.kortex.flow.api.NodeRuleRef
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test

class WorkOrderDispatchWireTest {
    @Test
    fun `clearing requires explicit null and echoes it with new version`() {
        val json = KJson.default
        val clear = json.decodeFromString<WorkOrderDispatchRequest>("""{"versionNo":3,"spec":null}""")
        assertEquals(WorkOrderDispatchRequest(3, JsonNull), clear)
        assertFailsWith<SerializationException> {
            json.decodeFromString<WorkOrderDispatchRequest>("""{"versionNo":3}""")
        }
        val encoded = json.encodeToString(WorkOrderDispatchResponse(4, JsonNull))
        assertEquals(json.parseToJsonElement("""{"versionNo":4,"spec":null}"""), json.parseToJsonElement(encoded))
    }

    @Test
    fun `release wire exposes the four pinned rule attributes without a node key`() {
        val wire = NodeRuleRef("ff-wo:form", 2, "RR", listOf("DISPATCH_CENTER")).toWire()
        val json = KJson.default
        assertEquals(
            setOf("ruleKey", "ruleVersion", "multiPersonStrategy", "fallbackChain"),
            json.parseToJsonElement(json.encodeToString(wire)).jsonObject.keys,
        )
    }
}
