package dev.yidafu.kortex.common.json

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/*
 * KJson 三开关门禁（提案 → 缺口收口批落位，2026-11-14）：
 * 三开关任一被误改 = spec 演进容错 / OpenAPI optional 语义全线漂移——配置快照即防回归锚；
 * JsonElementCarrier 往返 = JSONB 列双函数单源行为锚。
 */
class KJsonTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("三开关快照——ignoreUnknownKeys 与 explicitNulls 与 encodeDefaults 缺一即红") {
            val config = KJson.default.configuration
            config.ignoreUnknownKeys.shouldBe(true, "未知键必须容忍（kotlinx 默认抛错方向相反——spec 演进容错锚）")
            config.explicitNulls.shouldBe(false, "nullable null 不落线格式（OpenAPI optional 语义对齐）")
            config.encodeDefaults.shouldBe(false, "默认值字段不编码（DTO 默认值 ↔ OpenAPI optional 语义映射）")
        }

        test("未知键容忍实测——解码带未知键不抛") {
            val dto = KJson.default.decodeFromString(SampleDto.serializer(), """{"known":"a","extra":1}""")
            dto.known shouldBe "a"
        }

        test("已知键缺失仍抛——kotlinx 必填语义不因容忍开关放宽") {
            val ex =
                shouldThrow<SerializationException> {
                    KJson.default.decodeFromString(SampleDto.serializer(), """{"extra":1}""")
                }
            ex.message
                .orEmpty()
                .contains("known")
                .shouldBe(true, "缺键异常须点名必填字段 known：${ex.message}")
        }

        test("explicitNulls 与 encodeDefaults 线格式——缺省值与 null 零扰动") {
            // 缺省面：默认值不编码 + null 不落线 → 空对象（known 必填除外）
            KJson.default.encodeToString(SampleDto.serializer(), SampleDto("a")) shouldBe """{"known":"a"}"""
            // 显式面：有值字段正常编码
            KJson.default.encodeToString(SampleDto.serializer(), SampleDto("a", "n", 1)) shouldBe
                """{"known":"a","nullable":"n","defaulted":1}"""
        }

        test("JsonElementCarrier 往返——对象数组标量 null 深层嵌套全族等价") {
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
            JsonElementCarrier.deserialize(raw) shouldBe element
        }

        test("JsonElementCarrier 与 KJson 单源——carrier 通道即 KJson 线格式") {
            val element = buildJsonObject { put("k", JsonPrimitive("v")) }
            JsonElementCarrier.serialize(element) shouldBe
                KJson.default.encodeToString(
                    JsonElement
                        .serializer(),
                    element,
                )
            // JSONB 列语义：raw 文本直接 parse 回读（列解码双函数单源）
            JsonElementCarrier.deserialize("""{"k":"v"}""") shouldBe element
        }
    })

@Serializable
private data class SampleDto(
    val known: String,
    val nullable: String? = null,
    val defaulted: Int = 7,
)
