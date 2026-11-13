package dev.yidafu.kortex.intake.infra.auth

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.intake.IntakeItCfg
import dev.yidafu.kortex.intake.core.credential.IntakeCredentialService
import dev.yidafu.kortex.intake.core.credential.IssueCredentialCommand
import dev.yidafu.kortex.intake.domain.table.FieldMappingCarrier
import dev.yidafu.kortex.intake.domain.table.PayloadMappingCarrier
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import java.io.ByteArrayInputStream
import javax.sql.DataSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.MediaType
import org.springframework.mock.web.DelegatingServletInputStream
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.client.RestClient

/*
 * I1 验签链 IT（核心设计 §2-10 测试面矩阵行 1）：三头缺一 40140 / AK 三态同码 40141 / 错签 40142
 * （大写 hex 拒）/ 时间戳非数值与超窗 40143 / 轮换后旧 secret 即拒（无缓存窗口）/ 读体双闸 41302
 * （Content-Length 预检 + chunked/谎报累计截断）/ 验签后 body 二次消费（CachedBody 回放）/
 * 未预期异常兜底 50001 / 信封线格式与 GlobalExceptionHandler 逐字段一致。
 * HTTP 面走真服务器（RANDOM_PORT + RestClient——过滤器链/信封 converter 端到端真身）。
 */
