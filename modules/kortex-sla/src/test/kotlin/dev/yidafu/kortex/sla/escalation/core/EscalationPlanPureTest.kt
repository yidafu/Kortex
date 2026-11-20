package dev.yidafu.kortex.sla.escalation.core

import dev.yidafu.kortex.sla.policy.domain.table.EscalationTargetSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTierSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTrigger
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/*
 * 升级链扫描纯判定矩阵（§5.1 S4 单测行——conditionMet 四型 / min-gap 链级覆盖 / repeat 三级缺省 /
 * RoundBudget；离库零依赖）。
 */
class EscalationPlanPureTest {
    private val now: OffsetDateTime = OffsetDateTime.of(2026, 11, 20, 10, 0, 0, 0, ZoneOffset.UTC)

    private fun tier(
        trigger: EscalationTrigger,
        action: String = "REMIND",
        threshold: String? = null,
        repeat: Int? = null,
    ) = EscalationTierSpec(
        triggerType = trigger,
        action = action,
        target = EscalationTargetSpec(dev.yidafu.kortex.sla.policy.domain.table.TargetType.ROLE, ref = "r1"),
        threshold = threshold,
        repeatIntervalMinutes = repeat,
    )

    // ============ conditionMet 四型 ============

    @Test
    fun `TTO_BREACH——越限标记在场命中，缺席不命中`() {
        assertTrue(
            EscalationPlanPure.conditionMet(
                tier(EscalationTrigger.TTO_BREACH),
                now,
                ttoBreach = true,
                ttrBreach = false,
                dwellAnchor = null,
            ),
        )
        assertFalse(
            EscalationPlanPure.conditionMet(
                tier(EscalationTrigger.TTO_BREACH),
                now,
                ttoBreach = false,
                ttrBreach = true,
                dwellAnchor = null,
            ),
        )
    }

    @Test
    fun `TTR_BREACH——投影越限标记命中`() {
        assertTrue(
            EscalationPlanPure.conditionMet(
                tier(EscalationTrigger.TTR_BREACH),
                now,
                ttoBreach = false,
                ttrBreach = true,
                dwellAnchor = null,
            ),
        )
        assertFalse(
            EscalationPlanPure.conditionMet(
                tier(EscalationTrigger.TTR_BREACH),
                now,
                ttoBreach = true,
                ttrBreach = false,
                dwellAnchor = null,
            ),
        )
    }

    @Test
    fun `DOC_DWELL——锚距 now 达阈值命中（自然时间口径），锚缺位与阈值不可解析不命中`() {
        val anchor = now.minusHours(3)
        assertTrue(EscalationPlanPure.conditionMet(tier(EscalationTrigger.DOC_DWELL, threshold = "PT2H"), now, false, false, anchor))
        assertFalse(EscalationPlanPure.conditionMet(tier(EscalationTrigger.DOC_DWELL, threshold = "PT4H"), now, false, false, anchor))
        assertFalse(EscalationPlanPure.conditionMet(tier(EscalationTrigger.DOC_DWELL, threshold = "PT2H"), now, false, false, null))
        assertFalse(EscalationPlanPure.conditionMet(tier(EscalationTrigger.DOC_DWELL, threshold = "not-iso"), now, false, false, anchor))
    }

    @Test
    fun `TASK_DWELL——同 DOC_DWELL 口径（任务起算锚）`() {
        val anchor = now.minusMinutes(10)
        assertTrue(EscalationPlanPure.conditionMet(tier(EscalationTrigger.TASK_DWELL, threshold = "PT9M"), now, false, false, anchor))
        assertFalse(EscalationPlanPure.conditionMet(tier(EscalationTrigger.TASK_DWELL, threshold = "PT11M"), now, false, false, anchor))
    }

    // ============ repeat 窗口三级缺省（§2.5.7-②） ============

    @Test
    fun `repeat 窗口——档位级首选`() {
        val window = EscalationPlanPure.repeatWindowStart("REMIND", 30, 60, 240, now, setOf("REMIND", "NOTIFY"))
        assertEquals(now.minusMinutes(30), window)
    }

    @Test
    fun `repeat 窗口——档位缺省链级（仅提醒类）`() {
        assertEquals(now.minusMinutes(60), EscalationPlanPure.repeatWindowStart("REMIND", null, 60, 240, now, setOf("REMIND", "NOTIFY")))
        // 非提醒类（AUTO_ASSIGN）恒幂等一次 = null 不限窗口——链级缺省不适用
        assertEquals(null, EscalationPlanPure.repeatWindowStart("AUTO_ASSIGN", null, 60, 240, now, setOf("REMIND", "NOTIFY")))
    }

    @Test
    fun `repeat 窗口——链级缺省平台键 240 末级`() {
        assertEquals(now.minusMinutes(240), EscalationPlanPure.repeatWindowStart("NOTIFY", null, null, 240, now, setOf("REMIND", "NOTIFY")))
    }

    // ============ min-gap 链级覆盖 + RoundBudget ============

    @Test
    fun `min-gap——链级覆盖优先于平台键缺省`() {
        assertEquals(30, EscalationPlanPure.chainMinGapMinutes(30, 15))
        assertEquals(15, EscalationPlanPure.chainMinGapMinutes(null, 15))
    }

    @Test
    fun `RoundBudget——预算耗尽即 exhausted，consume 不越零`() {
        val budget = RoundBudget(2)
        assertFalse(budget.exhausted)
        budget.consume()
        budget.consume()
        assertTrue(budget.exhausted)
        budget.consume()
        assertTrue(budget.exhausted)
    }
}
