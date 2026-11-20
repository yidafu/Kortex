package dev.yidafu.kortex.assembly.dispatch

import dev.yidafu.kortex.dispatch.api.DispatchEvent
import dev.yidafu.kortex.dispatch.api.DispatchEventPublisher
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.OutboxPublisher
import java.util.UUID
import kotlinx.datetime.Instant
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/*
 * D2 写回真实化——dispatch.* 事件出箱归一桥（app 装配层，WorkforceEventNotifier outbox 升档同款先例）：
 * DispatchEventPublisher 缺省档 = Spring 事件 afterCommit 尽力而为档（DispatchPortDefaults，事件丢失
 * 靠决策表聚合权威自愈 §2.6）；本桥升档 = KEvent 同事务入箱（零漏发语义承载——outbox MANDATORY 单
 * INSERT，事务外调用由 OutboxPublisher 实现侧 error 暴露，不设静默直发支路）。
 * 词表 = DispatchEvents 36 常量起步集（dispatch.completed / dispatch.cc 随 N1 §11-10 已登记）。
 */

@Configuration(proxyBeanMethods = false)
class DispatchOutboxWiring {
    @Bean
    fun dispatchOutboxBridge(outbox: OutboxPublisher): DispatchEventPublisher = DispatchOutboxBridge(outbox)
}

/** 出箱桥：DispatchEvent → KEvent 同事务入箱（event_id = UUID 发布方生成——resolve 无自有幂等键，重放去重归触发方） */
class DispatchOutboxBridge(
    private val outbox: OutboxPublisher,
) : DispatchEventPublisher {
    override fun publishAfterCommit(event: DispatchEvent) {
        val clock = java.time.Clock.systemUTC()
        outbox.publish(
            KEvent(
                eventId = UUID.randomUUID().toString(),
                eventType = event.type,
                occurredAt = Instant.fromEpochMilliseconds(clock.millis()),
                scope =
                    KEventScope(
                        businessKey = event.anchors["businessKey"],
                        taskId = event.anchors["taskId"],
                    ),
                payload =
                    buildJsonObject {
                        event.anchors.forEach { (key, value) -> put(key, value) }
                    },
            ),
        )
    }
}
