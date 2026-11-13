package dev.yidafu.kortex.intake.infra.auth

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.intake.api.IntakeErrorCodes
import dev.yidafu.kortex.intake.domain.repository.IntakeCredentialRepository
import dev.yidafu.kortex.intake.domain.table.CredentialStatus
import java.security.MessageDigest
import java.time.Clock
import kotlin.math.abs
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/** 验签三头收口（判定序①入参） */
data class OpenAuthHeaders(
    val appKey: String?,
    val timestampRaw: String?,
    val signature: String?,
)

/** 验签请求线收口（判定序⑥入参：method 大写、pathAndQuery 原样、body 已双闸全量读） */
data class OpenAuthRequest(
    val method: String,
    val pathAndQuery: String,
    val body: ByteArray,
)

/** 验签通过面（凭证快照——过滤器合成 sys:* 主体与 request attribute 透传的料） */
data class VerifiedCredential(
    val appKey: String,
    val systemKey: String,
    val displayName: String,
    val channel: String,
)

/** 验签结果：Ok = 通过（携凭证快照）；Rejected = 拒绝（携 4014x 错误码信封直写料） */
sealed interface Verification {
    data class Ok(
        val credential: VerifiedCredential,
    ) : Verification

    data class Rejected(
        val error: KortexException,
    ) : Verification
}

/** AK 验签配置（§2-9 配置键：漂移窗缺省 300s——注入 Clock 单源，测试钉固定钟） */
data class OpenApiAuthSettings(
    val signatureDriftSeconds: Long = 300,
    val maxBodyBytes: Long = 2 * 1024 * 1024,
)

/**
 * AK 验签器（核心设计 §2-2-1 判定序①-⑥——承原仓 OpenCredentialVerifier 全语义）：
 * 三头齐备 → 时间戳数值化 → 漂移窗双侧对称 → app_key 直查 DB 凭证 → status = ACTIVE
 * （三态同码 40141 不区分——不给探测面喂信息）→ secret AES-GCM 解密重签 → 常数时间比对。
 *
 * 验签查询直查 DB 不走缓存（凭证表量级小、正确性优先——吊销/停用即时生效）；查询经
 * [TransactionTemplate] 收口事务上下文（servlet 过滤器链无 Spring 事务边界）。
 */
@Service
class OpenCredentialVerifier(
    private val repository: IntakeCredentialRepository,
    private val cryptoBox: CryptoBox,
    private val settings: OpenApiAuthSettings,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val tx = TransactionTemplate(transactionManager)

    /**
     * @return [Verification.Ok] = 验签通过（携凭证快照）；[Verification.Rejected] = 失败
     * （携带 4014x 错误码，过滤器据此信封直写）。
     * ReturnCount 豁免（承原仓批13 裁定）：验签链每条 return 对应一类独立拒绝码——折叠为辅助
     * 函数只会把错误码分型打碎成间接层。
     */
    @Suppress("ReturnCount")
    fun verify(
        headers: OpenAuthHeaders,
        request: OpenAuthRequest,
    ): Verification {
        // ① 三头齐备（任一缺或 blank）
        if (headers.appKey.isNullOrBlank() || headers.timestampRaw.isNullOrBlank() || headers.signature.isNullOrBlank()) {
            return Verification.Rejected(KortexException(IntakeErrorCodes.AK_HEADER_MISSING, "AK 鉴权头缺失"))
        }
        // ② 时间戳数值化（非数值归超窗同码）
        val timestamp =
            headers.timestampRaw.toLongOrNull()
                ?: return Verification.Rejected(KortexException(IntakeErrorCodes.AK_TIMESTAMP_DRIFT, "AK 时间戳非法"))
        // ③ 漂移窗双侧对称（|now − ts| ≤ drift，时钟前偏同判）
        if (abs(clock.millis() - timestamp) > settings.signatureDriftSeconds * 1000) {
            return Verification.Rejected(KortexException(IntakeErrorCodes.AK_TIMESTAMP_DRIFT, "AK 时间戳超出防重放漂移窗"))
        }
        // ④ app_key 直查 DB（不走缓存——吊销/停用即时生效）
        val row =
            tx.execute { repository.findByAppKey(headers.appKey) }
                ?: return Verification.Rejected(keyInvalid())
        // ⑤ 三态同码（不存在/DISABLED/REVOKED 不区分）
        if (row.status != CredentialStatus.ACTIVE) return Verification.Rejected(keyInvalid())
        // ⑥ 解密 secret 重签 → 常数时间比对（防时序侧信道；不归一大小写——客户端大写 = 40142）
        val secret = cryptoBox.decrypt(row.secretEnc)
        val expected =
            OpenApiSignature.sign(secret, request.method, request.pathAndQuery, request.body, headers.timestampRaw)
        return if (MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), headers.signature.toByteArray(Charsets.UTF_8))) {
            Verification.Ok(
                VerifiedCredential(
                    appKey = row.appKey,
                    systemKey = row.systemKey,
                    displayName = row.displayName,
                    channel = row.channel,
                ),
            )
        } else {
            Verification.Rejected(KortexException(IntakeErrorCodes.AK_SIGNATURE_INVALID, "AK 签名不匹配"))
        }
    }

    /** 三态同码（不存在/DISABLED/REVOKED 不区分）——不给探测面喂信息 */
    private fun keyInvalid(): KortexException = KortexException(IntakeErrorCodes.AK_KEY_INVALID, "AK 无效或已失效")
}
