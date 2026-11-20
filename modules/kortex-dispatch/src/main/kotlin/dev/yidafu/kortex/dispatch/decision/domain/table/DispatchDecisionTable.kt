package dev.yidafu.kortex.dispatch.decision.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.JsonElementCarrier
import dev.yidafu.kortex.dispatch.config.domain.table.StringListCarrier
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * kx_dispatch_decision 决策日志（只追加——§2.3.3；无 version_no；ai_* 列预留不落值，AI 批 §6-14）。
 * 组装六要素与脱敏在 decision/core DecisionLogger 收口；filter_trace_json.dimension 语义 = 分派器
 * typeKey（D47 换根）。枚举列 varchar 无 CHECK，值域权威 = 就近 enum。
 */

/** 触发类型写入值域（§2.3.3 trigger_type——有效集 + SHADOW、SUGGEST 族与 MANUAL 族；AI 面随批启用） */
enum class DecisionTriggerType {
    TASK_CREATED,
    MANUAL_REDISPATCH,
    DUTY_HANDOVER,
    ORG_CHANGED,
    FIELD_CHANGED,
    ESCALATION,
    WO_CREATED,
    WO_MANUAL_DISPATCH,
    WO_TRANSFER,
    WO_ESCALATION,
    MANUAL_TRANSFER,
    MANUAL_ASSIGN,

    /** 已签收重派（交接班重派 / AI 建议改派——D2 人工指派操作面 §2.7 trigger_type 词表裁定采纳） */
    MANUAL_REASSIGN,
    MANUAL_CORRECTION,
}

/** 兜底原因枚举（§2.3.3 fallback_reason 值域） */
enum class FallbackReason {
    NO_REGION,
    NO_PERSON,
    NO_ROSTER,
    RULE_ERROR,
    RULE_TIMEOUT,
    AI_TIMEOUT,
    AI_ERROR,
    LOW_CONFIDENCE,
    WRITE_BACK_FAILED,
    TASK_CLAIMED,
    HANDOVER_TRANSFER,
}

/** 兜底级别（§2.3.3 fallback_level 值域） */
enum class FallbackLevel { NODE, REGION, DUTY, SUPERIOR, DISPATCH_CENTER }

object DispatchDecisionTable : LongIdTable("kx_dispatch_decision"), AuditColumns {
    val traceId = varchar("trace_id", 64).nullable()
    val processDefKey = varchar("process_def_key", 64)
    val processVersion = integer("process_version")
    val processInstanceId = varchar("process_instance_id", 64)
    val nodeKey = varchar("node_key", 64)
    val taskId = varchar("task_id", 64).nullable()
    val businessKey = varchar("business_key", 64).nullable()
    val parentDecisionId = long("parent_decision_id").nullable()
    val dispatchRole = varchar("dispatch_role", 16)
    val triggerType = varchar("trigger_type", 32)
    val manualReason = varchar("manual_reason", 512).nullable()
    val actorId = varchar("actor_id", 64).nullable()
    val actorName = varchar("actor_name", 64).nullable()
    val inputSnapshotJson =
        jsonb<JsonElement>(
            "input_snapshot_json",
            JsonElementCarrier::serialize,
            JsonElementCarrier::deserialize,
        ).nullable()
    val matchedRegionKey = varchar("matched_region_key", 64).nullable()
    val matchedRegionLevel = varchar("matched_region_level", 16).nullable()
    val geoIndexVersion = integer("geo_index_version").nullable()
    val strategyType = varchar("strategy_type", 16).nullable()
    val applyMode = varchar("apply_mode", 16).nullable()
    val combineMode = varchar("combine_mode", 16).nullable()
    val ruleHitChainJson =
        jsonb<String>("rule_hit_chain_json", { raw -> raw }, { raw -> raw }).nullable()
    val primaryRuleKey = varchar("primary_rule_key", 64).nullable()
    val primaryRuleVersion = integer("primary_rule_version").nullable()
    val aiModelVersion = varchar("ai_model_version", 64).nullable()
    val aiConfidence = decimal("ai_confidence", 5, 4).nullable()
    val aiReason = text("ai_reason").nullable()
    val aiLatencyMs = integer("ai_latency_ms").nullable()
    val candidatesJson = jsonb<String>("candidates_json", { raw -> raw }, { raw -> raw }).nullable()
    val filterTraceJson = jsonb<String>("filter_trace_json", { raw -> raw }, { raw -> raw }).nullable()
    val finalAssigneesJson = jsonb<String>("final_assignees_json", { raw -> raw }, { raw -> raw }).nullable()
    val finalAssigneeKeys = varchar("final_assignee_keys", 512).nullable()
    val multiPersonStrategy = varchar("multi_person_strategy", 16).nullable()
    val writeBackJson = jsonb<String>("write_back_json", { raw -> raw }, { raw -> raw }).nullable()
    val fallbackReason = varchar("fallback_reason", 32).nullable()
    val fallbackLevel = varchar("fallback_level", 16).nullable()
    val durationMs = integer("duration_ms").nullable()
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        index(customIndexName = "idx_dispatch_decision_trace", isUnique = false, traceId)
        index(customIndexName = "idx_dispatch_decision_instance", isUnique = false, processInstanceId)
        index(customIndexName = "idx_dispatch_decision_def_node", isUnique = false, processDefKey, processVersion, nodeKey)
        index(customIndexName = "idx_dispatch_decision_task", isUnique = false, taskId)
        index(customIndexName = "idx_dispatch_decision_business", isUnique = false, businessKey)
        index(customIndexName = "idx_dispatch_decision_parent", isUnique = false, parentDecisionId)
        index(customIndexName = "idx_dispatch_decision_primary_rule", isUnique = false, primaryRuleKey)
        index(customIndexName = "idx_dispatch_decision_created_time", isUnique = false, createTime)
    }
}

