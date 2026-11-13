package dev.yidafu.kortex.sla.policy.domain.table

import kotlinx.serialization.Serializable

/*
 * SLA JSONB 强类型载体（§2.3.9——jsonb 列边界互转，KJson 单例共用）：
 * SlaClockSpec（tto_config/ttr_config）/ SlaPauseSpec（pause_config）/ EscalationTiers（tiers_json）/
 * 字符串清单通用载体。构造期 init require 二道防御；值域细校验在服务层 SlaSpecValidator /
 * EscalationSpecCodec（宽容解析 + 服务层值域拒绝——spec 演进容错口径，AGENTS.md 环境坑）。
 */

/** 口径载体（D26③）：TTO 值域 DURATION/AT，TTR 值域 ABSOLUTE/DURATION（分侧拒绝在 SlaSpecValidator） */
@Serializable
data class SlaClockSpec(
    val type: ClockType,
    val duration: String? = null,
    val at: String? = null,
)

enum class ClockType { DURATION, AT, ABSOLUTE }

/** 暂停规则载体：suspended 恒 true（挂起恒暂停——false 资产毒化，服务层门口 422 拒） */
@Serializable
data class SlaPauseSpec(
    val suspended: Boolean = true,
    val delegate: Boolean = false,
    val waiting: Boolean = false,
) {
    init {
        require(suspended) { "pause.suspended 恒 true（实例挂起恒暂停，§2.3.9）" }
    }
}

/** 升级链档位（D27——触发条件 × 动作 × 目标；数组序 = 执行序；枚举名即存储串） */
@Serializable
data class EscalationTierSpec(
    val triggerType: EscalationTrigger,
    val action: String,
    val target: EscalationTargetSpec,
    val threshold: String? = null,
    val actionParams: Map<String, String>? = null,
    val repeatIntervalMinutes: Int? = null,
)

enum class EscalationTrigger { TTO_BREACH, TTR_BREACH, TASK_DWELL, DOC_DWELL }

@Serializable
data class EscalationTargetSpec(
    val type: TargetType,
    val ref: String? = null,
    val level: Int? = null,
    val relativeTo: RelativeTo? = null,
)

enum class TargetType { ROLE, ORG, SUPERVISOR, REGION_DISPATCH_CENTER, COMPANY_DISPATCH_CENTER }

enum class RelativeTo { INITIATOR, CURRENT_HANDLER }

/** tiers_json 载体（空列表拒/超 20 拒在服务层 EscalationSpecCodec——42278） */
@Serializable
data class EscalationTiers(
    val tiers: List<EscalationTierSpec>,
)
