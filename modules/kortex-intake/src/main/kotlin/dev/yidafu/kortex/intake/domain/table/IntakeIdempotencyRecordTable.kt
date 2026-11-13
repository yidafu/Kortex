package dev.yidafu.kortex.intake.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.JsonElementCarrier
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/**
 * kx_idempotency_record 幂等键记录（核心设计 §2-4-1 列集全承接；物理表 = V3__platform_core.sql，
 * 本对象为 intake 域收编后的运行时映射声明——common PlatformTables 同表双 Table 对象临时并存，
 * 集线批物理迁移后 common 侧退役）。uq = (idem_key, actor_id) 复合唯一（幂等命中绑定操作人，
 * sys:* 主体与人工主体同键不串扰）；保留 24h，清理扫 expire_at。
 */
object IntakeIdempotencyRecordTable : LongIdTable("kx_idempotency_record"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val idemKey = varchar("idem_key", 128)

    /** 操作类别（DOCUMENT_CREATE / DOCUMENT_UPDATE / GENERIC——R1 值域换轨，必填强制判定与治理统计用） */
    val scope = varchar("scope", 32)
    val requestHash = varchar("request_hash", 64)

    /** 首响应快照（PROCESSING 阶段 {} 占位；物理列 nullable = V3 迁移真身——写入侧恒落值） */
    val responseSnapshot =
        jsonb(
            "response_snapshot",
            JsonElementCarrier::serialize,
            JsonElementCarrier::deserialize,
        ).nullable()
    val httpStatus = integer("http_status").default(200)

    /** PROCESSING / DONE */
    val state = varchar("state", 16)
    val actorId = varchar("actor_id", 64)
    val expireAt = timestampWithTimeZone("expire_at")
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uq_idem_key_actor", idemKey, actorId)
        index(customIndexName = "idx_idem_expire_at", isUnique = false, expireAt)
    }

    const val STATE_PROCESSING = "PROCESSING"
    const val STATE_DONE = "DONE"
}

/** 幂等记录行载体（判定支路投影：begin 冲突判定 + Replay 回放料） */
data class IntakeIdempotencyRow(
    val id: Long,
    val scope: String,
    val requestHash: String,
    val responseSnapshot: String,
    val httpStatus: Int,
    val state: String,
    val actorId: String,
    val expireAt: OffsetDateTime,
) {
    companion object {
        fun of(row: ResultRow): IntakeIdempotencyRow =
            IntakeIdempotencyRow(
                id = row[IntakeIdempotencyRecordTable.id].value,
                scope = row[IntakeIdempotencyRecordTable.scope],
                requestHash = row[IntakeIdempotencyRecordTable.requestHash],
                responseSnapshot = row[IntakeIdempotencyRecordTable.responseSnapshot]?.toString() ?: "{}",
                httpStatus = row[IntakeIdempotencyRecordTable.httpStatus],
                state = row[IntakeIdempotencyRecordTable.state],
                actorId = row[IntakeIdempotencyRecordTable.actorId],
                expireAt = row[IntakeIdempotencyRecordTable.expireAt],
            )
    }
}
