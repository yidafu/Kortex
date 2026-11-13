package dev.yidafu.kortex.intake.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/**
 * kx_intake_credential 接入凭证（核心设计 §2-1-2 列集 = 原仓 kx_open_credential 承接列 +
 * R5 新增列；结构唯一权威 = V9__intake.sql 迁移，本定义仅为运行时映射声明——D21 禁 SchemaUtils）。
 *
 * secret 存 AES-GCM 密文（enc:v1: 前缀）而非单向哈希：HMAC-SHA256 服务端验签须持有密钥原文；
 * system_key 非唯一（一系统多通道 = 多凭证共用 system_key）；channel 单值（一凭证一通道）。
 */
object IntakeCredentialTable : LongIdTable("kx_intake_credential"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val appName = varchar("app_name", 128)

    /** 接入标识（请求头 X-Kortex-Access-Key 消费），`ak-` + 20 位安全随机 hex；索引名承接原仓 */
    val appKey = varchar("app_key", 64)

    /** app_secret 的 CryptoBox AES-GCM 密文（enc:v1: 前缀）；明文仅签发/轮换响应返回一次 */
    val secretEnc = varchar("secret_enc", 256)

    /** ACTIVE / DISABLED / REVOKED（REVOKED 终态零出边）——值域权威 = [CredentialStatus] */
    val status = varchar("status", 16).default(CredentialStatus.ACTIVE.name)

    /** 对接系统业务标识（= R5 source_system 列值权威源；非唯一） */
    val systemKey = varchar("system_key", 64)

    /** 通道显示名（started_by_name 快照源） */
    val displayName = varchar("display_name", 128)

    /** SourceChannel 机器四值单值（一凭证一通道；人工二值签发 42201 拒——无凭证形态） */
    val channel = varchar("channel", 16)

    /** 推/开通道映射配置（§2-1-3；POLL_PULL 凭证可空） */
    val payloadMapping =
        jsonb<PayloadMappingCarrier>(
            "payload_mapping",
            PayloadMappingCarrierCodec::encode,
            PayloadMappingCarrierCodec::decode,
        ).nullable()

    /** 拉模式源参数（仅 POLL_PULL 凭证非空——签发校验） */
    val pullConfig =
        jsonb<PullConfigCarrier>(
            "pull_config",
            PullConfigCarrierCodec::encode,
            PullConfigCarrierCodec::decode,
        ).nullable()

    /** 凭证粒度去重窗覆盖（null = 平台缺省键值；0 = 显式关窗；≥0 校验）——§2-6 */
    val dedupWindowSeconds = integer("dedup_window_seconds").nullable()
    val remark = varchar("remark", 512).nullable()

    /** 状态机 CAS（status + version_no 同语句守卫，§2-2-2） */
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_open_credential_key", appKey)
    }
}

/** 凭证状态（ACTIVE → {DISABLED, REVOKED}；DISABLED → {ACTIVE, REVOKED}；REVOKED 终态零出边） */
enum class CredentialStatus {
    ACTIVE,
    DISABLED,
    REVOKED,
}

/** kx_intake_credential 行载体（secret 恒密文，明文不出仓储层——签发/轮换在服务层生成时短暂持有） */
data class IntakeCredentialRow(
    val id: Long,
    val appName: String,
    val appKey: String,
    val secretEnc: String,
    val status: CredentialStatus,
    val systemKey: String,
    val displayName: String,
    val channel: String,
    val payloadMapping: PayloadMappingCarrier?,
    val pullConfig: PullConfigCarrier?,
    val dedupWindowSeconds: Int?,
    val remark: String?,
    val versionNo: Long,
    val createTime: OffsetDateTime,
    val updateTime: OffsetDateTime,
) {
    companion object {
        fun of(row: ResultRow): IntakeCredentialRow =
            IntakeCredentialRow(
                id = row[IntakeCredentialTable.id].value,
                appName = row[IntakeCredentialTable.appName],
                appKey = row[IntakeCredentialTable.appKey],
                secretEnc = row[IntakeCredentialTable.secretEnc],
                status = CredentialStatus.valueOf(row[IntakeCredentialTable.status]),
                systemKey = row[IntakeCredentialTable.systemKey],
                displayName = row[IntakeCredentialTable.displayName],
                channel = row[IntakeCredentialTable.channel],
                payloadMapping = row[IntakeCredentialTable.payloadMapping],
                pullConfig = row[IntakeCredentialTable.pullConfig],
                dedupWindowSeconds = row[IntakeCredentialTable.dedupWindowSeconds],
                remark = row[IntakeCredentialTable.remark],
                versionNo = row[IntakeCredentialTable.versionNo],
                createTime = row[IntakeCredentialTable.createTime],
                updateTime = row[IntakeCredentialTable.updateTime],
            )
    }
}
