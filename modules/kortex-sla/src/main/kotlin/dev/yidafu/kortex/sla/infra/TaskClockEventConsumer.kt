package dev.yidafu.kortex.sla.infra

import dev.yidafu.kortex.sla.api.TaskLifecycleEvent
import dev.yidafu.kortex.sla.api.TaskLifecycleEventPort
import dev.yidafu.kortex.sla.clock.core.TaskClockService
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/*
 * 任务生命周期事件消费缝（infra/TaskClockEventConsumer——S6 TTO 起算/止表/暂停折算消费面；
 * 供给 = 流程域任务命令经平台 outbox 发布，app 装配桥转换后直调本端口）。
 * **供给面挂账**：flow.task.created 当前不发射（任务行经分派写回通道创建，非内核命令）、
 * claimed/completed 载荷缺 taskId——流程域事件发射补批后本缝即通；缺位期 = TTO 时钟缺位降级
 * （仅 TTR 主时钟不受影响，裁定语义）。异常吞噬 = 单事件失败不拖垮供给桥（日志留痕）。
 */
@Component
class TaskClockEventConsumer(
    private val taskClockService: TaskClockService,
    private val clock: Clock,
) : TaskLifecycleEventPort {
    private val log = LoggerFactory.getLogger(TaskClockEventConsumer::class.java)

    override fun onEvent(event: TaskLifecycleEvent) {
        runCatching { dispatch(event) }.onFailure { log.warn("任务生命周期事件消费失败（不阻塞供给桥）event={}", event, it) }
    }

    private fun dispatch(event: TaskLifecycleEvent) {
        when (event) {
            is TaskLifecycleEvent.Created -> taskClockService.startClock(event)

            is TaskLifecycleEvent.Claimed -> taskClockService.claimClock(event.taskId, utcOf(event.signedAt))

            // 止表观测时刻（事件无时点语义——消费观测时刻为准，兜底扫描 concludeSweep 同口径）
            is TaskLifecycleEvent.Completed -> taskClockService.stopClock(event.taskId, utcNow())

            is TaskLifecycleEvent.Cancelled -> taskClockService.stopClock(event.taskId, utcNow())
        }
    }

    private fun utcOf(instant: Instant) = OffsetDateTime.ofInstant(instant, ZoneOffset.UTC)

    private fun utcNow() = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)
}
