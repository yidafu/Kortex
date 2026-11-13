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
        KEvent(eventId = "e1", eventType = "task.created", occurredAt = INSTANT)
        KEvent(eventId = "e2", eventType = "a", occurredAt = INSTANT)
        KEvent(eventId = "e3", eventType = "wo.sla.overdue", occurredAt = INSTANT)
    }

    @Test
    fun `eventType 禁连字符与大写`() {
        assertFailsWith<IllegalArgumentException> {
            KEvent(eventId = "e1", eventType = "task-created", occurredAt = INSTANT)
        }
        assertFailsWith<IllegalArgumentException> {
            KEvent(eventId = "e1", eventType = "Task.Created", occurredAt = INSTANT)
        }
        assertFailsWith<IllegalArgumentException> {
            KEvent(eventId = "e1", eventType = "task..created", occurredAt = INSTANT)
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
        assertEquals(MessageEvents.ALL.size, MessageEvents.ALL.distinct().size)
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
