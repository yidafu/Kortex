package dev.yidafu.kortex

import dev.yidafu.kortex.common.json.KJson
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.web.client.HttpStatusCodeException
import org.springframework.web.client.RestClient
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/**
 * /form-widgets 写面信封 IT（全装配真 HTTP；C1 批三写端点收口守卫）：
 * 注册（CUSTOM 固定来源 + 封闭集 42238）→ 详情投影 → 更新三来源策略（BUILTIN 结构列 40920 /
 * 元数据放行 / CAS 40902）→ 启停（默认组件 40921 / 聚合面写后即生效）。
 * 既有域 IT（显式 @Import 清单）不经平台信封 converter 全链——本类以全装配补位（EnvelopeWireIT 先例）。
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["kortex.crypto.key=it-crypto-key-0123456789abcdef"],
)
@Testcontainers
class FormWidgetWriteFaceIT {
    companion object {
        @Container
        @ServiceConnection
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:19-alpine")
    }

    @LocalServerPort
    var port: Int = 0

    private val client: RestClient by lazy {
        RestClient
            .builder()
            .baseUrl("http://localhost:$port")
            .defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            // SYSTEM 豁免档（ActorResolutionFilter 主数据解析豁免——域种子人员不在场）
            .defaultHeader("X-Actor-Id", "SYSTEM")
            .build()
    }

    /** 请求体 = 预序列化 JSON 字符串（RestClient 默认 converter 无 kotlinx Map 写臂——EnvelopeWireIT 同款） */
    private fun jsonBody(value: Any?): String = KJson.default.encodeToString(JsonElement.serializer(), jsonElement(value))

    private fun jsonElement(value: Any?): JsonElement =
        when (value) {
            null -> JsonNull
            is Map<*, *> ->
                buildJsonObject {
                    value.forEach { (k, v) -> put(k.toString(), jsonElement(v)) }
                }
            is List<*> ->
                buildJsonArray {
                    value.forEach { add(jsonElement(it)) }
                }
            else -> JsonPrimitive(value.toString())
        }

    private fun post(
        uri: String,
        body: Map<String, Any?>,
    ): String =
        client
            .post()
            .uri(uri)
            .body(jsonBody(body))
            .retrieve()
            .body(String::class.java)!!

    private fun put(
        uri: String,
        body: Map<String, Any?>,
    ): String =
        client
            .put()
            .uri(uri)
            .body(jsonBody(body))
            .retrieve()
            .body(String::class.java)!!

    private fun get(uri: String): String =
        client
            .get()
            .uri(uri)
            .retrieve()
            .body(String::class.java)!!

    /** 错误信封读取（4xx/5xx → HttpStatusCodeException 包裹，body 即同构错误信封） */
    private fun errorEnvelope(
        isPost: Boolean,
        uri: String,
        body: Map<String, Any?>,
    ): Pair<Int, String> =
        try {
            val raw = if (isPost) post(uri, body) else put(uri, body)
            error("期望错误响应，实际成功：$raw")
        } catch (ex: HttpStatusCodeException) {
            val envelope = KJson.default.parseToJsonElement(ex.responseBodyAsString).jsonObject
            envelope["code"]!!.jsonPrimitive.content.toInt() to envelope["messageKey"]!!.jsonPrimitive.content
        }

    private fun envelopeCode(body: String): Int =
        KJson.default
            .parseToJsonElement(body)
            .jsonObject["code"]!!
            .jsonPrimitive.content
            .toInt()

    @Test
    fun `注册与详情投影信封`() {
        val key = "wface-reg"
        val registered =
            post(
                "/api/form-widgets",
                mapOf(
                    "widgetKey" to key,
                    "name" to "写面注册组件",
                    "dataTypes" to listOf("string"),
                    "sortNo" to 5,
                ),
            )
        assertEquals(0, envelopeCode(registered), "注册信封 code=0")
        val detail =
            KJson.default
                .parseToJsonElement(get("/api/form-widgets/$key"))
                .jsonObject["data"]!!
                .jsonObject
        assertEquals("CUSTOM", detail["source"]!!.jsonPrimitive.content, "来源服务端固定 CUSTOM")
        assertEquals("ENABLED", detail["status"]!!.jsonPrimitive.content)
        assertEquals(0, detail["referenceCount"]!!.jsonPrimitive.content.toInt())

        // 重名注册 → 42201（widget_key 已存在）
        val (dupCode, _) =
            errorEnvelope(
                true,
                "/api/form-widgets",
                mapOf(
                    "widgetKey" to key,
                    "name" to "重复",
                    "dataTypes" to listOf("string"),
                ),
            )
        assertEquals(42201, dupCode)
        // dataType 越封闭集 → 42238（D20 封闭集不开放注册）
        val (ghostCode, ghostKey) =
            errorEnvelope(
                true,
                "/api/form-widgets",
                mapOf(
                    "widgetKey" to "wface-ghost",
                    "name" to "越集",
                    "dataTypes" to listOf("ghost"),
                ),
            )
        assertEquals(42238, ghostCode)
        assertEquals("WIDGET_DATATYPE_INVALID", ghostKey)
    }

    @Test
    fun `更新三来源策略与启停信封`() {
        val key = "wface-tog"
        val registered =
            KJson.default
                .parseToJsonElement(
                    post(
                        "/api/form-widgets",
                        mapOf(
                            "widgetKey" to key,
                            "name" to "启停组件",
                            "dataTypes" to listOf("string"),
                        ),
                    ),
                ).jsonObject["data"]!!
                .jsonObject
        val version = registered["versionNo"]!!.jsonPrimitive.content.toLong()

        // BUILTIN 结构列越界 → 40920（结构列锁定，M03 §3.7）
        val (lockedCode, lockedKey) =
            errorEnvelope(
                false,
                "/api/form-widgets/input",
                mapOf("version" to 0, "dataTypes" to listOf("string")),
            )
        assertEquals(40920, lockedCode)
        assertEquals("WIDGET_SOURCE_FIELD_LOCKED", lockedKey)
        // BUILTIN 元数据可改（code=0）
        assertEquals(0, envelopeCode(put("/api/form-widgets/input", mapOf("version" to 0, "sortNo" to 99))))

        // CUSTOM 全量可改 → version+1；旧版本 CAS → 40902
        assertEquals(0, envelopeCode(put("/api/form-widgets/$key", mapOf("version" to version, "sortNo" to 7))))
        val (casCode, _) = errorEnvelope(false, "/api/form-widgets/$key", mapOf("version" to version, "sortNo" to 8))
        assertEquals(40902, casCode)

        // 默认组件停用拒 → 40921（input 持 string 默认）
        val (deniedCode, deniedKey) =
            errorEnvelope(
                true,
                "/api/form-widgets/input/status",
                mapOf("status" to "DISABLED", "version" to 1),
            )
        assertEquals(40921, deniedCode)
        assertEquals("WIDGET_DEFAULT_DISABLE_DENIED", deniedKey)

        // 无默认 CUSTOM 停用 → 0；聚合面（renderPackage 数据源）随即隐去——写后即生效
        assertEquals(
            0,
            envelopeCode(
                post("/api/form-widgets/$key/status", mapOf("status" to "DISABLED", "version" to version + 1)),
            ),
        )
        val meta =
            KJson.default
                .parseToJsonElement(get("/api/form-meta"))
                .jsonObject["data"]!!
                .jsonObject
        val widgetKeys = meta["widgets"]!!.jsonArray.map { it.jsonObject["widgetKey"]!!.jsonPrimitive.content }
        assertFalse(key in widgetKeys, "停用组件隐去聚合面")
        assertTrue("input" in widgetKeys, "BUILTIN 默认组件在场")

        // 启用回环 → 0
        assertEquals(
            0,
            envelopeCode(
                post("/api/form-widgets/$key/status", mapOf("status" to "ENABLED", "version" to version + 2)),
            ),
        )
    }
}