@SpringBootTest(
    classes = [IntakeItCfg::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["kortex.crypto.key=it-crypto-key-7f3a9c41d2"],
)
class OpenApiAuthFilterIT {
    @Autowired
    private lateinit var service: IntakeCredentialService

    @Autowired
    private lateinit var dataSource: DataSource

    @Autowired
    private lateinit var verifier: OpenCredentialVerifier

    @LocalServerPort
    private var port: Int = 0

    /** HTTP 交互最小载体（exchange 全量取状态与体——错误态不走默认异常路径） */
    private data class Resp(
        val status: Int,
        val body: String,
    )

    private fun client(): RestClient = RestClient.builder().baseUrl("http://127.0.0.1:$port").build()

    private fun postOpen(
        path: String,
        body: ByteArray,
        headers: Map<String, String>,
    ): Resp {
        var spec =
            client()
                .post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
        headers.forEach { (k, v) -> spec = spec.header(k, v) }
        return spec.exchange { _, response -> Resp(response.statusCode.value(), response.bodyTo(String::class.java).orEmpty()) }
    }

    private fun getOpen(
        path: String,
        headers: Map<String, String>,
    ): Resp {
        var spec = client().get().uri(path)
        headers.forEach { (k, v) -> spec = spec.header(k, v) }
        return spec.exchange { _, response -> Resp(response.statusCode.value(), response.bodyTo(String::class.java).orEmpty()) }
    }

    // ------------------------------------------------------------------ 造数与签名辅助

    private fun issuedSecret(): Pair<String, String> {
        val issued =
            service.issue(
                IssueCredentialCommand(
                    appName = "auth-it",
                    systemKey = "auth-system",
                    displayName = "验签 IT 系统",
                    channel = "API",
                    payloadMapping =
                        PayloadMappingCarrier(
                            formKey = "it-form",
                            fieldMap = listOf(FieldMappingCarrier(path = "title", from = "$.t")),
                        ),
                    pullConfig = null,
                    dedupWindowSeconds = null,
                    remark = null,
                ),
            )
        return issued.row.appKey to issued.appSecret
    }

    private fun credentialId(appKey: String): Long =
        service
            .page(1, 200)
            .items
            .last { it.appKey == appKey }
            .id

    // ------------------------------------------------------------------ 判定序① 三头

    @Test
    fun `三头缺一各 40140 且信封线格式逐字段一致`() {
        val body = """{"t":"x"}""".toByteArray()
        val (appKey, secret) = issuedSecret()
        val ts = System.currentTimeMillis().toString()
        val signature = OpenApiSignature.sign(secret, "POST", "/api/open/form-data", body, ts)
        // 每次缺一头（其余两头有效）+ blank 形态（空串同判缺头）
        listOf(
            mapOf(OpenApiSignature.HEADER_TIMESTAMP to ts, OpenApiSignature.HEADER_SIGNATURE to signature),
            mapOf(OpenApiSignature.HEADER_ACCESS_KEY to appKey, OpenApiSignature.HEADER_SIGNATURE to signature),
            mapOf(OpenApiSignature.HEADER_ACCESS_KEY to appKey, OpenApiSignature.HEADER_TIMESTAMP to ts),
            mapOf(
                OpenApiSignature.HEADER_ACCESS_KEY to appKey,
                OpenApiSignature.HEADER_TIMESTAMP to " ",
                OpenApiSignature.HEADER_SIGNATURE to signature,
            ),
        ).forEach { headers ->
            val resp = postOpen("/api/open/form-data", body, headers)
            assertEquals(401, resp.status)
            val envelope = Json.parseToJsonElement(resp.body).jsonObject
            assertEquals(40140, envelope["code"]!!.jsonPrimitive.content.toInt())
            assertEquals("OPEN_AUTH_HEADER_MISSING", envelope["messageKey"]!!.jsonPrimitive.content)
            assertTrue(envelope["message"]!!.jsonPrimitive.content.isNotBlank())
            // 线格式与 GlobalExceptionHandler 一致：错误信封字段集 = code/message/messageKey
            // （traceId 未接入前 null 不落线格式——explicitNulls=false；data 无字段明细缺席）
            assertEquals(setOf("code", "message", "messageKey"), envelope.keys)
        }
    }

    // ------------------------------------------------------------------ 判定序②③ 时间戳

    @Test
    fun `时间戳非数值与超窗 40143`() {
        val body = """{"t":"x"}""".toByteArray()
        val (appKey, secret) = issuedSecret()
        // 非数值
        run {
            val signature = OpenApiSignature.sign(secret, "POST", "/api/open/form-data", body, "1")
            val resp =
                postOpen(
                    "/api/open/form-data",
                    body,
                    mapOf(
                        OpenApiSignature.HEADER_ACCESS_KEY to appKey,
                        OpenApiSignature.HEADER_TIMESTAMP to "not-a-number",
                        OpenApiSignature.HEADER_SIGNATURE to signature,
                    ),
                )
            assertEquals(401, resp.status)
            assertEquals(
                40143,
                Json
                    .parseToJsonElement(resp.body)
                    .jsonObject["code"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )
        }
        // 超窗（now - 400s，漂移窗缺省 ±300s）
        run {
            val stale = (System.currentTimeMillis() - 400_000).toString()
            val staleSign = OpenApiSignature.sign(secret, "POST", "/api/open/form-data", body, stale)
            val resp =
                postOpen(
                    "/api/open/form-data",
                    body,
                    mapOf(
                        OpenApiSignature.HEADER_ACCESS_KEY to appKey,
                        OpenApiSignature.HEADER_TIMESTAMP to stale,
                        OpenApiSignature.HEADER_SIGNATURE to staleSign,
                    ),
                )
            assertEquals(401, resp.status)
            assertEquals(
                40143,
                Json
                    .parseToJsonElement(resp.body)
                    .jsonObject["code"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )
        }
    }

    // ------------------------------------------------------------------ 判定序④⑤ AK 三态

    @Test
    fun `AK 不存在 DISABLED REVOKED 三态同码 40141`() {
        val body = """{"t":"x"}""".toByteArray()
        // 不存在
        run {
            val ts = System.currentTimeMillis().toString()
            val signature = OpenApiSignature.sign("whatever-secret", "POST", "/api/open/form-data", body, ts)
            val resp =
                postOpen(
                    "/api/open/form-data",
                    body,
                    mapOf(
                        OpenApiSignature.HEADER_ACCESS_KEY to "ak-" + "0".repeat(20),
                        OpenApiSignature.HEADER_TIMESTAMP to ts,
                        OpenApiSignature.HEADER_SIGNATURE to signature,
                    ),
                )
            assertEquals(401, resp.status)
            assertEquals(
                40141,
                Json
                    .parseToJsonElement(resp.body)
                    .jsonObject["code"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )
        }
        // DISABLED
        run {
            val (appKey, secret) = issuedSecret()
            service.disable(credentialId(appKey))
            val ts = System.currentTimeMillis().toString()
            val signature = OpenApiSignature.sign(secret, "POST", "/api/open/form-data", body, ts)
            val resp =
                postOpen(
                    "/api/open/form-data",
                    body,
                    mapOf(
                        OpenApiSignature.HEADER_ACCESS_KEY to appKey,
                        OpenApiSignature.HEADER_TIMESTAMP to ts,
                        OpenApiSignature.HEADER_SIGNATURE to signature,
                    ),
                )
            assertEquals(401, resp.status)
            assertEquals(
                40141,
                Json
                    .parseToJsonElement(resp.body)
                    .jsonObject["code"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )
        }
        // REVOKED
        run {
            val (appKey, secret) = issuedSecret()
            service.revoke(credentialId(appKey))
            val ts = System.currentTimeMillis().toString()
            val signature = OpenApiSignature.sign(secret, "POST", "/api/open/form-data", body, ts)
            val resp =
                postOpen(
                    "/api/open/form-data",
                    body,
                    mapOf(
                        OpenApiSignature.HEADER_ACCESS_KEY to appKey,
                        OpenApiSignature.HEADER_TIMESTAMP to ts,
                        OpenApiSignature.HEADER_SIGNATURE to signature,
                    ),
                )
            assertEquals(401, resp.status)
            assertEquals(
                40141,
                Json
                    .parseToJsonElement(resp.body)
                    .jsonObject["code"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )
        }
    }

    // ------------------------------------------------------------------ 判定序⑥ 错签

    @Test
    fun `错签 40142 含大写 hex 拒（严格比对不归一）`() {
        val body = """{"t":"x"}""".toByteArray()
        val (appKey, secret) = issuedSecret()
        val ts = System.currentTimeMillis().toString()
        // 错签
        run {
            val resp =
                postOpen(
                    "/api/open/form-data",
                    body,
                    mapOf(
                        OpenApiSignature.HEADER_ACCESS_KEY to appKey,
                        OpenApiSignature.HEADER_TIMESTAMP to ts,
                        OpenApiSignature.HEADER_SIGNATURE to "00" + "ab".repeat(31),
                    ),
                )
            assertEquals(401, resp.status)
            assertEquals(
                40142,
                Json
                    .parseToJsonElement(resp.body)
                    .jsonObject["code"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )
        }
        // 正确签名的大写形态（服务端不归一大小写 → 40142）
        run {
            val correct = OpenApiSignature.sign(secret, "POST", "/api/open/form-data", body, ts)
            val resp =
                postOpen(
                    "/api/open/form-data",
                    body,
                    mapOf(
                        OpenApiSignature.HEADER_ACCESS_KEY to appKey,
                        OpenApiSignature.HEADER_TIMESTAMP to ts,
                        OpenApiSignature.HEADER_SIGNATURE to correct.uppercase(),
                    ),
                )
            assertEquals(401, resp.status)
            assertEquals(
                40142,
                Json
                    .parseToJsonElement(resp.body)
                    .jsonObject["code"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )
        }
    }

    // ------------------------------------------------------------------ 轮换即时生效

    @Test
    fun `轮换后旧 secret 即拒 40141（直查无缓存窗口）`() {
        val body = """{"t":"x"}""".toByteArray()
        val (oldKey, oldSecret) = issuedSecret()
        val rotated = service.rotate(credentialId(oldKey))
        // 新 secret 即刻可用
        run {
            val ts = System.currentTimeMillis().toString()
            val signature = OpenApiSignature.sign(rotated.appSecret, "POST", "/api/open/form-data", body, ts)
            val resp =
                postOpen(
                    "/api/open/form-data",
                    body,
                    mapOf(
                        OpenApiSignature.HEADER_ACCESS_KEY to rotated.row.appKey,
                        OpenApiSignature.HEADER_TIMESTAMP to ts,
                        OpenApiSignature.HEADER_SIGNATURE to signature,
                    ),
                )
            assertEquals(200, resp.status)
        }
        // 旧 secret 即拒（无双活宽限期）
        run {
            val ts = System.currentTimeMillis().toString()
            val oldSign = OpenApiSignature.sign(oldSecret, "POST", "/api/open/form-data", body, ts)
            val resp =
                postOpen(
                    "/api/open/form-data",
                    body,
                    mapOf(
                        OpenApiSignature.HEADER_ACCESS_KEY to oldKey,
                        OpenApiSignature.HEADER_TIMESTAMP to ts,
                        OpenApiSignature.HEADER_SIGNATURE to oldSign,
                    ),
                )
            assertEquals(401, resp.status)
            assertEquals(
                40141,
                Json
                    .parseToJsonElement(resp.body)
                    .jsonObject["code"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )
        }
    }

    // ------------------------------------------------------------------ 通过面：CachedBody 回放 + sys 主体合成

    @Test
    fun `验签通过后 body 二次消费一致且 sys 主体与凭证快照透传`() {
        val body = """{"t":"二次消费"}""".toByteArray()
        val (appKey, secret) = issuedSecret()
        val ts = System.currentTimeMillis().toString()
        val signature = OpenApiSignature.sign(secret, "POST", "/api/open/form-data", body, ts)
        val resp =
            postOpen(
                "/api/open/form-data",
                body,
                mapOf(
                    OpenApiSignature.HEADER_ACCESS_KEY to appKey,
                    OpenApiSignature.HEADER_TIMESTAMP to ts,
                    OpenApiSignature.HEADER_SIGNATURE to signature,
                ),
            )
        assertEquals(200, resp.status)
        val data = Json.parseToJsonElement(resp.body).jsonObject["data"]!!.jsonObject
        // 参数解析消费（body1）与手动二次读体（body2）逐字节一致——CachedBody 回放
        assertEquals("""{"t":"二次消费"}""", data["body1"]!!.jsonPrimitive.content)
        assertEquals("""{"t":"二次消费"}""", data["body2"]!!.jsonPrimitive.content)
        // sys:* 主体合成（R5——X-Actor-Id 缺失不拒，机器主体由凭证合成；显示名 = display_name 快照）
        assertEquals("sys:auth-system", data["actor"]!!.jsonPrimitive.content)
        assertEquals("验签 IT 系统", data["actorName"]!!.jsonPrimitive.content)
        assertEquals("auth-system", data["systemKey"]!!.jsonPrimitive.content)
        assertEquals("API", data["channel"]!!.jsonPrimitive.content)
    }

    @Test
    fun `GET 无体请求按空字节数组摘要验签通过`() {
        val (appKey, secret) = issuedSecret()
        val ts = System.currentTimeMillis().toString()
        val signature = OpenApiSignature.sign(secret, "GET", "/api/open/form-data/KEY1", ByteArray(0), ts)
        val resp =
            getOpen(
                "/api/open/form-data/KEY1",
                mapOf(
                    OpenApiSignature.HEADER_ACCESS_KEY to appKey,
                    OpenApiSignature.HEADER_TIMESTAMP to ts,
                    OpenApiSignature.HEADER_SIGNATURE to signature,
                ),
            )
        assertEquals(200, resp.status)
    }

    // ------------------------------------------------------------------ 读体双闸（直调过滤器）

    @Test
    fun `Content-Length 预检超限不读体直拒 41302`() {
        val filter = OpenApiAuthFilter(verifier, maxBodyBytes = 32)
        val request = MockHttpServletRequest("POST", "/api/open/form-data")
        request.setContent(ByteArray(64))
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()
        filter.doFilter(request, response, chain)
        assertEquals(413, response.status)
        val envelope = Json.parseToJsonElement(response.contentAsString).jsonObject
        assertEquals(41302, envelope["code"]!!.jsonPrimitive.content.toInt())
        assertEquals("OPEN_AUTH_PAYLOAD_TOO_LARGE", envelope["messageKey"]!!.jsonPrimitive.content)
        assertNull(chain.request) // 链未放行（MockFilterChain 未收到请求）
    }

    @Test
    fun `谎报 Content-Length 与 chunked 累计字节截断 41302`() {
        val filter = OpenApiAuthFilter(verifier, maxBodyBytes = 32)
        // 谎报头：声明 4 字节实际流 64 字节（gate 1 放行 → 累计截断）
        val lying = lyingRequest(declaredLength = 4)
        val lyingResponse = MockHttpServletResponse()
        filter.doFilter(lying, lyingResponse, MockFilterChain())
        assertEquals(413, lyingResponse.status)
        assertEquals(
            41302,
            Json
                .parseToJsonElement(lyingResponse.contentAsString)
                .jsonObject["code"]!!
                .jsonPrimitive.content
                .toInt(),
        )
        // chunked：无 Content-Length（-1 不触发预检）→ 累计截断
        val chunked = lyingRequest(declaredLength = -1)
        val chunkedResponse = MockHttpServletResponse()
        filter.doFilter(chunked, chunkedResponse, MockFilterChain())
        assertEquals(413, chunkedResponse.status)
        assertEquals(
            41302,
            Json
                .parseToJsonElement(chunkedResponse.contentAsString)
                .jsonObject["code"]!!
                .jsonPrimitive.content
                .toInt(),
        )
    }

    /** Spring 7 mock 无 setInputStream——包装器覆写长度与流（谎报/chunked 造流） */
    private class LyingBodyRequest(
        request: MockHttpServletRequest,
        private val declaredLength: Long,
        private val stream: ServletInputStream,
    ) : HttpServletRequestWrapper(request) {
        override fun getContentLengthLong(): Long = declaredLength

        override fun getInputStream(): ServletInputStream = stream
    }

    private fun lyingRequest(declaredLength: Long): LyingBodyRequest =
        LyingBodyRequest(
            MockHttpServletRequest("POST", "/api/open/form-data"),
            declaredLength,
            DelegatingServletInputStream(ByteArrayInputStream(ByteArray(64))),
        )

    // ------------------------------------------------------------------ 未预期异常兜底

    @Test
    fun `验签链未预期异常兜底 50001 信封直写`() {
        val body = """{"t":"x"}""".toByteArray()
        val (appKey, secret) = issuedSecret()
        val id = credentialId(appKey)
        // 直接改库破坏密文（enc:v1: 形态但 base64 损坏——解密兜底异常路径）
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute("UPDATE kx_intake_credential SET secret_enc = 'enc:v1:###' WHERE id = $id")
            }
        }
        val ts = System.currentTimeMillis().toString()
        val signature = OpenApiSignature.sign(secret, "POST", "/api/open/form-data", body, ts)
        val resp =
            postOpen(
                "/api/open/form-data",
                body,
                mapOf(
                    OpenApiSignature.HEADER_ACCESS_KEY to appKey,
                    OpenApiSignature.HEADER_TIMESTAMP to ts,
                    OpenApiSignature.HEADER_SIGNATURE to signature,
                ),
            )
        assertEquals(500, resp.status)
        assertEquals(
            50001,
            Json
                .parseToJsonElement(resp.body)
                .jsonObject["code"]!!
                .jsonPrimitive.content
                .toInt(),
        )
    }
}

/** 开放面回声控制器（测试桩——I3 落码前证明验签后 body 可二次消费与主体合成） */
@RestController
class OpenEchoController {
    @PostMapping("/open/form-data")
    fun echo(
        @RequestBody body1: String,
        request: HttpServletRequest,
    ): EchoView {
        // 第二次消费（参数解析已读一次——CachedBody 回放证明）
        val body2 = request.inputStream.readBytes().decodeToString()
        val credential = request.getAttribute(OpenApiAuthFilter.CREDENTIAL_ATTRIBUTE) as VerifiedCredential
        val actor = ActorContext.get()
        return EchoView(
            body1 = body1,
            body2 = body2,
            actor = actor?.username,
            actorName = actor?.name,
            systemKey = credential.systemKey,
            channel = credential.channel,
        )
    }

    @GetMapping("/open/form-data/{businessKey}")
    fun detail(): Map<String, String> = emptyMap()
}

@Serializable
data class EchoView(
    val body1: String,
    val body2: String,
    val actor: String?,
    val actorName: String?,
    val systemKey: String,
    val channel: String,
)
