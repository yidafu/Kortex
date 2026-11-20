package dev.yidafu.kortex.flow.core.kernel.event

import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.engine.TransitionLogRow
import dev.yidafu.kortex.flow.core.kernel.ports.EventPublisherPort
import dev.yidafu.kortex.flow.core.kernel.ports.FlowClock
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 历史 / 转移日志 / flow.* 事件收集器（§2.5.5 KernelEventCollector）：命令事务内收集、
 * 事务尾统一落库 / 发布（词表 = §2.5.5 flow.* 事件族；载荷统一携 eventId / businessKey /
 * defKey / nodeKey——消费幂等锚）。
 */
class KernelEventCollector(
    private val businessKey: String,
    private val defKey: String,
    private val clock: FlowClock,
    private val publisher: EventPublisherPort,
) {
    private val pendingEvents = mutableListOf<KEvent>()

    /** 转移日志（append-only 业务审计权威——直接进聚合变更集） */
    fun transitionLog(
        aggregate: dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate,
        trigger: Trigger,
        fromRef: String? = null,
        toRef: String? = null,
        detail: JsonObject = JsonObject(emptyMap()),
    ) {
        aggregate.transitionLogs.add(
            TransitionLogRow(
                instanceId = aggregate.root().instanceId,
                businessKey = businessKey,
                trigger = trigger,
                fromRef = fromRef,
                toRef = toRef,
                detail = detail,
                at = clock.now(),
            ),
        )
    }

    /** flow.* 事件发射（词表 [KernelStates]→[dev.yidafu.kortex.flow.core.kernel.FlowEventTypes]） */
    fun event(
        eventType: String,
        nodeKey: String? = null,
        payload: JsonObject = JsonObject(emptyMap()),
    ) {
        pendingEvents.add(
            KEvent(
                eventId = UUID.randomUUID().toString(),
                eventType = eventType,
                occurredAt = clock.now(),
                actor = null,
                scope = KEventScope(businessKey = businessKey),
                payload =
                    buildJsonObject {
                        put("defKey", defKey)
                        // ⑧ 关档项（§4.11.13-九——实例 id 发射位：同 businessKey 多闸位下
                        // businessKey+defKey 反查有歧义，实例 id 为结论反查唯一稳锚；T0 形态
                        // instanceId = businessKey 同值，两字段语义一致恒同发）
                        put("instanceId", businessKey)
                        nodeKey?.let { put("nodeKey", it) }
                        payload.forEach { (k, v) -> put(k, v) }
                    },
            ),
        )
    }

    /** 事务尾发布（dispatcher 在聚合 flush 后调用——事务内收集、事务尾写入 §2.5.5） */
    fun flush() {
        pendingEvents.forEach(publisher::publish)
        pendingEvents.clear()
    }
}
