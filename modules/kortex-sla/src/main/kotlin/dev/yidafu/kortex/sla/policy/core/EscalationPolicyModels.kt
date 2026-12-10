package dev.yidafu.kortex.sla.policy.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.sla.clock.core.BusinessCalendar
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTierSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTiers
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTrigger
import dev.yidafu.kortex.sla.policy.domain.table.TargetType

/*
 * 升级链档位校验（EscalationSpecCodec.validate——EscalationPolicyModels.kt:151-199 行为锚，
 * ）：档位数 1..20 / Dwell 触发阈值必填且 ISO-8601 可解析 / 动作键 ∈ 内置七键 ∪ 插件正则 /
 * 目标 ref·level / repeatIntervalMinutes ≥1；序列化枚举名同串直映（存储形态与原仓逐字节一致）。
 * 解析宽容（KJson ignoreUnknownKeys）+ 服务层值域拒绝——原仓 strict mapper 收敛口径。
 */
internal object EscalationSpecCodec {
    const val MAX_TIERS = 20

    /** 内置动作七键（∪ 小写插件键 timeout-action SPI——AUTO_APPROVE/REJECT 缺位供给恒 SKIPPED）*/
    val builtinActions =
        setOf(
            "REMIND",
            "NOTIFY",
            "AUTO_ASSIGN",
            "RECALL_REDISPATCH",
            "CHANGE_PRIORITY",
            "AUTO_APPROVE",
            "AUTO_REJECT",
            "MANUAL_QUEUE",
        )

    private val pluginActionRegex = Regex("^[a-z0-9][a-z0-9-]{0,63}$")

    fun validateAction(action: String) {
        if (action in builtinActions) return
        if (pluginActionRegex.matches(action)) return
        throw KortexException(
            SlaErrorCodes.ESCALATION_TIER_INVALID,
            "档位动作键值域非法（内置七键 ∪ 小写插件键）：$action",
        )
    }

    /** 全链档位校验（42278；返回原载荷——校验函数形态，值域拒绝即抛） */
    fun validate(tiers: EscalationTiers) {
        if (tiers.tiers.isEmpty()) {
            throw KortexException(SlaErrorCodes.ESCALATION_TIER_INVALID, "档位列表不可为空（1..20 档）")
        }
        if (tiers.tiers.size > MAX_TIERS) {
            throw KortexException(SlaErrorCodes.ESCALATION_TIER_INVALID, "档位数量超上限 20：${tiers.tiers.size}")
        }
        tiers.tiers.forEachIndexed { index, tier -> validateTier(index, tier) }
    }

    private fun validateTier(
        index: Int,
        tier: EscalationTierSpec,
    ) {
        validateAction(tier.action)
        if (tier.triggerType == EscalationTrigger.TASK_DWELL || tier.triggerType == EscalationTrigger.DOC_DWELL) {
            if (tier.threshold == null ||
                BusinessCalendar
                    .parseDuration(tier.threshold) == null
            ) {
                throw KortexException(SlaErrorCodes.ESCALATION_TIER_INVALID, "第 $index 档 Dwell 触发阈值必填且须为可解析 ISO-8601 时长")
            }
        }
        when (tier.target.type) {
            TargetType.ROLE, TargetType.ORG -> {
                if (tier.target.ref.isNullOrBlank()) {
                    throw KortexException(SlaErrorCodes.ESCALATION_TIER_INVALID, "第 $index 档 ${tier.target.type} 目标 ref 必填")
                }
            }

            TargetType.SUPERVISOR -> {
                if (tier.target.level == null || tier.target.level < 1) {
                    throw KortexException(SlaErrorCodes.ESCALATION_TIER_INVALID, "第 $index 档 SUPERVISOR 目标 level 必填且 ≥1")
                }
            }

            TargetType.REGION_DISPATCH_CENTER, TargetType.COMPANY_DISPATCH_CENTER -> {
                Unit
            }
        }
        if (tier.repeatIntervalMinutes != null && tier.repeatIntervalMinutes < 1) {
            throw KortexException(SlaErrorCodes.ESCALATION_TIER_INVALID, "第 $index 档 repeatIntervalMinutes 必须 ≥1")
        }
    }
}

/** 升级链创建/更新命令（wire → domain 收口后形态） */
data class EscalationPolicyUpsertCommand(
    val escalationKey: String,
    val name: String,
    val enabled: Boolean,
    val tiers: EscalationTiers,
    val minGapMinutes: Int?,
    val repeatIntervalMinutes: Int?,
    val description: String?,
    /** PUT 乐观锁版本（create = null） */
    val version: Long?,
)
