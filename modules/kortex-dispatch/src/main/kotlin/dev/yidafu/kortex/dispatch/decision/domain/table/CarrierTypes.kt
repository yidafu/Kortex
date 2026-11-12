package dev.yidafu.kortex.dispatch.decision.domain.table

import dev.yidafu.kortex.common.json.KJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/*
 * 决策日志侧 JSONB 载体（分派域核心设计 §2.3.7；kotlinx @Serializable 强类型——禁 String/Map 裸承载）。
 * 载体纪律：JSON 互转只发生在 jsonb 列边界；K2 管道早期画像字段可空保留（填充面随 §7-6 压测批）。
 */

/** 逐步骤留痕（rule_hit_chain_json.steps 元素；dispatcher = typeKey，两层留痕内层） */
@Serializable
data class StepHitTrace(
    val dispatcher: String,
    val resultKeys: List<String> = emptyList(),
)

/** 逐规则命中留痕（rule_hit_chain_json 元素；两层留痕外层——规则 × 步骤，M06 §2.2 原形） */
@Serializable
data class RuleHitTrace(
    val ruleKey: String,
    val version: Int,
    val conditionMet: Boolean,
    val resultKeys: List<String> = emptyList(),
    val steps: List<StepHitTrace> = emptyList(),
)

/** rule_hit_chain_json 载体（List<RuleHitTrace>） */
object HitChainCarrier {
    fun decode(json: String?): List<RuleHitTrace> =
        if (json.isNullOrBlank()) {
            emptyList()
        } else {
            KJson.default.decodeFromString(ListSerializer(RuleHitTrace.serializer()), json)
        }

    fun encode(traces: List<RuleHitTrace>): String = KJson.default.encodeToString(ListSerializer(RuleHitTrace.serializer()), traces)
}

/** 收窄步/安全网淘汰条目（username + 淘汰理由） */
@Serializable
data class FilterRemovedTarget(
    val username: String,
    val reason: String,
)

/** 收窄留痕步（dimension = 分派器 typeKey，D47 换根；安全网段 dimension = "active"） */
@Serializable
data class FilterStepTrace(
    val dimension: String,
    val removed: List<FilterRemovedTarget> = emptyList(),
    val keptCount: Int,
    val note: String? = null,
)

/** filter_trace_json 载体（List<FilterStepTrace>——收窄步 + 安全网两段累积） */
object FilterTraceCarrier {
    fun decode(json: String?): List<FilterStepTrace> =
        if (json.isNullOrBlank()) {
            emptyList()
        } else {
            KJson.default.decodeFromString(ListSerializer(FilterStepTrace.serializer()), json)
        }

    fun encode(traces: List<FilterStepTrace>): String = KJson.default.encodeToString(ListSerializer(FilterStepTrace.serializer()), traces)
}

/** 候选集画像（candidates_json 元素；早期仅 username 落值，画像字段可空保留） */
@Serializable
data class CandidateProfile(
    val username: String,
    val name: String? = null,
    val orgKey: String? = null,
    val skills: List<String> = emptyList(),
    val workload: Int? = null,
    val onDuty: Boolean? = null,
    val serviceRegionKeys: List<String> = emptyList(),
)

/** candidates_json 载体（List<CandidateProfile>） */
object CandidatesCarrier {
    fun decode(json: String?): List<CandidateProfile> =
        if (json.isNullOrBlank()) {
            emptyList()
        } else {
            KJson.default.decodeFromString(ListSerializer(CandidateProfile.serializer()), json)
        }

    fun encode(profiles: List<CandidateProfile>): String =
        KJson.default.encodeToString(ListSerializer(CandidateProfile.serializer()), profiles)
}

/** 写回通道常量（plan/failures 值域；对齐 OutcomeWriter 通道组合，§2.3.7） */
object WriteBackChannels {
    const val VARIABLE = "VARIABLE"
    const val TASK_CANDIDATE = "TASK_CANDIDATE"
    const val CANDIDATE_GROUP = "CANDIDATE_GROUP"
    const val OUTBOX_PUSH = "OUTBOX_PUSH"
    const val CC_EVENT = "CC_EVENT"

    /** 指派模型例外通道（决策行 writeback 通道注记新增值，§2.4-4） */
    const val ASSIGNEE = "ASSIGNEE"
}

/** 写回快照（write_back_json；通道组合 + failures + claimedSkip——预案/快照双形态同构） */
@Serializable
data class WriteBackRecord(
    val plan: List<String> = emptyList(),
    val failures: List<String> = emptyList(),
    val claimedSkip: Boolean = false,
)

/** write_back_json 载体 */
object WriteBackCarrier {
    fun decode(json: String?): WriteBackRecord? =
        json?.takeIf { it.isNotBlank() }?.let { KJson.default.decodeFromString(WriteBackRecord.serializer(), it) }

    fun encode(record: WriteBackRecord?): String? = record?.let { KJson.default.encodeToString(WriteBackRecord.serializer(), it) }
}
