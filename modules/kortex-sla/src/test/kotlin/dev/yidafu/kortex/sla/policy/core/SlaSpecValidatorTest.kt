package dev.yidafu.kortex.sla.policy.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.sla.policy.domain.table.ClockType
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTargetSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTierSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTiers
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTrigger
import dev.yidafu.kortex.sla.policy.domain.table.SlaClockSpec
import dev.yidafu.kortex.sla.policy.domain.table.SlaPauseSpec
import dev.yidafu.kortex.sla.policy.domain.table.TargetType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/*
 * 值域校验逐码（§5.1 S1 单测行）：SlaSpecValidator 分侧（TTO 拒 ABSOLUTE / TTR 拒 AT /
 * DURATION 缺时长 / AT 非 HH:mm / 键格式 / pause.suspended=false 毒化拒）+
 * EscalationSpecCodec（档位空 / 超 20 / Dwell 缺阈值 / 动作键值域 / SUPERVISOR level /
 * repeat ≥1）——422/42278 逐码对齐。
 */
class SlaSpecValidatorTest {
    private val ttoOk = SlaClockSpec(ClockType.DURATION, duration = "PT2H")
    private val ttoAtOk = SlaClockSpec(ClockType.AT, at = "09:30")
    private val ttrOk = SlaClockSpec(ClockType.ABSOLUTE)
    private val pauseOk = SlaPauseSpec(suspended = true, delegate = false, waiting = false)

    private fun cmd(
        slaKey: String = "policy-a",
        name: String = "策略A",
        tto: SlaClockSpec = ttoOk,
        ttr: SlaClockSpec = ttrOk,
        pause: SlaPauseSpec = pauseOk,
        action: String = "REMIND",
    ) = SlaPolicyUpsertCommand(slaKey, name, true, tto, ttr, null, pause, action, null, null, null)

    private fun invalid(block: () -> Unit): KortexException = assertFailsWith<KortexException> { block() }

    @Test
    fun `键格式——合法形态与非法形态 422`() {
        SlaSpecValidator.normalized(cmd(slaKey = "aB1._-x9"))
        val bad = invalid { SlaSpecValidator.normalized(cmd(slaKey = "-leading")) }
        assertEquals(42201, bad.errorCode.code)
        assertEquals(ErrorCodes.VALIDATION_FAILED.code, bad.errorCode.code)
        assertEquals(42201, invalid { SlaSpecValidator.normalized(cmd(slaKey = "有空格")) }.errorCode.code)
        assertEquals(42201, invalid { SlaSpecValidator.normalized(cmd(slaKey = "")) }.errorCode.code)
    }

    @Test
    fun `TTO 分侧——DURATION 缺时长与 AT 非法时刻与 ABSOLUTE 拒`() {
        assertEquals(42201, invalid { SlaSpecValidator.validateTto(SlaClockSpec(ClockType.DURATION)) }.errorCode.code)
        assertEquals(42201, invalid { SlaSpecValidator.validateTto(SlaClockSpec(ClockType.AT, at = "9:30")) }.errorCode.code)
        assertEquals(42201, invalid { SlaSpecValidator.validateTto(SlaClockSpec(ClockType.ABSOLUTE)) }.errorCode.code)
        SlaSpecValidator.validateTto(ttoOk)
        SlaSpecValidator.validateTto(ttoAtOk)
    }

    @Test
    fun `TTR 分侧——AT 拒与 DURATION 缺时长拒与 ABSOLUTE 放行`() {
        assertEquals(42201, invalid { SlaSpecValidator.validateTtr(SlaClockSpec(ClockType.AT, at = "09:30")) }.errorCode.code)
        assertEquals(42201, invalid { SlaSpecValidator.validateTtr(SlaClockSpec(ClockType.DURATION)) }.errorCode.code)
        SlaSpecValidator.validateTtr(ttrOk)
        SlaSpecValidator.validateTtr(SlaClockSpec(ClockType.DURATION, duration = "PT1H"))
    }

    @Test
    fun `暂停毒化——suspended false 构造期即拒与动作值域`() {
        // 载体 init require = 构造/解码双门的第一道（false 载荷进不到服务层——422 校验在 decode 侧收口）
        assertFailsWith<IllegalArgumentException> { SlaPauseSpec(suspended = false) }
        SlaSpecValidator.validatePause(SlaPauseSpec())
        assertEquals(42201, invalid { SlaSpecValidator.validateBreachAction("AUTO_DELETE") }.errorCode.code)
        SlaSpecValidator.validateBreachAction("ESCALATION")
    }

