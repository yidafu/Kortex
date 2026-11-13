package dev.yidafu.kortex.intake.core.credential

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.intake.api.IntakeErrorCodes
import dev.yidafu.kortex.intake.domain.repository.IntakeCredentialRepository
import dev.yidafu.kortex.intake.domain.table.CredentialStatus
import dev.yidafu.kortex.intake.domain.table.CredentialStatus.ACTIVE
import dev.yidafu.kortex.intake.domain.table.CredentialStatus.DISABLED
import dev.yidafu.kortex.intake.domain.table.CredentialStatus.REVOKED
import dev.yidafu.kortex.intake.domain.table.IntakeCredentialRow
import java.security.SecureRandom
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Base64
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 凭证状态机允许的迁移（§2-2-2/§2-14 迁移矩阵；REVOKED 终态零出边） */
private val ALLOWED_TRANSITIONS: Map<CredentialStatus, Set<CredentialStatus>> =
    mapOf(
        ACTIVE to setOf(DISABLED, REVOKED),
        DISABLED to setOf(ACTIVE, REVOKED),
        REVOKED to emptySet(),
    )

/**
 * 接入凭证管理服务（核心设计 §2-3-1 管理面六操作；承原仓 OpenCredentialService 全语义 + R5
 * 新增列校验）：签发 fail-fast（42201——channel ∈ 机器四值 / form_key 必填 / 开窗凭证
 * fingerprint_fields 必填 / POLL_PULL 凭证 pull_config 必填且仅其可携）+ 状态机 CAS（40445/40944）
 * + 轮换旧吊销同名新签发一事务 + secret 明文仅签发/轮换响应一次。
 *
 * secret 落库即 CryptoBox AES-GCM 密文（HMAC 验签须密钥原文，不存单向哈希）；全部管理动作
 * CONFIG 审计留痕（opType = INTAKE_CREDENTIAL_{ISSUE,DISABLE,ENABLE,REVOKE,ROTATE} 五值，
 * 明细记 app_key 与目标状态——secret 明文零出现）。
 */
