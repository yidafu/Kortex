package dev.yidafu.kortex.sla.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.sla.policy.core.rethrowEscalationKeyConflict
import dev.yidafu.kortex.sla.policy.core.rethrowPolicyKeyConflict
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.sql.SQLException
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.buildJsonObject
import org.springframework.context.ApplicationEventPublisher
import org.springframework.transaction.support.TransactionSynchronizationManager

/*
 * 事件出站适配器 + UQ 兜底收口双臂纯 JVM 直测（rethrowMapped 先例同款手法）：
 * afterCommit 单臂（事务同步注册 → 提交回调才发）/ 事务外直发臂（尽力而为档无静默支路）；
 * 服务层先查与插入间隙的并发同键 23505 → 40993/40954 映射、其余原样穿透。
 */
class SlaPublisherAdapterPureTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun event() =
            SlaEvent(
                SlaEvents.DEADLINE_URGE,
                "id-1",
                "BK-9",
                OffsetDateTime.of(2026, 11, 13, 10, 0, 0, 0, ZoneOffset.UTC),
                buildJsonObject {},
            )

        test("事务外直发臂——无同步上下文即时到达") {
            val spring = RecordingSpringPublisher()
            SlaEventPublisherAdapter(spring).publish(event())
            spring.published.size shouldBe 1
        }

        test("afterCommit 单臂——同步注册提交回调才到达") {
            val spring = RecordingSpringPublisher()
            val adapter = SlaEventPublisherAdapter(spring)
            TransactionSynchronizationManager.initSynchronization()
            adapter.publish(event())
            // 注册即不直发
            spring.published.size shouldBe 0
            val syncs = TransactionSynchronizationManager.getSynchronizations()
            TransactionSynchronizationManager.clearSynchronization()
            syncs.isNotEmpty() shouldBe true
            syncs.forEach { it.afterCommit() }
            spring.published.size shouldBe 1
            (spring.published.single() as SlaEvent).eventType shouldBe SlaEvents.DEADLINE_URGE
        }

        test("UQ 兜底收口——策略 23505 映射 40993、升级链映射 40954、其余原样穿透") {
            val mapped =
                rethrowPolicyKeyConflict("p1", SQLException("dup", "23505", 0)).shouldBeInstanceOf<KortexException>()
            mapped.errorCode.code shouldBe 40993
            val mappedE =
                rethrowEscalationKeyConflict("e1", SQLException("dup", "23505", 0)).shouldBeInstanceOf<KortexException>()
            mappedE.errorCode.code shouldBe 40954
            val original = SQLException("boom", "23502", 0)
            rethrowPolicyKeyConflict("p1", original) shouldBeSameInstanceAs original
            rethrowEscalationKeyConflict("e1", original) shouldBeSameInstanceAs original
            // 空可空 SQLState 面（驱动缺位形态）原样穿透
            val nullState = SQLException("boom", null, 0)
            rethrowPolicyKeyConflict("p1", nullState) shouldBeSameInstanceAs nullState
        }
    })

/** Spring 出站记录桩（真实现 = 转发 MQ/监听器——此处只断言到达时点） */
private class RecordingSpringPublisher : ApplicationEventPublisher {
    val published = mutableListOf<Any>()

    override fun publishEvent(event: Any) {
        published.add(event)
    }
}
