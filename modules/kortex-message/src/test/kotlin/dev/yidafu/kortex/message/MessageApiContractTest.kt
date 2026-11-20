package dev.yidafu.kortex.message

import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.DispatchEvents
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.MessageEvents
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.Instant

/*
 * message.api 手写契约包行为单测（KEvent 命名约定校验 = 原仓 MessageContracts.kt:33 承接；
 * MessageEvents 注册表完整性 + dispatch 同源引用——N2「注册表 ↔ 实发」对账断言的先行底稿 §6-3）。
 */
class MessageApiContractTest {
    @Test
    fun `eventType 小写点分合法`() {
        // 旧实现只构造三个 KEvent、零断言（靠「构造不抛」通过）；现在逐项读回 wire 值。
        val single = KEvent(eventId = "e1", eventType = "task.created", occurredAt = INSTANT)
        val bare = KEvent(eventId = "e2", eventType = "a", occurredAt = INSTANT)
        val dotted = KEvent(eventId = "e3", eventType = "wo.sla.overdue", occurredAt = INSTANT)
        assertEquals("task.created", single.eventType)
        assertEquals("e1", single.eventId)
        assertEquals("a", bare.eventType)
        assertEquals("wo.sla.overdue", dotted.eventType)
        assertEquals(INSTANT, dotted.occurredAt)
    }

    @Test
    fun `eventType 禁连字符与大写`() {
        listOf("task-created", "Task.Created", "task..created").forEach { bad ->
            val ex =
                assertFailsWith<IllegalArgumentException> {
                    KEvent(eventId = "e1", eventType = bad, occurredAt = INSTANT)
                }
            assertTrue(ex.message.orEmpty().contains("小写点分"), "异常须说明命名约定：${ex.message}")
            assertTrue(ex.message.orEmpty().contains(bad), "异常须回显非法 eventType：$bad")
        }
    }

    @Test
    fun `dispatch 三事件同源引用防字符串漂移（原仓 11-10 缺口清偿）`() {
        assertEquals(DispatchEvents.COMPLETED, MessageEvents.DISPATCH_COMPLETED)
        assertEquals(DispatchEvents.CC, MessageEvents.DISPATCH_CC)
        assertEquals(DispatchEvents.REASSIGNED, MessageEvents.DISPATCH_REASSIGNED)
    }

    @Test
    fun `注册表全集与常量逐项一致`() {
        // 期望值 = wire 词表字面量，与生产常量解耦——漏登记 / 值漂移 / 误加前缀都会红。
        // 旧断言 `ALL.size == ALL.distinct().size` 对 Set 恒真，什么都没测到。
        assertEquals(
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
            ),
            MessageEvents.ALL,
        )
        MessageEvents.ALL.forEach { wire -> assertTrue(wire.matches(Regex("^[a-z0-9]+(\\.[a-z0-9]+)*$"))) }
    }

    @Test
    fun `不迁移词表不在注册表（显式留痕防复活漏判）`() {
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
        notMigrated.forEach { wire -> assertFalse(wire in MessageEvents.ALL, "不迁移值 $wire 不得登记") }
    }

    @Test
    fun `错误码段位表——管理面七码值与名双继承（占用表行内注记同源）`() {
        val codes = dev.yidafu.kortex.message.core.MessageErrorCodes
        assertEquals(40403, codes.MSG_RULE_NOT_FOUND.code)
        assertEquals("MSG_RULE_NOT_FOUND", codes.MSG_RULE_NOT_FOUND.messageKey)
        assertEquals(40404, codes.MSG_TEMPLATE_NOT_FOUND.code)
        assertEquals(40405, codes.MSG_CHANNEL_NOT_FOUND.code)
        assertEquals(40406, codes.NOTIFICATION_NOT_FOUND.code)
        assertEquals(40970, codes.MSG_RULE_KEY_CONFLICT.code)
        assertEquals(40971, codes.MSG_TEMPLATE_PUBLISHED_IMMUTABLE.code)
        assertEquals(40972, codes.MSG_RULE_NOT_PUBLISHED.code)
        assertEquals(42220, codes.MSG_INVALID_RECIPIENT_RULE.code)
    }

    @Test
    fun `错误码段位表——N3 N4 消费面三码 40407 40408 40973 占用表既有行兑现`() {
        val codes = dev.yidafu.kortex.message.core.MessageErrorCodes
        assertEquals(40407, codes.MSG_DEAD_LETTER_NOT_FOUND.code)
        assertEquals("MSG_DEAD_LETTER_NOT_FOUND", codes.MSG_DEAD_LETTER_NOT_FOUND.messageKey)
        assertEquals(40408, codes.MSG_AUDIT_MESSAGE_NOT_FOUND.code)
        assertEquals("MSG_AUDIT_MESSAGE_NOT_FOUND", codes.MSG_AUDIT_MESSAGE_NOT_FOUND.messageKey)
        assertEquals(40973, codes.MSG_DEAD_LETTER_ALREADY_HANDLED.code)
        assertEquals("MSG_DEAD_LETTER_ALREADY_HANDLED", codes.MSG_DEAD_LETTER_ALREADY_HANDLED.messageKey)
    }

    @Test
    fun `scope 三键与可空载荷默认形态`() {
        val event = KEvent(eventId = "e1", eventType = "task.created", occurredAt = INSTANT)
        assertEquals(KEventScope(), event.scope)
        assertEquals(null, event.payload)
        assertEquals(null, event.actor)
        val full =
            KEvent(
                eventId = "e2",
                eventType = "task.created",
                occurredAt = INSTANT,
                actor = ActorSnapshot(username = "sys:scan"),
                traceId = "t-1",
                scope = KEventScope(businessKey = "WO-1", formKey = "wo_alarm", taskId = "task-9"),
            )
        assertEquals("sys:scan", full.actor?.username)
        assertEquals("WO-1", full.scope.businessKey)
        assertEquals("task-9", full.scope.taskId)
    }

    private companion object {
        private val INSTANT = Instant.fromEpochMilliseconds(1_762_000_000_000)
    }
}
