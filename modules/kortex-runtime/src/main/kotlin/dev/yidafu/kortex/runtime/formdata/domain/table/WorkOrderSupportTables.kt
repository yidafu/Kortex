package dev.yidafu.kortex.runtime.formdata.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * 运行态支撑表（A4）：迁移日志 / 人员办理台账 / 工单池 / 普适延期 / 表单数据版本快照——
 * 表单域核心设计 §4.11.7（kx_wo_transition 与 kx_wo_handle_record 只增 append-only）/ §4.11.6
 * （池成员派生不建成员表）/ §4.9.2（kx_wo_extension 每单至多一条 PENDING）/ §4.6（docVersion 快照写壳件）。
 */

/** kx_wo_transition 迁移日志（业务审计权威；只增不改不删——§4.11.7） */
object WorkOrderTransitionTable : LongIdTable("kx_wo_transition"), AuditColumns {
    val businessKey = varchar("business_key", 64)
    val seq = long("seq")
    val fromStatus = varchar("from_status", 24).nullable()
    val toStatus = varchar("to_status", 24)
    val action = varchar("action", 24)
    val actorKey = varchar("actor_key", 64)
    val actorName = varchar("actor_name", 64).nullable()

    /** HUMAN / SYSTEM */
    val actorType = varchar("actor_type", 8).default("HUMAN")
    val reason = varchar("reason", 512).nullable()
    val eventId = varchar("event_id", 64)
    val occurredAt = timestampWithTimeZone("occurred_at")
    val detail =
        jsonb(
            "detail",
            dev.yidafu.kortex.common.json.JsonElementCarrier::serialize,
            dev.yidafu.kortex.common.json.JsonElementCarrier::deserialize,
        ).nullable()
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_wo_transition_event", eventId)
        uniqueIndex(customIndexName = "uk_wo_transition_seq", businessKey, seq)
        index(customIndexName = "idx_wo_transition_business_time", isUnique = false, businessKey, occurredAt)
    }
}

data class WorkOrderTransitionRow(
    val id: Long,
    val businessKey: String,
    val seq: Long,
    val fromStatus: String?,
    val toStatus: String,
    val action: String,
    val actorKey: String,
    val actorName: String?,
    val actorType: String,
    val reason: String?,
    val eventId: String,
    val occurredAt: OffsetDateTime,
    val detail: JsonElement?,
) {
    companion object {
        fun of(r: ResultRow): WorkOrderTransitionRow =
            WorkOrderTransitionRow(
                id = r[WorkOrderTransitionTable.id].value,
                businessKey = r[WorkOrderTransitionTable.businessKey],
                seq = r[WorkOrderTransitionTable.seq],
                fromStatus = r[WorkOrderTransitionTable.fromStatus],
                toStatus = r[WorkOrderTransitionTable.toStatus],
                action = r[WorkOrderTransitionTable.action],
                actorKey = r[WorkOrderTransitionTable.actorKey],
                actorName = r[WorkOrderTransitionTable.actorName],
                actorType = r[WorkOrderTransitionTable.actorType],
                reason = r[WorkOrderTransitionTable.reason],
                eventId = r[WorkOrderTransitionTable.eventId],
                occurredAt = r[WorkOrderTransitionTable.occurredAt],
                detail = r[WorkOrderTransitionTable.detail],
            )
    }
}

/**
 * kx_wo_handle_record 人员办理台账（人 + 动作 + 工单；只增——§4.11.7）：按 actor 维度查询历史
 * 工单与人员统计的人员侧索引，不替代 [WorkOrderTransitionTable] 的状态审计权威。写入与迁移日志
 * 同事务双写、event_id 同锚（幂等层③复用）；action 词表 = WoAction ∪ PRIORITY_CHANGE。
 */
object WorkOrderHandleRecordTable : LongIdTable("kx_wo_handle_record"), AuditColumns {
    val businessKey = varchar("business_key", 64)
    val actorKey = varchar("actor_key", 64)
    val actorName = varchar("actor_name", 64).nullable()

    /** HUMAN / SYSTEM（统计口径只取 HUMAN；系统动作保留可追溯） */
    val actorType = varchar("actor_type", 8).default("HUMAN")
    val action = varchar("action", 24)
    val fromStatus = varchar("from_status", 24).nullable()
    val toStatus = varchar("to_status", 24).nullable()
    val eventId = varchar("event_id", 64)
    val occurredAt = timestampWithTimeZone("occurred_at")
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_wo_handle_event", eventId)
        // 人员历史主索引（清单序 occurred_at DESC, id DESC——V28 迁移 SQL 为 DESC 人工对照权威）
        index(customIndexName = "idx_wo_handle_actor_time", isUnique = false, actorKey, occurredAt)
        index(customIndexName = "idx_wo_handle_business_time", isUnique = false, businessKey, occurredAt)
    }
}

