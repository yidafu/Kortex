package dev.yidafu.kortex.sla.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/*
 * 确定性 event_id 两式单测（§5.1 S2 单测行）：催办/超期族全長 sha256 与越限族 take(32)——
 * 同输入恒同 id（消费方幂等锚）；不同输入必不同 id。
 */
class SlaEventsTest {
    @Test
    fun `催办超期族 event_id——同输入恒同且跨类型区分`() {
        val a = SlaEvents.deadlineEventId("BK-1", 1_700_000_000_000, SlaEvents.DEADLINE_URGE)
        val b = SlaEvents.deadlineEventId("BK-1", 1_700_000_000_000, SlaEvents.DEADLINE_URGE)
        assertEquals(a, b)
        assertEquals(64, a.length) // sha256 hex 全长
        assertTrue(a.all { it in "0123456789abcdef" })
        assertNotEquals(
            a,
            SlaEvents.deadlineEventId("BK-1", 1_700_000_000_000, SlaEvents.DEADLINE_OVERDUE),
        )
        assertNotEquals(
            a,
            SlaEvents.deadlineEventId("BK-2", 1_700_000_000_000, SlaEvents.DEADLINE_URGE),
        )
    }

    @Test
    fun `越限族 event_id——take32 式同输入恒同`() {
        val a = SlaEvents.breachEventId("BK-1", SlaEvents.TTR_BREACH)
        assertEquals(32, a.length)
        assertEquals(a, SlaEvents.breachEventId("BK-1", SlaEvents.TTR_BREACH))
        assertNotEquals(a, SlaEvents.breachEventId("BK-2", SlaEvents.TTR_BREACH))
    }

    @Test
    fun `sha256Hex——已知向量锚`() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", SlaEvents.sha256Hex("abc"))
    }
}
