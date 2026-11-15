package dev.yidafu.kortex.common.json

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/*
 * KJson 三开关门禁（测试用例-平台底座.md §4 提案 → 缺口收口批落位，2026-11-14）：
 * 三开关任一被误改 = spec 演进容错 / OpenAPI optional 语义全线漂移——配置快照即防回归锚；
 * JsonElementCarrier 往返 = JSONB 列双函数单源行为锚（§4 载体行）。
 */
class KJsonTest {
    @Serializable
    data class SampleDto(
        val known: String,
        val nullable: String? = null,
        val defaulted: Int = 7,
    )

    @Test
    fun `三开关快照——ignoreUnknownKeys 与 explicitNulls 与 encodeDefaults 缺一即红`() {
        val config = KJson.default.configuration
        assertTrue(config.ignoreUnknownKeys, "未知键必须容忍（kotlinx 默认抛错方向相反——spec 演进容错锚）")
        assertFalse(config.explicitNulls, "nullable null 不落线格式（OpenAPI optional 语义对齐）")
        assertFalse(config.encodeDefaults, "默认值字段不编码（DTO 默认值 ↔ OpenAPI optional 语义映射）")
    }

    @Test
    fun `未知键容忍实测——解码带未知键不抛`() {
        val dto = KJson.default.decodeFromString(SampleDto.serializer(), """{"known":"a","extra":1}""")
        assertEquals("a", dto.known)
    }

    @Test
    fun `已知键缺失仍抛——kotlinx 必填语义不因容忍开关放宽`() {
        val ex =
            assertFailsWith<SerializationException> {
                KJson.default.decodeFromString(SampleDto.serializer(), """{"extra":1}""")
            }
        assertTrue(ex.message.orEmpty().contains("known"), "缺键异常须点名必填字段 known：${ex.message}")
    }

    @Test
    fun `explicitNulls 与 encodeDefaults 线格式——缺省值与 null 零扰动`() {
        // 缺省面：默认值不编码 + null 不落线 → 空对象（known 必填除外）
        assertEquals("""{"known":"a"}""", KJson.default.encodeToString(SampleDto.serializer(), SampleDto("a")))
        // 显式面：有值字段正常编码
        assertEquals(
            """{"known":"a","nullable":"n","defaulted":1}""",
            KJson.default.encodeToString(SampleDto.serializer(), SampleDto("a", "n", 1)),
        )
    }

    @Test
    fun `JsonElementCarrier 往返——对象数组标量 null 深层嵌套全族等价`() {
        val element =
            buildJsonObject {
                put("str", JsonPrimitive("v"))
                put("num", JsonPrimitive(3))
                put("bool", JsonPrimitive(true))
                put("nul", JsonNull)
                put(
                    "arr",
                    buildJsonArray {
                        add(JsonPrimitive(1))
                        add(buildJsonObject { put("deep", JsonPrimitive("x")) })
                    },
                )
                put("obj", buildJsonObject { put("nested", buildJsonArray { add(JsonPrimitive(false)) }) })
            }
        val raw = JsonElementCarrier.serialize(element)
        assertEquals(element, JsonElementCarrier.deserialize(raw))
    }

    @Test
    fun `JsonElementCarrier 与 KJson 单源——carrier 通道即 KJson 线格式`() {
        val element = buildJsonObject { put("k", JsonPrimitive("v")) }
        assertEquals(
            KJson.default.encodeToString(
                kotlinx.serialization.json.JsonElement
                    .serializer(),
                element,
            ),
            JsonElementCarrier.serialize(element),
        )
        // JSONB 列语义：raw 文本直接 parse 回读（列解码双函数单源）
        assertEquals(element, JsonElementCarrier.deserialize("""{"k":"v"}"""))
    }
}
