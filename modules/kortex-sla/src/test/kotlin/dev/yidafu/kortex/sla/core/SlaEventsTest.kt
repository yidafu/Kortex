package dev.yidafu.kortex.sla.core

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

/*
 * 确定性 event_id 两式单测（S2 单测行）：催办/超期族全長 sha256 与越限族 take(32)
 * 同输入恒同 id（消费方幂等锚）；不同输入必不同 id。
 */
class SlaEventsTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("催办超期族 event_id——同输入恒同且跨类型区分") {
            val a = SlaEvents.deadlineEventId("BK-1", 1_700_000_000_000, SlaEvents.DEADLINE_URGE)
            val b = SlaEvents.deadlineEventId("BK-1", 1_700_000_000_000, SlaEvents.DEADLINE_URGE)
            b shouldBe a
            a.length shouldBe 64 // sha256 hex 全长
            a.all { it in "0123456789abcdef" }.shouldBeTrue()
            SlaEvents.deadlineEventId("BK-1", 1_700_000_000_000, SlaEvents.DEADLINE_OVERDUE) shouldNotBe a
            SlaEvents.deadlineEventId("BK-2", 1_700_000_000_000, SlaEvents.DEADLINE_URGE) shouldNotBe a
        }

        test("越限族 event_id——take32 式同输入恒同") {
            val a = SlaEvents.breachEventId("BK-1", SlaEvents.TTR_BREACH)
            a.length shouldBe 32
            SlaEvents.breachEventId("BK-1", SlaEvents.TTR_BREACH) shouldBe a
            SlaEvents.breachEventId("BK-2", SlaEvents.TTR_BREACH) shouldNotBe a
        }

        test("sha256Hex——已知向量锚") {
            SlaEvents.sha256Hex("abc") shouldBe "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        }
    })
