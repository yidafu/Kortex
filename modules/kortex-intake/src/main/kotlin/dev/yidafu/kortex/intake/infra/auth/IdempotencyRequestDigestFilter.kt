package dev.yidafu.kortex.intake.infra.auth

import dev.yidafu.kortex.common.crypto.CryptoBox
import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import java.security.MessageDigest
import org.springframework.web.filter.OncePerRequestFilter

/**
 * 幂等请求体摘要过滤器（核心设计 §2-4-2 摘要两层——HTTP 面；承原仓同名 + HashingRequestWrapper
 * 语义）：挂 /api 前缀全域 order=0，**携 Idempotency-Key 才包装** [HashingRequestWrapper]
 * （body 流式 sha256——逐字节喂哈希，摘要相等蕴含整个 body 相等；内存有界不缓存 body），
 * 无键请求零包装零开销直通。链序位于 OpenApiAuthFilter（order=-10）之后——未鉴权请求零缓存工作。
 * MVC 参数解析读 body 时摘要即定稿，幂等切面（参数解析之后）取值。
 */
class IdempotencyRequestDigestFilter : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val idemKey = request.getHeader(HEADER_KEY)?.trim().orEmpty()
        if (idemKey.isEmpty()) {
            filterChain.doFilter(request, response)
            return
        }
        filterChain.doFilter(HashingRequestWrapper(request), response)
    }

    companion object {
        const val HEADER_KEY = "Idempotency-Key"
    }
}

/**
 * 幂等请求体摘要包装（全 body 流式 SHA-256——对任意大小 body 精确；不缓存 body 内存有界）：
 * 请求体经参数解析消费时逐字节喂入摘要，[bodyDigest] 在幂等切面（MVC 参数解析之后）执行时
 * 即已定稿；可重复调用（不推进/不重置摘要）。body 未被消费 = 空 body 摘要。
 */
class HashingRequestWrapper(
    request: HttpServletRequest,
) : HttpServletRequestWrapper(request) {
    private val digest: MessageDigest = MessageDigest.getInstance(SHA_256)

    private val stream: DigestingServletInputStream by lazy {
        DigestingServletInputStream(request.inputStream, digest)
    }

    override fun getInputStream(): ServletInputStream = stream

    /** 已消费 body 的流式 SHA-256（小写 hex）；可重复调用（克隆摘要不推进） */
    fun bodyDigest(): String = hexOf((digest.clone() as MessageDigest).digest())

    private class DigestingServletInputStream(
        private val delegate: ServletInputStream,
        private val digest: MessageDigest,
    ) : ServletInputStream() {
        private var finished = false

        override fun read(): Int {
            val byte = delegate.read()
            if (byte >= 0) {
                digest.update(byte.toByte())
            } else {
                finished = true
            }
            return byte
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            val count = delegate.read(b, off, len)
            if (count > 0) {
                digest.update(b, off, count)
            } else if (count < 0) {
                finished = true
            }
            return count
        }

        override fun isFinished(): Boolean = finished || delegate.isFinished

        override fun isReady(): Boolean = delegate.isReady

        override fun setReadListener(readListener: ReadListener?): Unit = throw UnsupportedOperationException("幂等请求体摘要包装不支持异步读取")
    }

    companion object {
        private const val SHA_256 = "SHA-256"

        /** 空 body 摘要（无键直通请求不包装；包装器缺席回退取此值，与未消费 body 的包装结果同值） */
        val EMPTY_BODY_DIGEST: String = CryptoBox.sha256Hex(ByteArray(0))

        private fun hexOf(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }
}
