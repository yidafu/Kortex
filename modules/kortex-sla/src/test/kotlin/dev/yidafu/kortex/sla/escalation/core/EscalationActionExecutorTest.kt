package dev.yidafu.kortex.sla.escalation.core

import dev.yidafu.kortex.sla.api.SlaActionOutcome
import dev.yidafu.kortex.sla.api.SlaDocumentActionPort
import dev.yidafu.kortex.sla.core.SlaEvent
import dev.yidafu.kortex.sla.core.SlaEventPublisher
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationObjectType
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTargetSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTierSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTrigger
import dev.yidafu.kortex.sla.policy.domain.table.TargetType
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonPrimitive
import org.springframework.beans.factory.ObjectProvider

/*
 * 档位动作路由矩阵（S4 单测行——内置键分派 / CHANGE_PRIORITY 缺省 URGENT 与超长 / 插件键
 * REMIND 兜底 / 端口缺位 SKIPPED 降级；事件面 escalation.tier.fired 载荷断言）。
 */
class EscalationActionExecutorTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val now = OffsetDateTime.of(2026, 11, 20, 10, 0, 0, 0, ZoneOffset.UTC)

        fun provider(value: Any?): ObjectProvider<SlaDocumentActionPort> =
            object : ObjectProvider<SlaDocumentActionPort> {
                override fun getObject(): SlaDocumentActionPort = value as SlaDocumentActionPort

                override fun getIfAvailable(): SlaDocumentActionPort? = value as SlaDocumentActionPort?

                override fun getIfUnique(): SlaDocumentActionPort? = value as SlaDocumentActionPort?
            }

        fun ctx(
            action: String,
            targets: List<String> = emptyList(),
            actionParams: Map<String, String>? = null,
            tier: EscalationTierSpec =
                EscalationTierSpec(
                    triggerType = EscalationTrigger.TTR_BREACH,
                    action = action,
                    target = EscalationTargetSpec(TargetType.ROLE, ref = "r1"),
                    actionParams = actionParams,
                ),
        ) = EscalationActionContext(
            escalationKey = "chain-1",
            objectType = EscalationObjectType.DOC,
            objectKey = "BK-1",
            businessKey = "BK-1",
            tierIndex = 0,
            tier = tier,
            subject = "u1",
            initiator = "u0",
            targets = targets,
            executedAt = now,
        )

        test("REMIND 与 NOTIFY——tier fired 事件发射且载荷携档位面") {
            val publisher = RecordingPublisher()
            val executor = EscalationActionExecutor(publisher, provider(null))
            for (action in listOf("REMIND", "NOTIFY")) {
                val outcome = executor.execute(ctx(action, targets = listOf("t1")))
                val success = withClue(action) { outcome.shouldBeInstanceOf<TierOutcome.Success>() }
                success.targets shouldBe listOf("t1")
            }
            publisher.events.size shouldBe 2
            publisher.events.map { (it.payload["action"] as JsonPrimitive).content } shouldBe listOf("REMIND", "NOTIFY")
            for (event in publisher.events) {
                event.eventType shouldBe "escalation.tier.fired"
                event.businessKey shouldBe "BK-1"
            }
        }

        test("MANUAL_QUEUE——事件面发射（决策行落位随分派域调度中心批挂账注记）") {
            val publisher = RecordingPublisher()
            val executor = EscalationActionExecutor(publisher, provider(null))
            val outcome = executor.execute(ctx("MANUAL_QUEUE", targets = listOf("q1")))
            outcome.shouldBeInstanceOf<TierOutcome.Success>()
            publisher.events.size shouldBe 1
            (publisher.events[0].payload["action"] as JsonPrimitive).content shouldBe "MANUAL_QUEUE"
        }

        test("AUTO_ASSIGN——端口在场走结果面（Success 与 Skipped 透传）") {
            val port = FakeActionPort()
            val publisher = RecordingPublisher()
            val executor = EscalationActionExecutor(publisher, provider(port))
            val ok = executor.execute(ctx("AUTO_ASSIGN", targets = listOf("h1")))
            (ok is TierOutcome.Success && ok.targets == listOf("h1")) shouldBe true
            port.assignCalls shouldBe listOf("BK-1")
            port.autoAssignOutcome = SlaActionOutcome.Skipped("已签收不自动改派")
            val skipped = executor.execute(ctx("AUTO_ASSIGN"))
            (skipped is TierOutcome.Skipped && skipped.reason.contains("已签收")) shouldBe true
        }

        test("AUTO_ASSIGN 端口缺位——SKIPPED 降级注记（域独立运行谱）") {
            val executor = EscalationActionExecutor(RecordingPublisher(), provider(null))
            val outcome = executor.execute(ctx("AUTO_ASSIGN"))
            (outcome is TierOutcome.Skipped && outcome.reason.contains("端口缺位")) shouldBe true
        }

        test("CHANGE_PRIORITY——actionParams 缺省 URGENT、超长 ≤16 拒、端口写回") {
            val port = FakeActionPort()
            val executor = EscalationActionExecutor(RecordingPublisher(), provider(port))
            executor.execute(ctx("CHANGE_PRIORITY")) // 缺省 URGENT
            port.priorities shouldBe listOf("URGENT")
            executor.execute(ctx("CHANGE_PRIORITY", actionParams = mapOf("priority" to "HIGH")))
            port.priorities.last() shouldBe "HIGH"
            val overlong = executor.execute(ctx("CHANGE_PRIORITY", actionParams = mapOf("priority" to "X".repeat(17))))
            overlong.shouldBeInstanceOf<TierOutcome.Skipped>()
            port.priorities.last() shouldBe "HIGH" // 超长未触达端口
        }

        test("RECALL_REDISPATCH——候选刷新结果透传") {
            val port = FakeActionPort()
            val executor = EscalationActionExecutor(RecordingPublisher(), provider(port))
            val outcome = executor.execute(ctx("RECALL_REDISPATCH"))
            (outcome is TierOutcome.Success && outcome.targets == listOf("c1", "c2")) shouldBe true
        }

        test("AUTO_APPROVE 与 AUTO_REJECT——执行器缺位供给恒 SKIPPED（缺位即跳过裁定）") {
            val executor = EscalationActionExecutor(RecordingPublisher(), provider(null))
            executor.execute(ctx("AUTO_APPROVE")).shouldBeInstanceOf<TierOutcome.Skipped>()
            executor.execute(ctx("AUTO_REJECT")).shouldBeInstanceOf<TierOutcome.Skipped>()
        }

        test("插件键——未知键按 REMIND 兜底 + 告警（D16 同口径）") {
            val publisher = RecordingPublisher()
            val executor = EscalationActionExecutor(publisher, provider(null))
            val outcome = executor.execute(ctx("my-plugin-action"))
            outcome.shouldBeInstanceOf<TierOutcome.Success>()
            publisher.events.size shouldBe 1
            (publisher.events[0].payload["action"] as JsonPrimitive).content shouldBe "REMIND"
        }
    })

private class RecordingPublisher : SlaEventPublisher {
    val events = mutableListOf<SlaEvent>()

    override fun publish(event: SlaEvent) {
        events.add(event)
    }
}

private class FakeActionPort : SlaDocumentActionPort {
    var autoAssignOutcome: SlaActionOutcome = SlaActionOutcome.Success(listOf("h1"), null)
    var recallOutcome: SlaActionOutcome = SlaActionOutcome.Success(listOf("c1", "c2"), null)
    var priorityOutcome: SlaActionOutcome = SlaActionOutcome.Success(emptyList(), "priority=HIGH")
    val priorities = mutableListOf<String>()
    val assignCalls = mutableListOf<String>()

    override fun autoAssign(
        businessKey: String,
        actor: String,
    ): SlaActionOutcome {
        assignCalls.add(businessKey)
        return autoAssignOutcome
    }

    override fun recallRedispatch(
        businessKey: String,
        actor: String,
    ): SlaActionOutcome = recallOutcome

    override fun changePriority(
        businessKey: String,
        priority: String,
        actor: String,
    ): SlaActionOutcome {
        priorities.add(priority)
        return priorityOutcome
    }
}
