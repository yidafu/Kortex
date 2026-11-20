package dev.yidafu.kortex.runtime.formdata.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * 闸位行载体（表单域核心设计 §4.11.13——中后置审批闸，todo 11 P0-1 批）：
 * kx_wo_gate_instance = 工单生命周期上的审批闸口行（按需独立审批实例 + 事件驱动承载——C-1 全局裁定）。
 * 三条红线零突破：六态不扩（闸位不是状态）/ 工单不建流程实例（闸位审批 = 流程域 BPMN 模板实例，
 * 流程域零新表零新概念）/ 不建通用场外审批聚合表（本表 = 工单侧域内表）。
 *
 * 状态机（与工单状态机解耦）：IN_FLIGHT → APPROVED / REJECTED / WITHDRAWN / ABANDONED；终态出边
 * 为零（不可复活，历史只增）。同闸位在途唯一 = 部分唯一索引 uk_wo_gate_inflight（迁移 V24 人工
 * 对照权威——Exposed index DSL 无 WHERE 谓词位）。approval_instance_id = 流程域实例 id（§4.11.13-九
 * 补全一引擎键派生：PRE = businessKey；中后置 = {businessKey}::G::{gateId}——uk 唯一稳锚）。
 */
enum class WoGate {
    PRE,
    COMPLETION,
    TERMINATION,
    TRANSFER,
    RETURN_ORDER,
    REPORT,
    ;

    companion object {
        /** 词值解析（§4.11.13 一——封闭词表；扩值走评审） */
        fun of(raw: String): WoGate? = entries.firstOrNull { it.name == raw }
    }
}

/** 闸位行状态机（IN_FLIGHT 起点四出边；终态零出边） */
enum class WoGateStatus {
    IN_FLIGHT,
    APPROVED,
    REJECTED,
    WITHDRAWN,
    ABANDONED,
    ;

    val isFinal: Boolean
        get() = this != IN_FLIGHT
}

object WoGateTable : Table("kx_wo_gate_instance"), AuditColumns {
    /** 随机 hex 主键（V24 varchar(32)——UUID-hex 32 位，仓层生成；闸位面安全外露 + 引擎键合成段） */
    val id = varchar("id", 32)

    val businessKey = varchar("business_key", 64)
    val gate = varchar("gate", 16)
    val defKey = varchar("def_key", 128)

    /** 流程域实例 id（结论反查锚——§4.11.13-⑧ 实例 id 唯一稳锚；uk 索引） */
    val approvalInstanceId = varchar("approval_instance_id", 128)

    /** 发起时表单数据版本锚（提交数据零复制——审批呈现按 docVersion 快照读 §4.5） */
    val submitDocVersion = integer("submit_doc_version")

    /** 发起命令原参暂存（CANCEL reason / TRANSFER 目标 handler·pool——通过后驱动命令实参源） */
    val requestPayload =
        jsonb(
            "request_payload",
            dev.yidafu.kortex.common.json.JsonElementCarrier::serialize,
            dev.yidafu.kortex.common.json.JsonElementCarrier::deserialize,
        ).nullable()

    val status = varchar("status", 16)
    val decidedBy = varchar("decided_by", 64).nullable()
    val decidedAt = timestampWithTimeZone("decided_at").nullable()

    /** 审批意见透传（结论固化） */
    val comment = varchar("comment", 2000).nullable()

    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    override val primaryKey = PrimaryKey(id)

    init {
        // 部分唯一索引 uk_wo_gate_inflight (business_key, gate) WHERE status='IN_FLIGHT'——V24 迁移 SQL
        // 为人工对照权威（Exposed index DSL 无 WHERE 谓词位，同 uk_flow_join_active 先例）
        uniqueIndex(customIndexName = "uk_wo_gate_approval_instance", approvalInstanceId)
        index(customIndexName = "idx_wo_gate_business", isUnique = false, businessKey, createTime)
    }
}

/** 闸位行 POJO（唯一持久化接触点 = 伴生 of(ResultRow)——§4.2 Table + Row 载体定式） */
data class WoGateRow(
    val id: String,
    val businessKey: String,
    val gate: WoGate,
    val defKey: String,
    val approvalInstanceId: String,
    val submitDocVersion: Int,
    val requestPayload: JsonElement?,
    val status: WoGateStatus,
    val decidedBy: String?,
    val decidedAt: OffsetDateTime?,
    val comment: String?,
    override val createBy: String,
    override val createTime: OffsetDateTime,
    override val updateBy: String,
    override val updateTime: OffsetDateTime,
) : AuditColumnsCarrier {
    companion object {
        fun of(r: ResultRow): WoGateRow =
            WoGateRow(
                id = r[WoGateTable.id],
                businessKey = r[WoGateTable.businessKey],
                gate = WoGate.valueOf(r[WoGateTable.gate]),
                defKey = r[WoGateTable.defKey],
                approvalInstanceId = r[WoGateTable.approvalInstanceId],
                submitDocVersion = r[WoGateTable.submitDocVersion],
                requestPayload = r[WoGateTable.requestPayload],
                status = WoGateStatus.valueOf(r[WoGateTable.status]),
                decidedBy = r[WoGateTable.decidedBy],
                decidedAt = r[WoGateTable.decidedAt],
                comment = r[WoGateTable.comment],
                createBy = r[WoGateTable.createBy],
                createTime = r[WoGateTable.createTime],
                updateBy = r[WoGateTable.updateBy],
                updateTime = r[WoGateTable.updateTime],
            )
    }
}