/** 决策行载体（只追加；写入组装在 DecisionLogger，读侧查询投影） */
data class DispatchDecisionRow(
    val id: Long,
    val traceId: String?,
    val processDefKey: String,
    val processVersion: Int,
    val processInstanceId: String,
    val nodeKey: String,
    val taskId: String?,
    val businessKey: String?,
    val parentDecisionId: Long?,
    val dispatchRole: String,
    val triggerType: String,
    val manualReason: String?,
    val actorId: String?,
    val actorName: String?,
    val inputSnapshot: JsonElement?,
    val matchedRegionKey: String?,
    val matchedRegionLevel: String?,
    val geoIndexVersion: Int?,
    val strategyType: String?,
    val applyMode: String?,
    val combineMode: String?,
    val ruleHitChain: List<RuleHitTrace>,
    val primaryRuleKey: String?,
    val primaryRuleVersion: Int?,
    val candidates: List<CandidateProfile>,
    val filterTrace: List<FilterStepTrace>,
    val finalAssignees: List<String>?,
    val finalAssigneeKeys: String?,
    val multiPersonStrategy: String?,
    val writeBack: WriteBackRecord?,
    val fallbackReason: String?,
    val fallbackLevel: String?,
    val durationMs: Int?,
    val createBy: String,
    val createTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): DispatchDecisionRow =
            DispatchDecisionRow(
                id = r[DispatchDecisionTable.id].value,
                traceId = r[DispatchDecisionTable.traceId],
                processDefKey = r[DispatchDecisionTable.processDefKey],
                processVersion = r[DispatchDecisionTable.processVersion],
                processInstanceId = r[DispatchDecisionTable.processInstanceId],
                nodeKey = r[DispatchDecisionTable.nodeKey],
                taskId = r[DispatchDecisionTable.taskId],
                businessKey = r[DispatchDecisionTable.businessKey],
                parentDecisionId = r[DispatchDecisionTable.parentDecisionId],
                dispatchRole = r[DispatchDecisionTable.dispatchRole],
                triggerType = r[DispatchDecisionTable.triggerType],
                manualReason = r[DispatchDecisionTable.manualReason],
                actorId = r[DispatchDecisionTable.actorId],
                actorName = r[DispatchDecisionTable.actorName],
                inputSnapshot = r[DispatchDecisionTable.inputSnapshotJson],
                matchedRegionKey = r[DispatchDecisionTable.matchedRegionKey],
                matchedRegionLevel = r[DispatchDecisionTable.matchedRegionLevel],
                geoIndexVersion = r[DispatchDecisionTable.geoIndexVersion],
                strategyType = r[DispatchDecisionTable.strategyType],
                applyMode = r[DispatchDecisionTable.applyMode],
                combineMode = r[DispatchDecisionTable.combineMode],
                ruleHitChain = HitChainCarrier.decode(r[DispatchDecisionTable.ruleHitChainJson]),
                primaryRuleKey = r[DispatchDecisionTable.primaryRuleKey],
                primaryRuleVersion = r[DispatchDecisionTable.primaryRuleVersion],
                candidates = CandidatesCarrier.decode(r[DispatchDecisionTable.candidatesJson]),
                filterTrace = FilterTraceCarrier.decode(r[DispatchDecisionTable.filterTraceJson]),
                finalAssignees = StringListCarrier.decode(r[DispatchDecisionTable.finalAssigneesJson]),
                finalAssigneeKeys = r[DispatchDecisionTable.finalAssigneeKeys],
                multiPersonStrategy = r[DispatchDecisionTable.multiPersonStrategy],
                writeBack = WriteBackCarrier.decode(r[DispatchDecisionTable.writeBackJson]),
                fallbackReason = r[DispatchDecisionTable.fallbackReason],
                fallbackLevel = r[DispatchDecisionTable.fallbackLevel],
                durationMs = r[DispatchDecisionTable.durationMs],
                createBy = r[DispatchDecisionTable.createBy],
                createTime = r[DispatchDecisionTable.createTime],
            )
    }
}
