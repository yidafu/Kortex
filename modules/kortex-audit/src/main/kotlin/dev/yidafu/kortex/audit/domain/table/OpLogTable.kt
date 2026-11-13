package dev.yidafu.kortex.audit.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/**
 * kx_op_log 主日志（审计域核心设计 §2-2-1 权威列集；只追加——ArchUnit 守卫 + 数据库 REVOKE 双保障）。
 *
 * 物理形态（V8__audit.sql）：复合主键 `(id, create_time)` 分区预留建表即用（day-one 不分区，
 * 按月分区随 A7+ 量触发）——Table 对象仅运行时映射（D21），create_time 由写入路径显式赋值；
 * 流程上下文五列与 engine_event_id 随 R1/路径 B 裁不建（§2-2-1 删列注记）。
 * update_* 四件套恒等 create_*（只追加纯预留，stampCreated 一次写齐）。
 */
object OpLogTable : LongIdTable("kx_op_log"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val traceId = varchar("trace_id", 64).nullable()
    val logType = varchar("log_type", 24)
    val opType = varchar("op_type", 48)
    val opResult = varchar("op_result", 16)
    val errorCode = varchar("error_code", 64).nullable()

    /** 唯一无脱敏映射通道（调用方自净 + 500 截断，§2-3） */
    val errorMsg = varchar("error_msg", 512).nullable()
    val actorId = varchar("actor_id", 64).nullable()

    /** username 快照；参与自证子查询 index-only scan 锚（idx_op_log_actor_key） */
    val actorKey = varchar("actor_key", 64)
    val actorName = varchar("actor_name", 128)
    val actorOrgId = varchar("actor_org_id", 64).nullable()

    /** USER / SYSTEM（sys:* 机器主体判定——R5） */
    val actorSource = varchar("actor_source", 16)
    val sourceSystem = varchar("source_system", 64).nullable()
    val ip = varchar("ip", 64).nullable()
    val userAgent = varchar("user_agent", 256).nullable()

    /** 写入口径未定恒空（原仓同态，M09 §4.7） */
    val durationMs = integer("duration_ms").nullable()
    val businessKey = varchar("business_key", 64).nullable()

    /** 快照位（写入路径未赋值，原仓同态） */
    val bizType = varchar("biz_type", 32).nullable()
    val formKey = varchar("form_key", 64).nullable()
    val formVersion = integer("form_version").nullable()
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        index(customIndexName = "idx_op_log_trace", isUnique = false, traceId)
        index(customIndexName = "idx_op_log_type", isUnique = false, logType, createTime)
        index(customIndexName = "idx_op_log_actor", isUnique = false, actorId, createTime)
        index(customIndexName = "idx_op_log_actor_key", isUnique = false, actorKey, businessKey)
        index(customIndexName = "idx_op_log_business", isUnique = false, businessKey, createTime)
    }
}

/** kx_op_log 行载体（纯数据；唯一持久化接触点 = 伴生 [of]） */
data class OpLogRow(
    val id: Long,
    val tenantId: String,
    val traceId: String?,
    val logType: String,
    val opType: String,
    val opResult: String,
    val errorCode: String?,
    val errorMsg: String?,
    val actorId: String?,
    val actorKey: String,
    val actorName: String,
    val actorOrgId: String?,
    val actorSource: String,
    val sourceSystem: String?,
    val ip: String?,
    val userAgent: String?,
    val durationMs: Int?,
    val businessKey: String?,
    val bizType: String?,
    val formKey: String?,
    val formVersion: Int?,
    val createBy: String,
    val createTime: OffsetDateTime,
    val updateBy: String,
    val updateTime: OffsetDateTime,
) {
    companion object {
        fun of(row: ResultRow): OpLogRow =
            OpLogRow(
                id = row[OpLogTable.id].value,
                tenantId = row[OpLogTable.tenantId],
                traceId = row[OpLogTable.traceId],
                logType = row[OpLogTable.logType],
                opType = row[OpLogTable.opType],
                opResult = row[OpLogTable.opResult],
                errorCode = row[OpLogTable.errorCode],
                errorMsg = row[OpLogTable.errorMsg],
                actorId = row[OpLogTable.actorId],
                actorKey = row[OpLogTable.actorKey],
                actorName = row[OpLogTable.actorName],
                actorOrgId = row[OpLogTable.actorOrgId],
                actorSource = row[OpLogTable.actorSource],
                sourceSystem = row[OpLogTable.sourceSystem],
                ip = row[OpLogTable.ip],
                userAgent = row[OpLogTable.userAgent],
                durationMs = row[OpLogTable.durationMs],
                businessKey = row[OpLogTable.businessKey],
                bizType = row[OpLogTable.bizType],
                formKey = row[OpLogTable.formKey],
                formVersion = row[OpLogTable.formVersion],
                createBy = row[OpLogTable.createBy],
                createTime = row[OpLogTable.createTime],
                updateBy = row[OpLogTable.updateBy],
                updateTime = row[OpLogTable.updateTime],
            )
    }
}