/** kx_wo_handle_record 行载体（纯数据；唯一持久化接触点 = 伴生 [of]） */
data class WorkOrderHandleRecordRow(
    val id: Long,
    val businessKey: String,
    val actorKey: String,
    val actorName: String?,
    val actorType: String,
    val action: String,
    val fromStatus: String?,
    val toStatus: String?,
    val eventId: String,
    val occurredAt: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): WorkOrderHandleRecordRow =
            WorkOrderHandleRecordRow(
                id = r[WorkOrderHandleRecordTable.id].value,
                businessKey = r[WorkOrderHandleRecordTable.businessKey],
                actorKey = r[WorkOrderHandleRecordTable.actorKey],
                actorName = r[WorkOrderHandleRecordTable.actorName],
                actorType = r[WorkOrderHandleRecordTable.actorType],
                action = r[WorkOrderHandleRecordTable.action],
                fromStatus = r[WorkOrderHandleRecordTable.fromStatus],
                toStatus = r[WorkOrderHandleRecordTable.toStatus],
                eventId = r[WorkOrderHandleRecordTable.eventId],
                occurredAt = r[WorkOrderHandleRecordTable.occurredAt],
            )
    }
}

/** kx_wo_pool 工单池（scope_type ORG/ROLE/SKILL × scope_keys JSONB——成员资格派生） */
object WorkOrderPoolTable : LongIdTable("kx_wo_pool"), AuditColumns {
    val poolKey = varchar("pool_key", 64)
    val name = varchar("name", 128)

    /** ORG / ROLE / SKILL */
    val scopeType = varchar("scope_type", 16).default("ORG")
    val scopeKeys =
        jsonb(
            "scope_keys",
            dev.yidafu.kortex.common.json.JsonElementCarrier::serialize,
            dev.yidafu.kortex.common.json.JsonElementCarrier::deserialize,
        ).nullable()

    /** MANUAL / AUTO */
    val strategy = varchar("strategy", 16).default("MANUAL")
    val status = varchar("status", 16).default("ENABLED")
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_wo_pool_key", poolKey)
    }
}

data class WorkOrderPoolRow(
    val id: Long,
    val poolKey: String,
    val name: String,
    val scopeType: String,
    val scopeKeys: JsonElement?,
    val strategy: String,
    val status: String,
    val versionNo: Long,
) {
    companion object {
        fun of(r: ResultRow): WorkOrderPoolRow =
            WorkOrderPoolRow(
                id = r[WorkOrderPoolTable.id].value,
                poolKey = r[WorkOrderPoolTable.poolKey],
                name = r[WorkOrderPoolTable.name],
                scopeType = r[WorkOrderPoolTable.scopeType],
                scopeKeys = r[WorkOrderPoolTable.scopeKeys],
                strategy = r[WorkOrderPoolTable.strategy],
                status = r[WorkOrderPoolTable.status],
                versionNo = r[WorkOrderPoolTable.versionNo],
            )
    }
}

/** kx_wo_extension 普适延期（PENDING → APPROVED/REJECTED/WITHDRAWN——§4.9.2） */
object ExtensionTable : LongIdTable("kx_wo_extension"), AuditColumns {
    val businessKey = varchar("business_key", 64)
    val applicant = varchar("applicant", 64)
    val origDeadlineAt = timestampWithTimeZone("orig_deadline_at").nullable()
    val requestedDeadlineAt = timestampWithTimeZone("requested_deadline_at")
    val reason = varchar("reason", 512)
    val status = varchar("status", 16)
    val dispatchRuleKey = varchar("dispatch_rule_key", 64).nullable()

    /** DEFAULT_SUPERIOR / RULE */
    val approverSource = varchar("approver_source", 32).nullable()
    val resolvedApprovers =
        jsonb(
            "resolved_approvers",
            dev.yidafu.kortex.common.json.JsonElementCarrier::serialize,
            dev.yidafu.kortex.common.json.JsonElementCarrier::deserialize,
        ).nullable()
    val approverActor = varchar("approver_actor", 64).nullable()
    val approvedAt = timestampWithTimeZone("approved_at").nullable()
    val approveComment = varchar("approve_comment", 512).nullable()
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    // 部分唯一索引 uq_wo_extension_pending (business_key) WHERE status='PENDING' 超出 Exposed DSL
    // 表达面——实体在 V4 迁移 SQL（PG 原生约束迁移口径，人工对照纪律）；此处不声明防双源漂移
}

