package dev.yidafu.kortex.common.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 平台统一 AES-GCM 加密组件（原仓 platform.crypto.CryptoBox 同语义，随接入集成域 I1 落码承载
 * kortex-common——横切密文面；密钥经环境注入 `kortex.crypto.key`（禁止明文配置与入库），空值与
 * 仓库公开占位串（[PLACEHOLDER]）构造即拒（fail-fast——以已知密钥加密的密文等于明文）。
 * 本地开发经 KORTEX_CRYPTO_KEY 环境变量注入本机随机密钥。
 *
 * 密文统一带版本化前缀 `enc:v1:<base64(iv||ciphertext)>`（列内自描述，双密钥读轮换预留；当前
 * 单密钥 v1）。覆盖范围：接入凭证 secret（kx_intake_credential.secret_enc）、拉取源静态头凭证
 * （pull_config.header_value）等各域密文列；明文仅解密调用瞬间存在，不写日志、不进审计明文。
 *
 * [encrypt] 对已带 `enc:v1:` 前缀的入参原样透传（防重复加密——配置回写/轮换复用同一密文时
 * 不做二次包裹）；[decrypt] fail-closed：非 `enc:` 形态一律拒绝。
 */
class CryptoBox(
    keyMaterial: String,
) {
    init {
        require(keyMaterial.isNotBlank()) { "kortex.crypto.key 未注入：环境密钥缺失拒绝启动（S5）" }
        require(keyMaterial != PLACEHOLDER) { "kortex.crypto.key 为仓库公开占位串，拒绝以已知密钥启动（S5）" }
    }

    private val rawKeyBytes: ByteArray =
        MessageDigest.getInstance("SHA-256").digest(keyMaterial.toByteArray(Charsets.UTF_8))

    private val aesKey = SecretKeySpec(rawKeyBytes, "AES")

    private val secureRandom = SecureRandom()

    /** 加密为 `enc:v1:<base64(iv||ciphertext)>`；已带前缀原样透传（防重复加密） */
    fun encrypt(plainText: String): String {
        if (plainText.startsWith(PREFIX_V1)) return plainText
        val iv = ByteArray(IV_LENGTH).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val encoded = Base64.getEncoder().encodeToString(iv + ciphertext)
        return "$PREFIX_V1$encoded"
    }

    /**
     * 解密：仅接受带版本化前缀的密文形态——非 `enc:` 形态一律拒绝（fail-closed）。
     */
    fun decrypt(stored: String): String {
        val payload =
            when {
                stored.startsWith(PREFIX_V1) -> stored.removePrefix(PREFIX_V1)
                stored.startsWith("enc:") -> error("未知密文版本：${stored.takeWhile { it != ':' }}")
                else -> error("非密文形态：缺 enc:v1: 前缀——拒绝解密")
            }
        return decryptV1(payload) ?: error("密文解密失败：数据损坏或密钥不匹配")
    }

    private fun decryptV1(payload: String): String? =
        try {
            val decoded = Base64.getDecoder().decode(payload)
            require(decoded.size > IV_LENGTH)
            val iv = decoded.copyOfRange(0, IV_LENGTH)
            val ciphertext = decoded.copyOfRange(IV_LENGTH, decoded.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
        private const val IV_LENGTH = 12

        /** 密文版本前缀（v1——列内自描述） */
        const val PREFIX_V1 = "enc:v1:"

        /** 仓库公开占位串（公开值永不可作密钥，命中即构造失败） */
        const val PLACEHOLDER = "dev-only-placeholder-key-change-me"

        /** sha256 小写 hex（无符号字节掩码——负字节 toString(16)/%02x 双坑收口，AGENTS 环境坑） */
        fun sha256Hex(data: ByteArray): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(data)
                .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

        /** 文本态便捷重载（2026-12-06 重复代码收敛：此前 DocumentSubmitService/WorkOrderCommandService 各持一份私有 MessageDigest 样板） */
        fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))
    }
}
