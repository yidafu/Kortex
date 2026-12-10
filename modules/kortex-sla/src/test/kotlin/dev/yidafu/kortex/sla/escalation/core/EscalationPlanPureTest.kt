package dev.yidafu.kortex.sla.escalation.core

import dev.yidafu.kortex.sla.policy.domain.table.EscalationTargetSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTierSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTrigger
import dev.yidafu.kortex.sla.policy.domain.table.TargetType
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import java.time.ZoneOffset

/*
 * 升级链扫描纯判定矩阵（S4 单测行——conditionMet 四型 / min-gap 链级覆盖 / repeat 三级缺省 /
 * RoundBudget；离库零依赖）。
 */
class EscalationPlanPureTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val now: OffsetDateTime = OffsetDateTime.of(2026, 11, 20, 10, 0, 0, 0, ZoneOffset.UTC)

        fun tier(
            trigger: EscalationTrigger,
            action: String = "REMIND",
            threshold: String? = null,
            repeat: Int? = null,
        ) = EscalationTierSpec(
            triggerType = trigger,
            action = action,
            target = EscalationTargetSpec(TargetType.ROLE, ref = "r1"),
            threshold = threshold,
            repeatIntervalMinutes = repeat,
        )

        // ============ conditionMet 四型 ============

        test("TTO_BREACH——越限标记在场命中，缺席不命中") {
            EscalationPlanPure
                .conditionMet(
                    tier(EscalationTrigger.TTO_BREACH),
                    now,
                    ttoBreach = true,
                    ttrBreach = false,
                    dwellAnchor = null,
                ).shouldBeTrue()
            EscalationPlanPure
                .conditionMet(
                    tier(EscalationTrigger.TTO_BREACH),
                    now,
                    ttoBreach = false,
                    ttrBreach = true,
                    dwellAnchor = null,
                ).shouldBeFalse()
        }

        test("TTR_BREACH——投影越限标记命中") {
            EscalationPlanPure
                .conditionMet(
                    tier(EscalationTrigger.TTR_BREACH),
                    now,
                    ttoBreach = false,
                    ttrBreach = true,
                    dwellAnchor = null,
                ).shouldBeTrue()
            EscalationPlanPure
                .conditionMet(
                    tier(EscalationTrigger.TTR_BREACH),
                    now,
                    ttoBreach = true,
                    ttrBreach = false,
                    dwellAnchor = null,
                ).shouldBeFalse()
        }

        test("DOC_DWELL——锚距 now 达阈值命中（自然时间口径），锚缺位与阈值不可解析不命中") {
            val anchor = now.minusHours(3)
            EscalationPlanPure.conditionMet(tier(EscalationTrigger.DOC_DWELL, threshold = "PT2H"), now, false, false, anchor) shouldBe true
            EscalationPlanPure.conditionMet(tier(EscalationTrigger.DOC_DWELL, threshold = "PT4H"), now, false, false, anchor) shouldBe false
            EscalationPlanPure.conditionMet(tier(EscalationTrigger.DOC_DWELL, threshold = "PT2H"), now, false, false, null) shouldBe false
            EscalationPlanPure.conditionMet(tier(EscalationTrigger.DOC_DWELL, threshold = "not-iso"), now, false, false, anchor) shouldBe
                false
        }

        test("TASK_DWELL——同 DOC_DWELL 口径（任务起算锚）") {
            val anchor = now.minusMinutes(10)
            EscalationPlanPure.conditionMet(tier(EscalationTrigger.TASK_DWELL, threshold = "PT9M"), now, false, false, anchor) shouldBe true
            EscalationPlanPure.conditionMet(tier(EscalationTrigger.TASK_DWELL, threshold = "PT11M"), now, false, false, anchor) shouldBe
                false
        }

        // ============ repeat 窗口三级缺省 ============

        test("repeat 窗口——档位级首选") {
            val window = EscalationPlanPure.repeatWindowStart("REMIND", 30, 60, 240, now, setOf("REMIND", "NOTIFY"))
            window shouldBe now.minusMinutes(30)
        }

        test("repeat 窗口——档位缺省链级（仅提醒类）") {
            EscalationPlanPure.repeatWindowStart("REMIND", null, 60, 240, now, setOf("REMIND", "NOTIFY")) shouldBe now.minusMinutes(60)
            // 非提醒类（AUTO_ASSIGN）恒幂等一次 = null 不限窗口——链级缺省不适用
            EscalationPlanPure
                .repeatWindowStart("AUTO_ASSIGN", null, 60, 240, now, setOf("REMIND", "NOTIFY")) shouldBe null
        }

        test("repeat 窗口——链级缺省平台键 240 末级") {
            EscalationPlanPure.repeatWindowStart("NOTIFY", null, null, 240, now, setOf("REMIND", "NOTIFY")) shouldBe now.minusMinutes(240)
        }

        // ============ min-gap 链级覆盖 + RoundBudget ============

        test("min-gap——链级覆盖优先于平台键缺省") {
            EscalationPlanPure.chainMinGapMinutes(30, 15) shouldBe 30
            EscalationPlanPure.chainMinGapMinutes(null, 15) shouldBe 15
        }

        test("RoundBudget——预算耗尽即 exhausted，consume 不越零") {
            val budget = RoundBudget(2)
            budget.exhausted.shouldBeFalse()
            budget.consume()
            budget.consume()
            budget.exhausted.shouldBeTrue()
            budget.consume()
            budget.exhausted.shouldBeTrue()
        }
    })