    @Test
    fun `normalized——escalationKey 空白归一 null 与名字非空`() {
        assertNull(SlaSpecValidator.normalized(cmd().copy(escalationKey = "  ")).escalationKey)
        assertEquals("k1", SlaSpecValidator.normalized(cmd().copy(escalationKey = " k1 ")).escalationKey)
        assertEquals(42201, invalid { SlaSpecValidator.normalized(cmd(name = " ")) }.errorCode.code)
    }
}

class EscalationSpecCodecTest {
    private fun tier(
        trigger: EscalationTrigger = EscalationTrigger.TTR_BREACH,
        action: String = "REMIND",
        target: EscalationTargetSpec =
            EscalationTargetSpec(TargetType.SUPERVISOR, level = 1),
        threshold: String? = null,
        repeat: Int? = null,
    ) = EscalationTierSpec(trigger, action, target, threshold, null, repeat)

    private fun tiers(vararg items: EscalationTierSpec) = EscalationTiers(items.toList())

    private fun invalid(block: () -> Unit): KortexException = assertFailsWith<KortexException> { block() }

    @Test
    fun `档位数量——空列表与超 20 拒 42278`() {
        assertEquals(42278, invalid { EscalationSpecCodec.validate(tiers()) }.errorCode.code)
        val over = (0..20).map { tier() }
        assertEquals(42278, invalid { EscalationSpecCodec.validate(EscalationTiers(over)) }.errorCode.code)
        EscalationSpecCodec.validate(tiers(tier()))
    }

    @Test
    fun `Dwell 阈值——必填且可解析 ISO-8601`() {
        assertEquals(
            42278,
            invalid {
                EscalationSpecCodec.validate(tiers(tier(trigger = EscalationTrigger.DOC_DWELL)))
            }.errorCode.code,
        )
        assertEquals(
            42278,
            invalid {
                EscalationSpecCodec.validate(
                    tiers(tier(trigger = EscalationTrigger.TASK_DWELL, threshold = "not-duration")),
                )
            }.errorCode.code,
        )
        EscalationSpecCodec.validate(tiers(tier(trigger = EscalationTrigger.DOC_DWELL, threshold = "PT4H")))
    }

    @Test
    fun `动作键值域——内置七键与小写插件放行、其余拒`() {
        assertEquals(42278, invalid { EscalationSpecCodec.validateAction("AUTO_DELETE") }.errorCode.code)
        assertEquals(42278, invalid { EscalationSpecCodec.validateAction("auto delete") }.errorCode.code)
        for (action in EscalationSpecCodec.builtinActions) EscalationSpecCodec.validateAction(action)
        EscalationSpecCodec.validateAction("auto-assign-plugin")
    }

    @Test
    fun `目标规格——ROLE 与 ORG 缺 ref 拒、SUPERVISOR level 必须 ≥1`() {
        assertEquals(
            42278,
            invalid { EscalationSpecCodec.validate(tiers(tier(target = EscalationTargetSpec(TargetType.ROLE)))) }.errorCode.code,
        )
        assertEquals(
            42278,
            invalid { EscalationSpecCodec.validate(tiers(tier(target = EscalationTargetSpec(TargetType.SUPERVISOR)))) }.errorCode.code,
        )
        assertEquals(
            42278,
            invalid {
                EscalationSpecCodec.validate(
                    tiers(tier(target = EscalationTargetSpec(TargetType.SUPERVISOR, level = 0))),
                )
            }.errorCode.code,
        )
        EscalationSpecCodec.validate(tiers(tier(target = EscalationTargetSpec(TargetType.ROLE, ref = "r1"))))
        EscalationSpecCodec.validate(
            tiers(tier(target = EscalationTargetSpec(TargetType.COMPANY_DISPATCH_CENTER))),
        )
    }

    @Test
    fun `repeat 间隔——必须 ≥1`() {
        assertEquals(42278, invalid { EscalationSpecCodec.validate(tiers(tier(repeat = 0))) }.errorCode.code)
        EscalationSpecCodec.validate(tiers(tier(repeat = 5)))
    }
}