@Service
class IntakeCredentialService(
    private val repository: IntakeCredentialRepository,
    private val cryptoBox: CryptoBox,
    private val auditRecorder: AuditRecorder,
) {
    private val random = SecureRandom()

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun page(
        page: Int,
        size: Int,
    ): IntakeCredentialRepository.CredentialPage = repository.page(page, size)

    /** 签发：app_key（`ak-` + 20 位安全随机 hex）+ app_secret（32 字节 → Base64url 43 字符）；轮换 = [rotate] 同事务复用 */
    @Transactional(rollbackFor = [Exception::class])
    fun issue(command: IssueCredentialCommand): IssuedCredential {
        validateIssue(command)
        val appKey = "ak-" + randomHex(KEY_RANDOM_BYTES)
        val plainSecret = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(SECRET_BYTES))
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val id =
            repository.insert(
                IntakeCredentialRow(
                    id = 0,
                    appName = command.appName.trim(),
                    appKey = appKey,
                    secretEnc = cryptoBox.encrypt(plainSecret),
                    status = ACTIVE,
                    systemKey = command.systemKey.trim(),
                    displayName = command.displayName.trim(),
                    channel = command.channel,
                    payloadMapping = command.payloadMapping,
                    pullConfig = command.pullConfig,
                    dedupWindowSeconds = command.dedupWindowSeconds,
                    remark = command.remark?.trim()?.takeIf { it.isNotEmpty() },
                    versionNo = 0,
                    createTime = now,
                    updateTime = now,
                ),
                currentActor(),
            )
        val row = repository.findById(id) ?: throw notFound()
        audit(ACTION_ISSUE, row, "status=ACTIVE")
        return IssuedCredential(row, plainSecret)
    }

    @Transactional(rollbackFor = [Exception::class])
    fun disable(id: Long): IntakeCredentialRow {
        val row = requireTransition(id, DISABLED)
        audit(ACTION_DISABLE, row, "status=DISABLED")
        return row
    }

    @Transactional(rollbackFor = [Exception::class])
    fun enable(id: Long): IntakeCredentialRow {
        val row = requireTransition(id, ACTIVE)
        audit(ACTION_ENABLE, row, "status=ACTIVE")
        return row
    }

    /** 吊销：任意非终态 → REVOKED（终态零出边不可恢复） */
    @Transactional(rollbackFor = [Exception::class])
    fun revoke(id: Long): IntakeCredentialRow {
        val row = requireTransition(id, REVOKED)
        audit(ACTION_REVOKE, row, "status=REVOKED")
        return row
    }

    /** 轮换：旧凭证 CAS 吊销 + 同应用名新签发一事务原子；响应带新明文 secret 仅此一次（无双活宽限期） */
    @Transactional(rollbackFor = [Exception::class])
    fun rotate(id: Long): IssuedCredential {
        val old = repository.findById(id) ?: throw notFound()
        if (old.status == REVOKED) throw stateConflict()
        casOrThrow(old, REVOKED, "rotated to ${old.appKey}")
        audit(ACTION_REVOKE, old, "status=REVOKED(rotate)")
        val issued =
            issue(
                IssueCredentialCommand(
                    appName = old.appName,
                    systemKey = old.systemKey,
                    displayName = old.displayName,
                    channel = old.channel,
                    payloadMapping = old.payloadMapping,
                    pullConfig = old.pullConfig,
                    dedupWindowSeconds = old.dedupWindowSeconds,
                    remark = "rotated from ${old.appKey}",
                ),
            )
        audit(ACTION_ROTATE, issued.row, "from=${old.appKey}")
        return issued
    }

    // ------------------------------------------------------------------ 内部

    /** 签发校验 fail-fast（42201 + 字段定位；§2-3-1 签发行四态） */
    private fun validateIssue(command: IssueCredentialCommand) {
        val issues =
            buildList {
                if (command.channel !in MACHINE_CHANNELS) {
                    add(FieldIssue("channel", "channel 必须为机器四值（API/IOT_ALARM/HOTLINE_PUSH/POLL_PULL）——人工通道无凭证形态"))
                }
                if (command.payloadMapping == null) {
                    add(FieldIssue("payloadMapping", "payload_mapping 必填（form_key 为建单目标表单键）"))
                } else if (command.payloadMapping.formKey.isBlank()) {
                    add(FieldIssue("payloadMapping.formKey", "form_key 必填"))
                }
                val windowOpen = command.dedupWindowSeconds != null && command.dedupWindowSeconds != 0
                if (windowOpen && command.payloadMapping?.fingerprintFields.isNullOrEmpty()) {
                    add(FieldIssue("payloadMapping.fingerprintFields", "开窗凭证（dedup_window_seconds ≠ 0）fingerprint_fields 必填"))
                }
                if (command.channel == CHANNEL_POLL_PULL) {
                    val pull = command.pullConfig
                    if (pull == null || pull.endpoint.isBlank() || pull.cron.isBlank()) {
                        add(FieldIssue("pullConfig", "POLL_PULL 凭证 pull_config 必填（endpoint/cron）"))
                    }
                } else if (command.pullConfig != null) {
                    add(FieldIssue("pullConfig", "pull_config 仅 POLL_PULL 凭证可携带"))
                }
                if (command.dedupWindowSeconds != null && command.dedupWindowSeconds < 0) {
                    add(FieldIssue("dedupWindowSeconds", "dedup_window_seconds ≥ 0（null = 平台缺省；0 = 显式关窗）"))
                }
            }
        if (issues.isNotEmpty()) throw KortexException(ErrorCodes.VALIDATION_FAILED, "凭证签发配置校验失败", issues)
    }

    /** 状态迁移守卫：查行 → 迁移矩阵判定 → CAS（0 行同翻 40944）→ 回读新行 */
    private fun requireTransition(
        id: Long,
        toStatus: CredentialStatus,
    ): IntakeCredentialRow {
        val current = repository.findById(id) ?: throw notFound()
        if (toStatus !in ALLOWED_TRANSITIONS.getValue(current.status)) throw stateConflict()
        casOrThrow(current, toStatus, null)
        return repository.findById(id) ?: throw notFound()
    }

    private fun casOrThrow(
        row: IntakeCredentialRow,
        toStatus: CredentialStatus,
        remark: String?,
    ) {
        val affected = repository.casStatus(row, toStatus, currentActor(), remark)
        if (affected == 0) throw stateConflict()
    }

    /** CONFIG 审计留痕（secret 明文零出现——明细仅记 app_key 与状态） */
    private fun audit(
        opType: String,
        row: IntakeCredentialRow,
        after: String,
    ) {
        auditRecorder.record(
            AuditEntry(
                action = opType,
                businessKey = row.appKey,
                actor = currentActor(),
                detail =
                    buildJsonObject {
                        put("appKey", row.appKey)
                        put("after", after)
                    },
            ),
        )
    }

    private fun currentActor(): String = ActorContext.get()?.username ?: SYSTEM_ACTOR

    private fun notFound(): KortexException = KortexException(IntakeErrorCodes.CREDENTIAL_NOT_FOUND, "AK 凭证不存在")

    private fun stateConflict(): KortexException = KortexException(IntakeErrorCodes.CREDENTIAL_STATE_CONFLICT, "AK 凭证状态机不允许该迁移")

    private fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    private fun randomHex(n: Int): String = randomBytes(n).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private companion object {
        /** app_key 随机段 10 字节（20 hex）；app_secret 32 字节（Base64url 43 字符） */
        const val KEY_RANDOM_BYTES = 10
        const val SECRET_BYTES = 32

        /** 非请求线程缺省主体（管理端点调用面按 ActorContext 装配；SYSTEM 承接原仓魔法值档） */
        const val SYSTEM_ACTOR = "SYSTEM"

        const val ACTION_ISSUE = "INTAKE_CREDENTIAL_ISSUE"
        const val ACTION_DISABLE = "INTAKE_CREDENTIAL_DISABLE"
        const val ACTION_ENABLE = "INTAKE_CREDENTIAL_ENABLE"
        const val ACTION_REVOKE = "INTAKE_CREDENTIAL_REVOKE"
        const val ACTION_ROTATE = "INTAKE_CREDENTIAL_ROTATE"
    }
}
