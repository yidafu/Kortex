package dev.yidafu.kortex.sla.escalation.core

import dev.yidafu.kortex.sla.policy.domain.table.EscalationTierSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTrigger
import java.time.Duration
import java.time.OffsetDateTime

/*
 * 升级链扫描纯判定（§2.5.7-①② — conditionMet 四型 / repeat 窗口三级缺省 / RoundBudget；
 * 纯函数离库可单测——§5.1 S4 单测列「档位序 / conditionMet 四型 / min-gap 不跃迁 / 预算
 * RoundBudget / repeat 窗口三级缺省解析纯函数矩阵」）。Dwell 阈值 = 自然时间口径
 * （不因日历漂移——§2.5.3 :494-515 行为锚）。
 */
internal object EscalationPlanPure {
    /**
     * 触发条件四型判定（§2.5.3 conditionMet——:494-515）：
     * - TTO_BREACH：时钟越限标记非空（DOC 轮 = 投影行 response_breached_at〔R11 工单级 TTO 首响〕；
     *   TASK 轮 = kx_task_deadline.escalated_at）
     * - TTR_BREACH：投影行 escalated_at 非空
     * - DOC_DWELL / TASK_DWELL：停留锚距 now ≥ threshold（ISO-8601，自然时间口径）；
     *   锚缺位 / 阈值不可解析 = false（不命中）
     */
    fun conditionMet(
        tier: EscalationTierSpec,
        now: OffsetDateTime,
        ttoBreach: Boolean,
        ttrBreach: Boolean,
        dwellAnchor: OffsetDateTime?,
    ): Boolean =
        when (tier.triggerType) {
            EscalationTrigger.TTO_BREACH -> {
                ttoBreach
            }

            EscalationTrigger.TTR_BREACH -> {
                ttrBreach
            }

            EscalationTrigger.DOC_DWELL, EscalationTrigger.TASK_DWELL -> {
                val threshold = tier.threshold?.let { runCatching { Duration.parse(it) }.getOrNull() } ?: return false
                val anchor = dwellAnchor ?: return false
                Duration.between(anchor.toInstant(), now.toInstant()) >= threshold
            }
        }

    /**
     * repeat 重发窗口三级缺省（§2.5.7-②——档位级 repeatIntervalMinutes → 链级〔提醒类〕→ 平台键 240；
     * 仅 REMIND/NOTIFY 适用，其余动作恒幂等一次 = null 不限窗口）。
     */
    @Suppress("LongParameterList") // 三级缺省解析六元组 = 纯函数矩阵面（档位/链/平台三层入参 + 动作词表）——拆载体反增映射层
    fun repeatWindowStart(
        tierAction: String,
        tierRepeatMinutes: Int?,
        chainRepeatMinutes: Int?,
        platformDefaultMinutes: Int,
        now: OffsetDateTime,
        reminderLike: Set<String>,
    ): OffsetDateTime? {
        val repeatMinutes =
            tierRepeatMinutes
                ?: chainRepeatMinutes?.takeIf { tierAction in reminderLike }
                ?: platformDefaultMinutes.takeIf { tierAction in reminderLike }
        return repeatMinutes?.let { now.minusSeconds(it.toLong() * 60) }
    }

    /** 链级 min-gap 解析（链级覆盖 > 平台键缺省——§2.5.7-②） */
    fun chainMinGapMinutes(
        chainOverride: Int?,
        platformDefault: Int,
    ): Int = chainOverride ?: platformDefault
}

/** 单轮动作预算（防风暴四件套之三——§1.2-5；超出停止本轮下轮继续） */
internal class RoundBudget(
    total: Int,
) {
    private var remaining = total

    val exhausted: Boolean
        get() = remaining <= 0

    fun consume() {
        if (remaining > 0) remaining--
    }
}
