package dev.yidafu.kortex.intake.infra.auth

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.intake.api.IntakeErrorCodes
import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import java.io.ByteArrayOutputStream
import org.slf4j.LoggerFactory
import org.springframework.web.filter.OncePerRequestFilter

/**
 * 开放接口 AK 鉴权过滤器（核心设计 §2-2-1/§2-15①；承原仓 OpenApiAuthFilter 全语义）：
 * 经 FilterRegistrationBean 仅挂 /api/open/ 与 /api/intake/push 两 urlPattern（收口，
 * 内部透传链零感知），链序 order=-10 先于幂等摘要过滤器 order=0——未鉴权请求零缓存工作。
 *
 * 读体双闸（验签**前**执行——未认证大请求内存耗尽向量）：① Content-Length 头预检，声明超限
 * 不读体直接拒；② chunked（无 Content-Length / 谎报头）按 8KB 缓冲累计字节截断，触限即断；
 * 超限恒 41302 直写 ErrorEnvelope（过滤器先于 DispatcherServlet，异常机制覆盖不到）。
 * 验签链未预期异常（如密文损坏）兜底 50001 信封直写，不穿透容器裸 500。
 *
 * 通过后：CachedBodyRequestWrapper 回放请求体（幂等摘要 / 参数解析二次消费）+ ActorContext
 * 合成 sys:* 主体快照（source_system = system_key、显示名 = display_name——R5 机器主体，
 * 开放/推送面不要求 X-Actor-Id）+ 凭证快照经 request attribute 透传下游（I3/I4 消费）。
 * 管理端点 /api/intake/credentials/ 族不挂本过滤器（走角色守卫 §7-6）。
 */
class OpenApiAuthFilter(
    private val verifier: OpenCredentialVerifier,
    private val maxBodyBytes: Long,
) : OncePerRequestFilter() {
    // 卫语句早退链（超限拒/兜底拒/验签拒三类独立拒绝路径），折叠为辅助函数只会把拒绝分型打碎
    @Suppress("ReturnCount")
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val body = readBodyWithinLimit(request)
        if (body == null) {
            ServletErrorEnvelopeWriter.write(response, KortexException(IntakeErrorCodes.AK_PAYLOAD_TOO_LARGE, "请求体超过大小上限"))
            return
        }
        val verification: Verification =
            try {
                verifier.verify(
                    headers =
                        OpenAuthHeaders(
                            appKey = request.getHeader(OpenApiSignature.HEADER_ACCESS_KEY),
                            timestampRaw = request.getHeader(OpenApiSignature.HEADER_TIMESTAMP),
                            signature = request.getHeader(OpenApiSignature.HEADER_SIGNATURE),
                        ),
                    request =
                        OpenAuthRequest(
                            method = request.method.uppercase(),
                            pathAndQuery = OpenApiSignature.pathAndQuery(request),
                            body = body,
                        ),
                )
            } catch (ex: KortexException) {
                Verification.Rejected(ex) // 验签契约 = 返回拒绝；抛出型（防御）走同款信封
            } catch (ex: Exception) {
                log.error("AK 验签链未预期异常 uri={}", request.requestURI, ex)
                ServletErrorEnvelopeWriter.write(
                    response,
                    KortexException(ErrorCodes.INTERNAL_ERROR, "平台内部错误"),
                )
                return
            }
        val credential =
            when (verification) {
                is Verification.Rejected -> {
                    ServletErrorEnvelopeWriter.write(response, verification.error)
                    return
                }

                is Verification.Ok -> {
                    verification.credential
                }
            }
        // sys:* 主体合成（R5：机器通道无人可指——X-Actor-Id 不要求；本过滤器晚于 ActorContextFilter
        // 织入（order -10 > HIGHEST+100），装配即覆盖任何透传头语义）
        try {
            ActorContext.set(ActorSnapshot(username = SYS_ACTOR_PREFIX + credential.systemKey, name = credential.displayName))
            request.setAttribute(CREDENTIAL_ATTRIBUTE, credential)
            filterChain.doFilter(CachedBodyRequestWrapper(request, body), response)
        } finally {
            ActorContext.clear()
        }
    }

    /**
     * 读体双闸（见类 KDoc）：Content-Length 头预检 + 累计字节截断。返回 null = 超限（413 直拒）。
     * Content-Length 缺省（chunked）时 contentLengthLong = -1 不触发预检，落入累计截断。
     */
    private fun readBodyWithinLimit(request: HttpServletRequest): ByteArray? {
        if (request.contentLengthLong > maxBodyBytes) return null
        val output = ByteArrayOutputStream(BUFFER_SIZE)
        val buffer = ByteArray(BUFFER_SIZE)
        val input = request.inputStream
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (output.size() + n > maxBodyBytes) return null
            output.write(buffer, 0, n)
        }
        return output.toByteArray()
    }

    /** 请求体缓存包装：过滤器内已全量读体，包装器向下游回放同字节流（幂等摘要/参数解析二次消费） */
    private class CachedBodyRequestWrapper(
        request: HttpServletRequest,
        private val cachedBody: ByteArray,
    ) : HttpServletRequestWrapper(request) {
        override fun getInputStream(): ServletInputStream =
            object : ServletInputStream() {
                private var index = 0

                override fun isFinished(): Boolean = index >= cachedBody.size

                override fun isReady(): Boolean = true

                override fun setReadListener(listener: ReadListener?) = throw UnsupportedOperationException()

                override fun read(): Int = if (index < cachedBody.size) cachedBody[index++].toInt() and 0xFF else -1
            }

        override fun getContentLengthLong(): Long = cachedBody.size.toLong()

        override fun getContentLength(): Int = cachedBody.size
    }

    companion object {
        private val log = LoggerFactory.getLogger(OpenApiAuthFilter::class.java)

        /** 累计读体缓冲（8KB；截断判定按累计字节，缓冲大小只影响吞吐不影响上限语义） */
        private const val BUFFER_SIZE = 8192

        /** 机器主体前缀（R5 sys:*——人员键空间保留字） */
        const val SYS_ACTOR_PREFIX = "sys:"

        /** 凭证快照透传 request attribute 键（I3/I4 下游消费：盖戳四元组供料源） */
        const val CREDENTIAL_ATTRIBUTE = "kortex.intake.credential"
    }
}
