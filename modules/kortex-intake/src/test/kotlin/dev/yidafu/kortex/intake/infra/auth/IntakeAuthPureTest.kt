package dev.yidafu.kortex.intake.infra.auth

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.intake.api.IntakeErrorCodes
import dev.yidafu.kortex.intake.domain.repository.IntakeCredentialRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.transaction.PlatformTransactionManager

/*
 * 验签链纯函数/过滤器分支单测（kover 补强——HTTP 面不可达臂）：
 * OpenApiSignature 双 overload + pathAndQuery 逐字节口径；ServletErrorEnvelopeWriter data 承载两态；
 * HashingRequestWrapper 单字节/批量/未消费/重复取摘要四态；OpenApiAuthFilter 验签抛出型拒绝 +
 * 通过链单字节回放（CachedBody 包装器分支）。
 */
class IntakeAuthPureTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("stringToSign 拼装与双 overload 签名一致") {
            val body = """{"k":"v"}""".toByteArray()
            val digest = CryptoBox.sha256Hex(body)
            val stringToSign = OpenApiSignature.stringToSign("POST", "/api/open/form-data", digest, "1700000000000")
            stringToSign shouldBe "POST\n/api/open/form-data\n$digest\n1700000000000"
            // 双 overload 同参同签（内部经同条 stringToSign 收口）
            val viaBody = OpenApiSignature.sign("secret", "POST", "/api/open/form-data", body, "1700000000000")
            val viaString = OpenApiSignature.sign("secret", stringToSign)
            viaString shouldBe viaBody
            // 小写 hex 64 字符
            viaBody.length shouldBe 64
            viaBody.all { it in '0'..'9' || it in 'a'..'f' }.shouldBeTrue()
        }

        test("pathAndQuery 原样拼 query 不重排不重编码") {
            val noQuery = MockHttpServletRequest("GET", "/api/open/work-orders")
            OpenApiSignature.pathAndQuery(noQuery) shouldBe "/api/open/work-orders"
            val withQuery = MockHttpServletRequest("GET", "/api/open/work-orders")
            withQuery.queryString = "b=2&a=%20x&c=1"
            OpenApiSignature.pathAndQuery(withQuery) shouldBe "/api/open/work-orders?b=2&a=%20x&c=1"
        }

        test("信封直写 data 承载两态与线格式") {
            // 无字段明细：data 缺席（issues null → explicitNulls 不落）
            run {
                val response = MockHttpServletResponse()
                ServletErrorEnvelopeWriter.write(response, KortexException(IntakeErrorCodes.AK_HEADER_MISSING, "缺头"))
                response.status shouldBe 401
                val envelope = Json.parseToJsonElement(response.contentAsString).jsonObject
                envelope["code"]!!.jsonPrimitive.content.toInt() shouldBe 40140
                envelope.keys shouldBe setOf("code", "message", "messageKey")
            }
            // 带字段明细：data 承载 FieldIssue 数组（与 GlobalExceptionHandler 42201 面同构）
            run {
                val response = MockHttpServletResponse()
                ServletErrorEnvelopeWriter.write(
                    response,
                    KortexException(ErrorCodes.VALIDATION_FAILED, "校验失败", listOf(FieldIssue("channel", "机器四值"))),
                )
                response.status shouldBe 422
                val envelope = Json.parseToJsonElement(response.contentAsString).jsonObject
                val issues = envelope["data"]!!.jsonArray
                issues[0].jsonObject["field"]!!.jsonPrimitive.content shouldBe "channel"
                issues[0].jsonObject["message"]!!.jsonPrimitive.content shouldBe "机器四值"
            }
        }

        test("HashingRequestWrapper 批量读单字节读与未消费三态摘要") {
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
                withClue("批量读须逐字节还原请求体") { read.toByteArray().contentEquals(payload).shouldBeTrue() }
                wrapper.bodyDigest() shouldBe CryptoBox.sha256Hex(payload)
                // 重复取摘要不推进不重置
                wrapper.bodyDigest() shouldBe wrapper.bodyDigest()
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
                withClue("单字节读须逐字节还原请求体") { read.toByteArray().contentEquals(payload).shouldBeTrue() }
                wrapper.bodyDigest() shouldBe CryptoBox.sha256Hex(payload)
                stream.isFinished.shouldBeTrue()
            }
            // body 未被消费 = 空 body 摘要（与 EMPTY_BODY_DIGEST 同值）
            run {
                val request = MockHttpServletRequest("POST", "/x")
                val wrapper = HashingRequestWrapper(request)
                wrapper.bodyDigest() shouldBe HashingRequestWrapper.EMPTY_BODY_DIGEST
                HashingRequestWrapper.EMPTY_BODY_DIGEST shouldBe CryptoBox.sha256Hex(ByteArray(0))
            }
        }

        test("验签抛出型拒绝走同款信封直写") {
            val verifier = Mockito.mock(OpenCredentialVerifier::class.java)
            `when`(verifier.verify(anyArg(), anyArg())).thenThrow(KortexException(IntakeErrorCodes.AK_KEY_INVALID, "防御路径"))
            val filter = OpenApiAuthFilter(verifier, maxBodyBytes = 1024)
            val request = MockHttpServletRequest("POST", "/api/open/form-data")
            request.setContent("""{}""".toByteArray())
            val response = MockHttpServletResponse()
            var chained = false
            filter.doFilter(request, response) { _, _ -> chained = true }
            chained.shouldBeFalse()
            response.status shouldBe 401
            Json
                .parseToJsonElement(response.contentAsString)
                .jsonObject["code"]!!
                .jsonPrimitive
                .content
                .toInt() shouldBe 40141
        }

        test("验签通过后下游可单字节回放缓存体") {
            val verifier = Mockito.mock(OpenCredentialVerifier::class.java)
            `when`(verifier.verify(anyArg(), anyArg()))
                .thenReturn(
                    Verification.Ok(
                        VerifiedCredential(appKey = "ak-x", systemKey = "sys-x", displayName = "名", channel = "API"),
                    ),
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
                    chainedRequest.contentLengthLong shouldBe payload.size.toLong()
                    val out = ByteArrayOutputStream()
                    val replayStream = chainedRequest.inputStream
                    while (true) {
                        val b = replayStream.read()
                        if (b < 0) break
                        out.write(b)
                    }
                    // 读尽后：isFinished 翻真 + 再读恒 -1 + isReady
                    replayStream.isFinished.shouldBeTrue()
                    replayStream.isReady.shouldBeTrue()
                    replayStream.read() shouldBe -1
                    // 异步读不支持臂：生产抛点为裸 throw UnsupportedOperationException()（OpenApiAuthFilter.kt:128
                    // ——CachedBody 回放流的 setReadListener 覆写），无文案无错误码面 → 类型即语义，不钉 message
                    shouldThrow<UnsupportedOperationException> { replayStream.setReadListener(null) }
                    consumed = out.toByteArray()
                },
            )
            withClue("回放链读到的须是原请求体") { consumed.contentEquals(payload).shouldBeTrue() }
            attributeCredential.shouldBeInstanceOf<VerifiedCredential>().systemKey shouldBe "sys-x"
        }

        test("验签器单头 blank 各自 40140 与缺省 Clock 构造") {
            // 缺省 Clock 构造臂（默认参数合成构造）——依赖全 mock（blank 路径不触 DB）
            val repo = Mockito.mock(IntakeCredentialRepository::class.java)
            val txManager = Mockito.mock(PlatformTransactionManager::class.java)
            val verifier = OpenCredentialVerifier(repo, cryptoBox(), OpenApiAuthSettings(), txManager)
            val request = OpenAuthRequest(method = "POST", pathAndQuery = "/p", body = ByteArray(0))
            // appKey 空 / timestamp 空 / signature 空——三支路各自 40140
            verifier
                .verify(OpenAuthHeaders("", "1", "s"), request)
                .shouldBeInstanceOf<Verification.Rejected>()
                .error
                .errorCode
                .code shouldBe 40140
            verifier
                .verify(OpenAuthHeaders("ak-x", "", "s"), request)
                .shouldBeInstanceOf<Verification.Rejected>()
                .error
                .errorCode
                .code shouldBe 40140
            verifier
                .verify(OpenAuthHeaders("ak-x", "1", ""), request)
                .shouldBeInstanceOf<Verification.Rejected>()
                .error
                .errorCode
                .code shouldBe 40140
        }

        test("摘要流就绪与异步读支路") {
            val request = MockHttpServletRequest("POST", "/x")
            request.setContent("""{"z":9}""".toByteArray())
            val wrapper = HashingRequestWrapper(request)
            val stream = wrapper.inputStream
            stream.isReady.shouldBeTrue()
            // 读尽后：isFinished 翻真 + 再读恒 -1（不越界不推进）
            while (stream.read() >= 0) { /* 单字节读尽 */ }
            stream.isFinished.shouldBeTrue()
            stream.read() shouldBe -1
            // 异步读不支持（setReadListener 恒拒）——文案逐字抄生产抛点 IdempotencyRequestDigestFilter.kt:92
            val uoe = shouldThrow<UnsupportedOperationException> { stream.setReadListener(null) }
            withClue("实际：${uoe.message}") { uoe.message shouldBe "幂等请求体摘要包装不支持异步读取" }
        }
    })

// ---------- 辅助（文件级私有 = 原类成员的等价搬移，不依赖 spec 作用域） ----------

private fun cryptoBox(): CryptoBox = CryptoBox("pure-test-key-0123456789")

/** Mockito 匹配器 Kotlin 空安全适配（无界 T 免 Intrinsics 非空断言） */
private fun <T> anyArg(): T = Mockito.any()

/** 单字节回放链（FilterChain SAM——lambda 直收 downstream request） */
private fun singleByteChain(block: (HttpServletRequest) -> Unit): FilterChain =
    FilterChain { servletRequest, _ -> block(servletRequest as HttpServletRequest) }
