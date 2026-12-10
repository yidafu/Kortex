package dev.yidafu.kortex.message

import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.DispatchEvents
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.MessageEvents
import dev.yidafu.kortex.message.core.MessageErrorCodes
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.datetime.Instant

/*
 * message.api 手写契约包行为单测（KEvent 命名约定校验 = 原仓 MessageContracts.kt:33 承接；
 * MessageEvents 注册表完整性 + dispatch 同源引用——N2「注册表 ↔ 实发」对账断言的先行底稿）。
 */
class MessageApiContractTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("eventType 小写点分合法") {
            // 旧实现只构造三个 KEvent、零断言（靠「构造不抛」通过）；现在逐项读回 wire 值。
            val single = KEvent(eventId = "e1", eventType = "task.created", occurredAt = INSTANT)
            val bare = KEvent(eventId = "e2", eventType = "a", occurredAt = INSTANT)
            val dotted = KEvent(eventId = "e3", eventType = "wo.sla.overdue", occurredAt = INSTANT)
            single.eventType shouldBe "task.created"
            single.eventId shouldBe "e1"
            bare.eventType shouldBe "a"
            dotted.eventType shouldBe "wo.sla.overdue"
            dotted.occurredAt shouldBe INSTANT
        }

        test("eventType 禁连字符与大写") {
            listOf("task-created", "Task.Created", "task..created").forEach { bad ->
                val ex =
                    shouldThrow<IllegalArgumentException> {
                        KEvent(eventId = "e1", eventType = bad, occurredAt = INSTANT)
                    }
                withClue("异常须说明命名约定：${ex.message}") {
                    ex.message.orEmpty().shouldContain("小写点分")
                }
                withClue("异常须回显非法 eventType：$bad") {
                    ex.message.orEmpty().shouldContain(bad)
                }
            }
        }

        test("dispatch 三事件同源引用防字符串漂移（原仓 11-10 缺口清偿）") {
            MessageEvents.DISPATCH_COMPLETED shouldBe DispatchEvents.COMPLETED
            MessageEvents.DISPATCH_CC shouldBe DispatchEvents.CC
            MessageEvents.DISPATCH_REASSIGNED shouldBe DispatchEvents.REASSIGNED
        }

        test("注册表全集与常量逐项一致") {
            // 期望值 = wire 词表字面量，与生产常量解耦——漏登记 / 值漂移 / 误加前缀都会红。
            // 旧断言 `ALL.size == ALL.distinct().size` 对 Set 恒真，什么都没测到。
            MessageEvents.ALL shouldBe
                setOf(
                    "document.created",
                    "document.concluded",
                    "dispatch.completed",
                    "dispatch.cc",
                    "dispatch.reassigned",
                    "workorder.deadline.urge",
                    "workorder.overdue",
                    "sla.tto.breach",
                    "sla.ttr.breach",
                    "sla.response.breach",
                    "escalation.tier.fired",
                    "task.urged",
                    "extension.request.pending",
                    "extension.request.result",
                    "duty.handover.created",
                    "duty.handover.signed",
                    "duty.handover.refused",
                    "duty.handover.overdue",
                    "roster.period.published",
                    "roster.period.unpublished",
                    "roster.entry.declined",
                    "form.published",
                    "form.disabled",
                    "form.enabled",
                    "form.widget.changed",
                    "ddl.changed",
                    "task.created",
                    "task.claimed",
                    "task.completed",
                    "task.reassigned",
                    "task.delegated",
                    "task.add.signed",
                    "task.cc",
                    "task.timeout",
                )
            MessageEvents.ALL.forEach { wire ->
                wire.matches(Regex("^[a-z0-9]+(\\.[a-z0-9]+)*$")) shouldBe true
            }
        }

        test("不迁移词表不在注册表（显式留痕防复活漏判）") {
            val notMigrated =
                setOf(
                    "process.terminated",
                    "instance.suspended",
                    "instance.resumed",
                    "process.rejected",
                    "process.recalled",
                    "dispatch.changed",
                    "shift.request.status.changed",
                )
            notMigrated.forEach { wire ->
                withClue("不迁移值 $wire 不得登记") { (wire in MessageEvents.ALL) shouldBe false }
            }
        }

        test("错误码段位表——管理面七码值与名双继承（与段位登记同源）") {
            val codes = MessageErrorCodes
            codes.MSG_RULE_NOT_FOUND.code shouldBe 40403
            codes.MSG_RULE_NOT_FOUND.messageKey shouldBe "MSG_RULE_NOT_FOUND"
            codes.MSG_TEMPLATE_NOT_FOUND.code shouldBe 40404
            codes.MSG_CHANNEL_NOT_FOUND.code shouldBe 40405
            codes.NOTIFICATION_NOT_FOUND.code shouldBe 40406
            codes.MSG_RULE_KEY_CONFLICT.code shouldBe 40970
            codes.MSG_TEMPLATE_PUBLISHED_IMMUTABLE.code shouldBe 40971
            codes.MSG_RULE_NOT_PUBLISHED.code shouldBe 40972
            codes.MSG_INVALID_RECIPIENT_RULE.code shouldBe 42220
        }

        test("错误码段位表——N3 N4 消费面三码 40407 40408 40973 既有码位兑现") {
            val codes = MessageErrorCodes
            codes.MSG_DEAD_LETTER_NOT_FOUND.code shouldBe 40407
            codes.MSG_DEAD_LETTER_NOT_FOUND.messageKey shouldBe "MSG_DEAD_LETTER_NOT_FOUND"
            codes.MSG_AUDIT_MESSAGE_NOT_FOUND.code shouldBe 40408
            codes.MSG_AUDIT_MESSAGE_NOT_FOUND.messageKey shouldBe "MSG_AUDIT_MESSAGE_NOT_FOUND"
            codes.MSG_DEAD_LETTER_ALREADY_HANDLED.code shouldBe 40973
            codes.MSG_DEAD_LETTER_ALREADY_HANDLED.messageKey shouldBe "MSG_DEAD_LETTER_ALREADY_HANDLED"
        }

        test("scope 三键与可空载荷默认形态") {
            val event = KEvent(eventId = "e1", eventType = "task.created", occurredAt = INSTANT)
            event.scope shouldBe KEventScope()
            event.payload.shouldBeNull()
            event.actor.shouldBeNull()
            val full =
                KEvent(
                    eventId = "e2",
                    eventType = "task.created",
                    occurredAt = INSTANT,
                    actor = ActorSnapshot(username = "sys:scan"),
                    traceId = "t-1",
                    scope = KEventScope(businessKey = "WO-1", formKey = "wo_alarm", taskId = "task-9"),
                )
            full.actor?.username shouldBe "sys:scan"
            full.scope.businessKey shouldBe "WO-1"
            full.scope.taskId shouldBe "task-9"
        }
    })

private val INSTANT = Instant.fromEpochMilliseconds(1_762_000_000_000)
