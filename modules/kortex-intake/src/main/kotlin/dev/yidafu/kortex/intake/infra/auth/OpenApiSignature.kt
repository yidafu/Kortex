package dev.yidafu.kortex.intake.infra.auth

import dev.yidafu.kortex.common.crypto.CryptoBox
import jakarta.servlet.http.HttpServletRequest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * AK 请求签名算法（承原仓 OpenApiSignature 全语义——纯函数收口，这段口径就是外部
 * 客户端的接入契约，改动即破坏已接入方）：
 * ```
 * stringToSign = METHOD + "\n" + pathAndQuery + "\n" + sha256hex(body) + "\n" + timestamp
 * signature    = hex_lower( HMAC-SHA256( app_secret明文, stringToSign ) )
 * ```
 *
 * pathAndQuery = requestURI 原样 + 有查询串追加 `?` + **raw query 原文**（不重排、不重编码——
 * 查询参数顺序敏感，客户端与服务端须逐字节一致）；无 body（GET 等）按空字节数组摘要；
 * HMAC 输出小写 hex（服务端不归一大小写——客户端大写 = 40142 严格比对）。
 */
object OpenApiSignature {
    const val HEADER_ACCESS_KEY = "X-Kortex-Access-Key"
    const val HEADER_TIMESTAMP = "X-Kortex-Timestamp"
    const val HEADER_SIGNATURE = "X-Kortex-Signature"

    fun pathAndQuery(request: HttpServletRequest): String {
        val query = request.queryString
        return if (query.isNullOrEmpty()) request.requestURI else "${request.requestURI}?$query"
    }

    fun stringToSign(
        method: String,
        pathAndQuery: String,
        bodySha256Hex: String,
        timestamp: String,
    ): String = "$method\n$pathAndQuery\n$bodySha256Hex\n$timestamp"

    fun sign(
        secret: String,
        method: String,
        pathAndQuery: String,
        body: ByteArray,
        timestamp: String,
    ): String = sign(secret, stringToSign(method, pathAndQuery, CryptoBox.sha256Hex(body), timestamp))

    /** HMAC-SHA256 小写 hex（逐字节无符号双字符——Byte 转十六进制的符号坑） */
    fun sign(
        secret: String,
        stringToSign: String,
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(stringToSign.toByteArray(Charsets.UTF_8)).joinToString("") {
            (it.toInt() and 0xFF).toString(16).padStart(2, '0')
        }
    }
}
