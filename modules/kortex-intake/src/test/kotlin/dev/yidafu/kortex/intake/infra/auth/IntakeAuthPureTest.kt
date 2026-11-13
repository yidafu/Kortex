package dev.yidafu.kortex.intake.infra.auth

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.intake.api.IntakeErrorCodes
import dev.yidafu.kortex.intake.domain.repository.IntakeCredentialRepository
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

/*
 * 验签链纯函数/过滤器分支单测（kover 补强——HTTP 面不可达臂）：
 * OpenApiSignature 双 overload + pathAndQuery 逐字节口径；ServletErrorEnvelopeWriter data 承载两态；
 * HashingRequestWrapper 单字节/批量/未消费/重复取摘要四态；OpenApiAuthFilter 验签抛出型拒绝 +
 * 通过链单字节回放（CachedBody 包装器分支）。
 */
class IntakeAuthPureTest {
    // ------------------------------------------------------------------ 签名算法

    @Test
    fun `stringToSign 拼装与双 overload 签名一致`() {
        val body = """{"k":"v"}""".toByteArray()
        val digest = CryptoBox.sha256Hex(body)
        val stringToSign = OpenApiSignature.stringToSign("POST", "/api/open/form-data", digest, "1700000000000")
        assertEquals("POST\n/api/open/form-data\n$digest\n1700000000000", stringToSign)
        // 双 overload 同参同签（内部经同条 stringToSign 收口）
        val viaBody = OpenApiSignature.sign("secret", "POST", "/api/open/form-data", body, "1700000000000")
        val viaString = OpenApiSignature.sign("secret", stringToSign)
        assertEquals(viaBody, viaString)
        // 小写 hex 64 字符
        assertEquals(64, viaBody.length)
        assertTrue(viaBody.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `pathAndQuery 原样拼 query 不重排不重编码`() {
        val noQuery = MockHttpServletRequest("GET", "/api/open/work-orders")
        assertEquals("/api/open/work-orders", OpenApiSignature.pathAndQuery(noQuery))
        val withQuery = MockHttpServletRequest("GET", "/api/open/work-orders")
        withQuery.queryString = "b=2&a=%20x&c=1"
        assertEquals("/api/open/work-orders?b=2&a=%20x&c=1", OpenApiSignature.pathAndQuery(withQuery))
    }

    // ------------------------------------------------------------------ 信封直写

    @Test
    fun `信封直写 data 承载两态与线格式`() {
        // 无字段明细：data 缺席（issues null → explicitNulls 不落）
        run {
            val response = MockHttpServletResponse()
            ServletErrorEnvelopeWriter.write(response, KortexException(IntakeErrorCodes.AK_HEADER_MISSING, "缺头"))
            assertEquals(401, response.status)
            val envelope = Json.parseToJsonElement(response.contentAsString).jsonObject
            assertEquals(40140, envelope["code"]!!.jsonPrimitive.content.toInt())
            assertEquals(setOf("code", "message", "messageKey"), envelope.keys)
        }
        // 带字段明细：data 承载 FieldIssue 数组（与 GlobalExceptionHandler 42201 面同构）
        run {
            val response = MockHttpServletResponse()
            ServletErrorEnvelopeWriter.write(
                response,
                KortexException(ErrorCodes.VALIDATION_FAILED, "校验失败", listOf(FieldIssue("channel", "机器四值"))),
            )
            assertEquals(422, response.status)
            val envelope = Json.parseToJsonElement(response.contentAsString).jsonObject
            val issues = envelope["data"]!!.jsonArray
            assertEquals("channel", issues[0].jsonObject["field"]!!.jsonPrimitive.content)
            assertEquals("机器四值", issues[0].jsonObject["message"]!!.jsonPrimitive.content)
        }
    }

    // ------------------------------------------------------------------ 摘要包装器

    @Test
    fun `HashingRequestWrapper 批量读单字节读与未消费三态摘要`() {
        val payload = """{"a":1,"b":2}""".toByteArray()
        // 批量读（read(b, off, len)）
        run {
            val request = MockHttpServletRequest("POST", "/x")
            request.setContent(payload)
            val wrapper = HashingRequestWrapper(request)
            val stream = wrapper.inputStream
            val read = ByteArrayOutputStream()
            val buffer = ByteArray(4)
            while (true) {
                val n = stream.read(buffer, 0, buffer.size)
                if (n < 0) break
                read.write(buffer, 0, n)
            }
            assertTrue(read.toByteArray().contentEquals(payload))
            assertEquals(CryptoBox.sha256Hex(payload), wrapper.bodyDigest())
            // 重复取摘要不推进不重置
            assertEquals(wrapper.bodyDigest(), wrapper.bodyDigest())
        }
        // 单字节读（read()）
        run {
            val request = MockHttpServletRequest("POST", "/x")
            request.setContent(payload)
            val wrapper = HashingRequestWrapper(request)
            val stream = wrapper.inputStream
            val read = ByteArrayOutputStream()
            while (true) {
                val b = stream.read()
                if (b < 0) break
                read.write(b)
            }
            assertTrue(read.toByteArray().contentEquals(payload))
            assertEquals(CryptoBox.sha256Hex(payload), wrapper.bodyDigest())
            assertTrue(stream.isFinished)
        }
        // body 未被消费 = 空 body 摘要（与 EMPTY_BODY_DIGEST 同值）
        run {
            val request = MockHttpServletRequest("POST", "/x")
            val wrapper = HashingRequestWrapper(request)
            assertEquals(HashingRequestWrapper.EMPTY_BODY_DIGEST, wrapper.bodyDigest())
            assertEquals(CryptoBox.sha256Hex(ByteArray(0)), HashingRequestWrapper.EMPTY_BODY_DIGEST)
        }
    }

    // ------------------------------------------------------------------ 过滤器防御臂

    @Test
    fun `验签抛出型拒绝走同款信封直写`() {
        val verifier = Mockito.mock(OpenCredentialVerifier::class.java)
        `when`(verifier.verify(anyArg(), anyArg())).thenThrow(KortexException(IntakeErrorCodes.AK_KEY_INVALID, "防御路径"))
        val filter = OpenApiAuthFilter(verifier, maxBodyBytes = 1024)
        val request = MockHttpServletRequest("POST", "/api/open/form-data")
        request.setContent("""{}""".toByteArray())
        val response = MockHttpServletResponse()
        var chained = false
        filter.doFilter(request, response) { _, _ -> chained = true }
        assertFalse(chained)
        assertEquals(401, response.status)
        assertEquals(
            40141,
            Json
                .parseToJsonElement(response.contentAsString)
                .jsonObject["code"]!!
                .jsonPrimitive.content
                .toInt(),
        )
    }

    @Test
    fun `验签通过后下游可单字节回放缓存体`() {
        val verifier = Mockito.mock(OpenCredentialVerifier::class.java)
        `when`(verifier.verify(anyArg(), anyArg())).thenReturn(
            Verification.Ok(VerifiedCredential(appKey = "ak-x", systemKey = "sys-x", displayName = "名", channel = "API")),
        )
        val filter = OpenApiAuthFilter(verifier, maxBodyBytes = 1024)
        val payload = """{"n":1}""".toByteArray()
        val request = MockHttpServletRequest("POST", "/api/open/form-data")
        request.setContent(payload)
        val response = MockHttpServletResponse()
        var attributeCredential: Any? = null
        var consumed: ByteArray = ByteArray(0)
        filter.doFilter(
            request,
            response,
            singleByteChain { chainedRequest ->
                attributeCredential = chainedRequest.getAttribute(OpenApiAuthFilter.CREDENTIAL_ATTRIBUTE)
                // Content-Length 已按缓存体重写（谎报头纠偏）
                assertEquals(payload.size.toLong(), chainedRequest.contentLengthLong)
                val out = ByteArrayOutputStream()
                val replayStream = chainedRequest.inputStream
                while (true) {
                    val b = replayStream.read()
                    if (b < 0) break
                    out.write(b)
                }
                // 读尽后：isFinished 翻真 + 再读恒 -1 + isReady
                assertTrue(replayStream.isFinished)
                assertTrue(replayStream.isReady)
                assertEquals(-1, replayStream.read())
                assertThrows<UnsupportedOperationException> { replayStream.setReadListener(null) }
                consumed = out.toByteArray()
            },
        )
        assertTrue(consumed.contentEquals(payload))
        assertEquals("sys-x", (attributeCredential as VerifiedCredential).systemKey)
    }

    @Test
    fun `验签器单头 blank 各自 40140 与缺省 Clock 构造`() {
        // 缺省 Clock 构造臂（默认参数合成构造）——依赖全 mock（blank 路径不触 DB）
        val repo = Mockito.mock(IntakeCredentialRepository::class.java)
        val txManager = Mockito.mock(org.springframework.transaction.PlatformTransactionManager::class.java)
        val verifier = OpenCredentialVerifier(repo, cryptoBox(), OpenApiAuthSettings(), txManager)
        val request = OpenAuthRequest(method = "POST", pathAndQuery = "/p", body = ByteArray(0))
        // appKey 空 / timestamp 空 / signature 空——三支路各自 40140
        assertEquals(
            40140,
            (verifier.verify(OpenAuthHeaders("", "1", "s"), request) as Verification.Rejected).error.errorCode.code,
        )
        assertEquals(
            40140,
            (verifier.verify(OpenAuthHeaders("ak-x", "", "s"), request) as Verification.Rejected).error.errorCode.code,
        )
        assertEquals(
            40140,
            (verifier.verify(OpenAuthHeaders("ak-x", "1", ""), request) as Verification.Rejected).error.errorCode.code,
        )
    }

    @Test
    fun `摘要流就绪与异步读支路`() {
        val request = MockHttpServletRequest("POST", "/x")
        request.setContent("""{"z":9}""".toByteArray())
        val wrapper = HashingRequestWrapper(request)
        val stream = wrapper.inputStream
        assertTrue(stream.isReady)
        // 读尽后：isFinished 翻真 + 再读恒 -1（不越界不推进）
        while (stream.read() >= 0) { /* 单字节读尽 */ }
        assertTrue(stream.isFinished)
        assertEquals(-1, stream.read())
        // 异步读不支持（setReadListener 恒拒）
        assertThrows<UnsupportedOperationException> { stream.setReadListener(null) }
    }

    private fun cryptoBox(): CryptoBox = CryptoBox("pure-test-key-0123456789")

    /** Mockito 匹配器 Kotlin 空安全适配（无界 T 免 Intrinsics 非空断言） */
    private fun <T> anyArg(): T = Mockito.any()

    /** 单字节回放链（FilterChain SAM——lambda 直收 downstream request） */
    private fun singleByteChain(block: (HttpServletRequest) -> Unit): FilterChain =
        FilterChain { servletRequest, _ -> block(servletRequest as HttpServletRequest) }
}