data class ExtensionRow(
    val id: Long,
    val businessKey: String,
    val applicant: String,
    val createTime: OffsetDateTime,
    val origDeadlineAt: OffsetDateTime?,
    val requestedDeadlineAt: OffsetDateTime,
    val reason: String,
    val status: String,
    val dispatchRuleKey: String?,
    val approverSource: String?,
    val resolvedApprovers: JsonElement?,
    val approverActor: String?,
    val approvedAt: OffsetDateTime?,
    val approveComment: String?,
) {
    companion object {
        fun of(r: ResultRow): ExtensionRow =
            ExtensionRow(
                id = r[ExtensionTable.id].value,
                businessKey = r[ExtensionTable.businessKey],
                applicant = r[ExtensionTable.applicant],
                createTime = r[ExtensionTable.createTime],
                origDeadlineAt = r[ExtensionTable.origDeadlineAt],
                requestedDeadlineAt = r[ExtensionTable.requestedDeadlineAt],
                reason = r[ExtensionTable.reason],
                status = r[ExtensionTable.status],
                dispatchRuleKey = r[ExtensionTable.dispatchRuleKey],
                approverSource = r[ExtensionTable.approverSource],
                resolvedApprovers = r[ExtensionTable.resolvedApprovers],
                approverActor = r[ExtensionTable.approverActor],
                approvedAt = r[ExtensionTable.approvedAt],
                approveComment = r[ExtensionTable.approveComment],
            )
    }
}

/** kx_form_data_version 表单数据版本快照（docVersion 快照读源；提交时点壳件——接管不可达） */
object FormDataVersionTable : LongIdTable("kx_form_data_version") {
    val businessKey = varchar("business_key", 64)
    val docVersion = integer("doc_version")
    val payload =
        jsonb(
            "payload",
            dev.yidafu.kortex.common.json.JsonElementCarrier::serialize,
            dev.yidafu.kortex.common.json.JsonElementCarrier::deserialize,
        )
    val createBy = varchar("create_by", 64)
    val createTime = timestampWithTimeZone("create_time")

    init {
        uniqueIndex(customIndexName = "uk_form_data_version", businessKey, docVersion)
    }
}

data class FormDataVersionRow(
    val id: Long,
    val businessKey: String,
    val docVersion: Int,
    val payload: JsonElement,
    val createBy: String,
    val createTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): FormDataVersionRow =
            FormDataVersionRow(
                id = r[FormDataVersionTable.id].value,
                businessKey = r[FormDataVersionTable.businessKey],
                docVersion = r[FormDataVersionTable.docVersion],
                payload = r[FormDataVersionTable.payload],
                createBy = r[FormDataVersionTable.createBy],
                createTime = r[FormDataVersionTable.createTime],
            )
    }
}

/** kx_wo_draft 工单草稿（WB3——两步向导 30s 自动暂存载体；本人可见性 deleted ∨ actor 同码 40491 防枚举） */
object WorkOrderDraftTable : LongIdTable("kx_wo_draft"), AuditColumns {
    val draftId = varchar("draft_id", 64)
    val formKey = varchar("form_key", 64)
    val schemaVersion = integer("schema_version")
    val title = varchar("title", 200).nullable()
    val payload =
        jsonb(
            "payload",
            dev.yidafu.kortex.common.json.JsonElementCarrier::serialize,
            dev.yidafu.kortex.common.json.JsonElementCarrier::deserialize,
        )
    val versionNo = long("version_no").default(0)
    val deleted = bool("deleted").default(false)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_wo_draft_id", draftId)
        // 清单序 = update_time DESC（V15 迁移 SQL 为 DESC 人工对照权威——Exposed index DSL 无方向位）
        index(customIndexName = "idx_wo_draft_actor_time", isUnique = false, createBy, updateTime)
    }
}

data class WorkOrderDraftRow(
    val id: Long,
    val draftId: String,
    val formKey: String,
    val schemaVersion: Int,
    val title: String?,
    val payload: JsonElement,
    val versionNo: Long,
    val deleted: Boolean,
    override val createBy: String,
    override val createTime: OffsetDateTime,
    override val updateBy: String,
    override val updateTime: OffsetDateTime,
) : AuditColumnsCarrier {
    companion object {
        fun of(r: ResultRow): WorkOrderDraftRow =
            WorkOrderDraftRow(
                id = r[WorkOrderDraftTable.id].value,
                draftId = r[WorkOrderDraftTable.draftId],
                formKey = r[WorkOrderDraftTable.formKey],
                schemaVersion = r[WorkOrderDraftTable.schemaVersion],
                title = r[WorkOrderDraftTable.title],
                payload = r[WorkOrderDraftTable.payload],
                versionNo = r[WorkOrderDraftTable.versionNo],
                deleted = r[WorkOrderDraftTable.deleted],
                createBy = r[WorkOrderDraftTable.createBy],
                createTime = r[WorkOrderDraftTable.createTime],
                updateBy = r[WorkOrderDraftTable.updateBy],
                updateTime = r[WorkOrderDraftTable.updateTime],
            )
    }
}
