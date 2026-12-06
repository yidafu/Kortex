package dev.yidafu.kortex

import dev.yidafu.kortex.common.json.KJson
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/**
 * 信封 wire 面回归 IT（全装配真 HTTP——三缺陷守卫，P6.1 E2E 首跑炸出后修复的断言固化）：
 * ① ResponseEntity<Unit> 响应写臂（fields PUT——信封 converter 无 Unit 臂时 50001）；
 * ② 裸 List<T> 响应泛型实参（fields / wo-types tree GET——运行时 createType() 丢实参时 50001）；
 * ③ GET /form-meta 聚合（契约既有控制器缺位时 40401——AddFieldDialog 恒禁用根因）。
 * 既有域 IT（显式 @Import 清单）不经平台信封 converter 全链，漏检此三面——本类以全装配补位。
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["kortex.crypto.key=it-crypto-key-0123456789abcdef"],
)
@Testcontainers
class EnvelopeWireIT {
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

    /** 请求体 = 预序列化 JSON 字符串（RestClient 默认 converter 无 kotlinx Map 写臂） */
    private fun jsonBody(value: Any?): String = KJson.default.encodeToString(JsonElement.serializer(), jsonElement(value))

    private fun jsonElement(value: Any?): JsonElement =
        when (value) {
            null -> kotlinx.serialization.json.JsonNull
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

    private fun get(uri: String): String =
        client
            .get()
            .uri(uri)
            .retrieve()
            .body(String::class.java)!!

    private fun post(
        uri: String,
        idemKey: String,
        body: Map<String, String>,
    ): String =
        client
            .post()
            .uri(uri)
            .header("Idempotency-Key", idemKey)
            .body(jsonBody(body))
            .retrieve()
            .body(String::class.java)!!

    private fun put(
        uri: String,
        body: Any,
    ): String =
        client
            .put()
            .uri(uri)
            .body(jsonBody(body))
            .retrieve()
            .body(String::class.java)!!

    /** 4xx 不抛——取原样错误信封体（错误面断言用） */
    private fun putErrorBody(
        uri: String,
        body: Any,
    ): String =
        client
            .put()
            .uri(uri)
            .body(jsonBody(body))
            .retrieve()
            .onStatus({ it.isError }) { _, _ -> }
            .body(String::class.java)!!

    private fun envelopeCode(body: String): Int =
        KJson.default
            .parseToJsonElement(body)
            .jsonObject["code"]!!
            .jsonPrimitive.content
            .toInt()

    @Test
    fun `fields PUT Unit 臂与 GET 列表泛型臂写读回环`() {
        val formKey = "envwire-${System.nanoTime()}"
        val created = post("/api/forms", "envwire-idem-$formKey", mapOf("formKey" to formKey, "name" to "信封回归表单"))
        assertEquals(0, envelopeCode(created), "创建信封 code=0")
        val rows =
            listOf(
                mapOf<String, Any?>(
                    "fieldKey" to "it_title",
                    "parentFieldKey" to null,
                    "label" to "标题",
                    "dataType" to "string",
                    "widget" to "input",
                    "required" to false,
                    "readonly" to false,
                    "hidden" to false,
                    "dictKey" to null,
                    "dictLeafOnly" to true,
                    "semanticRole" to null,
                    "sensitiveLevel" to "NONE",
                    "sortNo" to 0,
                    "extJson" to null,
                ),
            )
        val putBody = put("/api/forms/$formKey/fields", rows)
        assertEquals(0, envelopeCode(putBody), "fields PUT（Unit 声明）信封 code=0——converter Unit 写臂")
        val dataArray =
            KJson.default
                .parseToJsonElement(get("/api/forms/$formKey/fields"))
                .jsonObject["data"]!!
                .jsonArray
        assertEquals(1, dataArray.size)
        assertEquals("it_title", dataArray[0].jsonObject["fieldKey"]!!.jsonPrimitive.content)
    }

    @Test
    fun `错误信封 42201 字段级明细为结构化对象（非 toString 串）`() {
        val formKey = "envwire-issue-${System.nanoTime()}"
        assertEquals(
            0,
            envelopeCode(post("/api/forms", "envwire-idem-$formKey", mapOf("formKey" to formKey, "name" to "明细信封"))),
        )
        val rows =
            listOf(
                mapOf<String, Any?>(
                    "fieldKey" to "bad_type",
                    "parentFieldKey" to null,
                    "label" to "非法类型",
                    "dataType" to "json",
                    "widget" to "input",
                    "required" to false,
                    "readonly" to false,
                    "hidden" to false,
                    "dictKey" to null,
                    "dictLeafOnly" to true,
                    "semanticRole" to null,
                    "sensitiveLevel" to "NONE",
                    "sortNo" to 0,
                    "extJson" to null,
                ),
            )
        val errorBody = putErrorBody("/api/forms/$formKey/fields", rows)
        val root = KJson.default.parseToJsonElement(errorBody).jsonObject
        assertEquals(42201, root["code"]!!.jsonPrimitive.content.toInt(), "dataType 封闭集越界 → 42201")
        // 明细须为 {field,message} 对象数组——信封转换器的运行时 walker 掉 toString 时此处回退成字符串
        val issue = root["data"]!!.jsonArray.single().jsonObject
        assertEquals("bad_type", issue["field"]!!.jsonPrimitive.content)
        assertTrue(issue["message"]!!.jsonPrimitive.content.contains("dataType 不在封闭集"))
    }

    @Test
    fun `form-meta 聚合三段与 wo-types tree 列表信封`() {
        val meta =
            KJson.default
                .parseToJsonElement(get("/api/form-meta"))
                .jsonObject["data"]!!
                .jsonObject
        assertTrue(meta["widgets"]!!.jsonArray.isNotEmpty(), "widget 元数据非空（24 BUILTIN 种子）")
        assertTrue(meta["dataTypes"]!!.jsonArray.isNotEmpty(), "dataType 兼容矩阵非空")
        val ruleTypes = meta["validationRuleTypes"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue("required" in ruleTypes, "校验规则封闭集含 required")
        val tree = KJson.default.parseToJsonElement(get("/api/wo-types/tree")).jsonObject["data"]
        assertTrue(tree is JsonArray, "wo-types tree 裸 List 泛型臂信封 data 数组")
    }
}
