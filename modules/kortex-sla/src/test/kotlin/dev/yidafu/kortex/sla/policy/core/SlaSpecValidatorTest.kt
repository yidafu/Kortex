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
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

/*
 * 值域校验逐码（S1 单测行）：SlaSpecValidator 分侧（TTO 拒 ABSOLUTE / TTR 拒 AT /
 * DURATION 缺时长 / AT 非 HH:mm / 键格式 / pause.suspended=false 毒化拒）+
 * EscalationSpecCodec（档位空 / 超 20 / Dwell 缺阈值 / 动作键值域 / SUPERVISOR level /
 * repeat ≥1）——422/42278 逐码对齐。
 */
class SlaSpecValidatorTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val ttoOk = SlaClockSpec(ClockType.DURATION, duration = "PT2H")
        val ttoAtOk = SlaClockSpec(ClockType.AT, at = "09:30")
        val ttrOk = SlaClockSpec(ClockType.ABSOLUTE)
        val pauseOk = SlaPauseSpec(suspended = true, delegate = false, waiting = false)

        fun cmd(
            slaKey: String = "policy-a",
            name: String = "策略A",
            tto: SlaClockSpec = ttoOk,
            ttr: SlaClockSpec = ttrOk,
            pause: SlaPauseSpec = pauseOk,
            action: String = "REMIND",
        ) = SlaPolicyUpsertCommand(slaKey, name, true, tto, ttr, null, pause, action, null, null, null)

        fun invalid(block: () -> Unit): KortexException = shouldThrow<KortexException> { block() }

        test("键格式——合法形态与非法形态 422") {
            SlaSpecValidator.normalized(cmd(slaKey = "aB1._-x9"))
            val bad = invalid { SlaSpecValidator.normalized(cmd(slaKey = "-leading")) }
            bad.errorCode.code shouldBe 42201
            bad.errorCode.code shouldBe ErrorCodes.VALIDATION_FAILED.code
            invalid { SlaSpecValidator.normalized(cmd(slaKey = "有空格")) }.errorCode.code shouldBe 42201
            invalid { SlaSpecValidator.normalized(cmd(slaKey = "")) }.errorCode.code shouldBe 42201
        }

        test("TTO 分侧——DURATION 缺时长与 AT 非法时刻与 ABSOLUTE 拒") {
            invalid { SlaSpecValidator.validateTto(SlaClockSpec(ClockType.DURATION)) }.errorCode.code shouldBe 42201
            invalid { SlaSpecValidator.validateTto(SlaClockSpec(ClockType.AT, at = "9:30")) }.errorCode.code shouldBe 42201
            invalid { SlaSpecValidator.validateTto(SlaClockSpec(ClockType.ABSOLUTE)) }.errorCode.code shouldBe 42201
            SlaSpecValidator.validateTto(ttoOk)
            SlaSpecValidator.validateTto(ttoAtOk)
        }

        test("TTR 分侧——AT 拒与 DURATION 缺时长拒与 ABSOLUTE 放行") {
            invalid { SlaSpecValidator.validateTtr(SlaClockSpec(ClockType.AT, at = "09:30")) }.errorCode.code shouldBe 42201
            invalid { SlaSpecValidator.validateTtr(SlaClockSpec(ClockType.DURATION)) }.errorCode.code shouldBe 42201
            SlaSpecValidator.validateTtr(ttrOk)
            SlaSpecValidator.validateTtr(SlaClockSpec(ClockType.DURATION, duration = "PT1H"))
        }

        test("暂停毒化——suspended false 构造期即拒与动作值域") {
            // 载体 init require = 构造/解码双门的第一道（false 载荷进不到服务层——422 校验在 decode 侧收口）。
            // 钉文案不只钉类型：IllegalArgumentException 是本仓 require 族通用型，不钉串则任一 require 崩掉都算过
            // （抛出点 = CarrierTypes.kt:30）。
            val poison = shouldThrow<IllegalArgumentException> { SlaPauseSpec(suspended = false) }
            poison.message shouldBe "pause.suspended 恒 true（实例挂起恒暂停）"
            SlaSpecValidator.validatePause(SlaPauseSpec())
            invalid { SlaSpecValidator.validateBreachAction("AUTO_DELETE") }.errorCode.code shouldBe 42201
            SlaSpecValidator.validateBreachAction("ESCALATION")
        }

        test("normalized——escalationKey 空白归一 null 与名字非空") {
            SlaSpecValidator.normalized(cmd().copy(escalationKey = "  ")).escalationKey.shouldBeNull()
            SlaSpecValidator.normalized(cmd().copy(escalationKey = " k1 ")).escalationKey shouldBe "k1"
            invalid { SlaSpecValidator.normalized(cmd(name = " ")) }.errorCode.code shouldBe 42201
        }
    })

