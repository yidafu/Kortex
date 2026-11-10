package dev.yidafu.kortex.common.db.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.JsonElementCarrier
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * 平台自有表三件（schema 权威源；D21 禁 SchemaUtils 运行期建表，变迁走 Exposed Migrations diff）：
 * 幂等记录（I2 底座）/ 发件箱事件（N1 底座）/ 表单数据变更（审计壳，Port 内置列级 diff 落点）。
 * 承载于 kortex-common = 平台横切机制（与 MigrationRunner 历史表同理）；接入集成域/消息域/审计域
 * 落码时可随域模块收编（表结构不变，迁移链零影响）。
 */

/** kx_idempotency_record 幂等键记录（I2；语义对齐原仓 extension 域同表）：保留 24h，清理扫 expire_at */
object IdempotencyRecordTable : LongIdTable("kx_idempotency_record"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val idemKey = varchar("idem_key", 128)

    /** 操作类别（PROCESS_START / TASK_SUBMIT / GENERIC——必填强制判定用，接 I3 开放面时启用） */
    val scope = varchar("scope", 32)
    val requestHash = varchar("request_hash", 64)
    val responseSnapshot = jsonb("response_snapshot", JsonElementCarrier::serialize, JsonElementCarrier::deserialize).nullable()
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

/** kx_outbox_event 发件箱本体（N1；全仓单 outbox 表归一裁定——各域事件一律经 OutboxPublisher 端口入箱） */
object OutboxEventTable : LongIdTable("kx_outbox_event") {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val eventId = varchar("event_id", 64)
    val eventType = varchar("event_type", 64)
    val occurredAt = timestampWithTimeZone("occurred_at")
    val actorSnapshot = varchar("actor_snapshot", 128).nullable()

    /** 事件载荷（自由 JSON 对象；词表与消费幂等锚随域落码） */
    val payload = jsonb("payload", JsonElementCarrier::serialize, JsonElementCarrier::deserialize)
    val traceId = varchar("trace_id", 64).nullable()
    val businessKey = varchar("business_key", 64).nullable()
    val formKey = varchar("form_key", 64).nullable()
    val docVersion = integer("doc_version").nullable()

    /** PENDING（消费匹配/投递状态机随消息域 N3 批扩展） */
    val status = varchar("status", 16).default("PENDING")
    val createTime = timestampWithTimeZone("create_time")

    init {
        uniqueIndex(customIndexName = "uk_outbox_event_id", eventId)
        index(customIndexName = "idx_outbox_event_status", isUnique = false, status, createTime)
        index(customIndexName = "idx_outbox_event_business", isUnique = false, businessKey)
    }
}

/**
 * kx_form_data_change 表单数据变更（审计壳；语义对齐原仓 audit 域同表）：业务动态表列级前后值
 * （表名 + 行标识 + 列名；主记录切换记 __main_row__）。写路径 = GatewayBusinessDataWritePort
 * 内置审计壳（与默认级联同管道同口径），读面随审计域 A2 批。
 */
object FormDataChangeTable : LongIdTable("kx_form_data_change") {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val opLogId = long("op_log_id").default(0)
    val businessKey = varchar("business_key", 64)

    /** 变更表名（业务动态表物理名；Kotlin 属性名 dataTable 避开 Table.tableName 成员遮蔽） */
    val dataTable = varchar("table_name", 128)
    val rowKey = varchar("row_key", 64)
    val parentRowKey = varchar("parent_row_key", 64).nullable()
    val columnName = varchar("column_name", 64)
    val fieldPath = varchar("field_path", 256).nullable()
    val fieldLabel = varchar("field_label", 128).nullable()
    val changeType = varchar("change_type", 24)
    val beforeValue = text("before_value").nullable()
    val afterValue = text("after_value").nullable()
    val masked = bool("masked").default(false)
    val createTime = timestampWithTimeZone("create_time")

    init {
        index(customIndexName = "idx_form_data_change_bk", isUnique = false, businessKey, createTime)
    }
}