class EscalationSpecCodecTest :
    FunSpec({
        fun tier(
            trigger: EscalationTrigger = EscalationTrigger.TTR_BREACH,
            action: String = "REMIND",
            target: EscalationTargetSpec =
                EscalationTargetSpec(TargetType.SUPERVISOR, level = 1),
            threshold: String? = null,
            repeat: Int? = null,
        ) = EscalationTierSpec(trigger, action, target, threshold, null, repeat)

        fun tiers(vararg items: EscalationTierSpec) = EscalationTiers(items.toList())

        fun invalid(block: () -> Unit): KortexException = shouldThrow<KortexException> { block() }

        test("档位数量——空列表与超 20 拒 42278") {
            invalid { EscalationSpecCodec.validate(tiers()) }.errorCode.code shouldBe 42278
            val over = (0..20).map { tier() }
            invalid { EscalationSpecCodec.validate(EscalationTiers(over)) }.errorCode.code shouldBe 42278
            EscalationSpecCodec.validate(tiers(tier()))
        }

        test("Dwell 阈值——必填且可解析 ISO-8601") {
            invalid {
                EscalationSpecCodec.validate(tiers(tier(trigger = EscalationTrigger.DOC_DWELL)))
            }.errorCode.code shouldBe 42278
            invalid {
                EscalationSpecCodec.validate(
                    tiers(tier(trigger = EscalationTrigger.TASK_DWELL, threshold = "not-duration")),
                )
            }.errorCode.code shouldBe 42278
            EscalationSpecCodec.validate(tiers(tier(trigger = EscalationTrigger.DOC_DWELL, threshold = "PT4H")))
        }

        test("动作键值域——内置七键与小写插件放行、其余拒") {
            invalid { EscalationSpecCodec.validateAction("AUTO_DELETE") }.errorCode.code shouldBe 42278
            invalid { EscalationSpecCodec.validateAction("auto delete") }.errorCode.code shouldBe 42278
            for (action in EscalationSpecCodec.builtinActions) EscalationSpecCodec.validateAction(action)
            EscalationSpecCodec.validateAction("auto-assign-plugin")
        }

        test("目标规格——ROLE 与 ORG 缺 ref 拒、SUPERVISOR level 必须 ≥1") {
            invalid {
                EscalationSpecCodec.validate(tiers(tier(target = EscalationTargetSpec(TargetType.ROLE))))
            }.errorCode.code shouldBe 42278
            invalid {
                EscalationSpecCodec.validate(tiers(tier(target = EscalationTargetSpec(TargetType.SUPERVISOR))))
            }.errorCode.code shouldBe 42278
            invalid {
                EscalationSpecCodec.validate(
                    tiers(tier(target = EscalationTargetSpec(TargetType.SUPERVISOR, level = 0))),
                )
            }.errorCode.code shouldBe 42278
            EscalationSpecCodec.validate(tiers(tier(target = EscalationTargetSpec(TargetType.ROLE, ref = "r1"))))
            EscalationSpecCodec.validate(
                tiers(tier(target = EscalationTargetSpec(TargetType.COMPANY_DISPATCH_CENTER))),
            )
        }

        test("repeat 间隔——必须 ≥1") {
            invalid { EscalationSpecCodec.validate(tiers(tier(repeat = 0))) }.errorCode.code shouldBe 42278
            EscalationSpecCodec.validate(tiers(tier(repeat = 5)))
        }
    })
