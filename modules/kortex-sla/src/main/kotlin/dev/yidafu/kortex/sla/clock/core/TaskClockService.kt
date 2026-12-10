package dev.yidafu.kortex.sla.clock.core

import dev.yidafu.kortex.sla.api.TaskLifecycleEvent
import dev.yidafu.kortex.sla.clock.domain.repository.TaskDeadlineInsert
import dev.yidafu.kortex.sla.clock.domain.repository.TaskDeadlineRepository
import dev.yidafu.kortex.sla.clock.domain.table.SlaConclusion
import dev.yidafu.kortex.sla.clock.domain.table.TaskClockType
import dev.yidafu.kortex.sla.clock.domain.table.TaskDeadlineRow
import dev.yidafu.kortex.sla.infra.SlaProperties
import dev.yidafu.kortex.sla.policy.domain.repository.SlaPolicyRepository
import dev.yidafu.kortex.sla.policy.domain.table.ClockType
import dev.yidafu.kortex.sla.policy.domain.table.SlaClockSpec
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * TTO 任务时钟服务（TTO 表 / kx_task_deadline 行状态机——随 S6）：
 * 起算复核（创建即指派 / 加签子任务不起算由事件供给面过滤）→ 绑定解析（slaKey 缺省空 = 不起算；
 * 策略停用/口径解析失败不起算）→ 口径快照落行（D26④）→ insertStart 幂等；
 * 止表族（签收置位 + 完成/取消 conclude）+ 暂停折算（pause CAS / resume workingMillisBetween 累计归位）。
 * 事件供给 = 流程域任务命令经平台 outbox（供给面挂账，本服务为消费缝真实现）。
 */
@Service
class TaskClockService(
    private val taskDeadlineRepository: TaskDeadlineRepository,
    private val policyRepository: SlaPolicyRepository,
    private val calendar: BusinessCalendar,
    private val properties: SlaProperties,
    private val clock: Clock,
) {
    /** 起算（task.created 事件——复核通过才建行；插入即 RUNNING） */
    @Transactional(rollbackFor = [Exception::class])
    fun startClock(event: TaskLifecycleEvent.Created) {
        if (event.claimed) return // 创建即指派：从未进入待签收，不起算（D26④ 起算排除项）
        val slaKey = event.slaKey?.takeIf { it.isNotBlank() } ?: return // 无 SLA 不起算
        val policy = policyRepository.findByKey(slaKey) ?: return // 资产缺位 = 不起算（无 SLA 退化）
        if (!policy.enabled) return // 策略停用 = 不起算
        val tto = ttoSpecOf(policy.ttoConfig) ?: return // 口径不适用/解析失败 = 不起算
        taskDeadlineRepository.insertStart(
            TaskDeadlineInsert(
                taskId = event.taskId,
                instanceId = event.instanceId,
                businessKey = event.businessKey,
                nodeKey = event.nodeKey,
                slaKey = slaKey,
                startedAt = offsetOf(event.startedAt),
                ttoType = tto.first,
                ttoValue = tto.second,
            ),
        )
        // ⑤ 节点停留 dwell 快照落值挂账节点绑定批（kx_sla_node_binding CRUD 未落——快照锁定语义随批接线）
    }

    /**
     * TTO 口径快照解析（起算面——D26④）：DURATION 缺时长回落平台键 PT2H（:260-262）；AT 缺时刻 =
     * 口径解析失败不起算；ABSOLUTE 不适用 TTO（资产层 422 拒——防御位）。
     */
    private fun ttoSpecOf(spec: SlaClockSpec): Pair<TaskClockType, String>? =
        when (spec.type) {
            ClockType.DURATION -> TaskClockType.DURATION to (spec.duration ?: properties.ttoDefaultDuration)
            ClockType.AT -> spec.at?.let { TaskClockType.AT to it }
            ClockType.ABSOLUTE -> null
        }

    /** 签收（signed_at 置位——时钟行不因签收止表：签收后任务仍在处理，止表锚 = 完成/取消/终结族） */
    @Transactional(rollbackFor = [Exception::class])
    fun claimClock(
        taskId: String,
        signedAt: OffsetDateTime,
    ) {
        taskDeadlineRepository.markSigned(taskId, signedAt)
    }

    /** 完成/取消止表（CAS status=RUNNING 0 行吸收重放；conclusion 判定——escalated_at 非空恒 OVERDUE） */
    @Transactional(rollbackFor = [Exception::class])
    fun stopClock(
        taskId: String,
        stoppedAt: OffsetDateTime,
    ) {
        val row = taskDeadlineRepository.findByTaskId(taskId) ?: return // 时钟行缺位（未起算）= no-op
        taskDeadlineRepository.stopClock(taskId, stoppedAt, conclude(row))
    }

    /** 暂停置位（CAS paused_at IS NULL——重放幂等） */
    @Transactional(rollbackFor = [Exception::class])
    fun pauseClock(
        taskId: String,
        pausedAt: OffsetDateTime,
    ) {
        taskDeadlineRepository.pause(taskId, pausedAt)
    }

    /** 恢复复位（CAS paused_at=期望值 + 暂停区间工作时长折算累计——并发轮次防错账） */
    @Transactional(rollbackFor = [Exception::class])
    fun resumeClock(
        taskId: String,
        pausedFrom: OffsetDateTime,
        resumedAt: OffsetDateTime,
    ) {
        taskDeadlineRepository.findByTaskId(taskId) ?: return // 时钟行缺位（未起算）= no-op
        val pausedWorkingMs = calendar.workingMillisBetween(pausedFrom.toInstant(), resumedAt.toInstant())
        taskDeadlineRepository.resume(taskId, pausedFrom, pausedWorkingMs, resumedAt)
    }

    /**
     * 结论判定（TTO 表 conclude——TaskDeadlineClockConsumer.kt:237-258 行为锚）：
     * escalated_at 非空恒 OVERDUE → 口径解析失败 NONE → breached ? OVERDUE : ON_TIME。
     * 供止表与兜底扫描共用（concludeSweep 同式）。
     */
    fun conclude(row: TaskDeadlineRow): String {
        if (row.escalatedAt != null) return SlaConclusion.OVERDUE.name
        val policy = policyRepository.findByKey(row.slaKey)
        val spec = policy?.ttoConfig?.takeIf { policy.enabled }
        if (spec == null || !calendar.resolvable(spec)) {
            return SlaConclusion.NONE.name // 口径解析失败 NONE（不进统计分母）
        }
        val now = nowOf()
        val breached =
            when (row.ttoType) {
                TaskClockType.DURATION -> {
                    val threshold = runCatching { Duration.parse(row.ttoValue) }.getOrNull() ?: return SlaConclusion.NONE.name
                    val elapsed =
                        calendar.workingMillisBetween(row.startedAt.toInstant(), now.toInstant()) - row.pausedTotalMs
                    elapsed >= threshold.toMillis()
                }

                TaskClockType.AT -> {
                    calendar.breachedByAt(row.ttoValue, row.startedAt.toInstant(), now.toInstant())
                }
            }
        return if (breached) SlaConclusion.OVERDUE.name else SlaConclusion.ON_TIME.name
    }

    /** 越限判定（④ 段页内权威判定——口径快照值 + 暂停累计；口径快照锁定 = 用行值非策略现值） */
    fun breached(
        row: TaskDeadlineRow,
        now: OffsetDateTime,
    ): Boolean {
        if (row.pausedAt != null) return false // 暂停行跳过判定不落标（挂起恒暂停语义）
        return when (row.ttoType) {
            TaskClockType.DURATION -> {
                val threshold = runCatching { Duration.parse(row.ttoValue) }.getOrNull() ?: return false
                val elapsed = calendar.workingMillisBetween(row.startedAt.toInstant(), now.toInstant()) - row.pausedTotalMs
                elapsed >= threshold.toMillis()
            }

            TaskClockType.AT -> {
                calendar.breachedByAt(row.ttoValue, row.startedAt.toInstant(), now.toInstant())
            }
        }
    }

    private fun offsetOf(instant: Instant): OffsetDateTime = OffsetDateTime.ofInstant(instant, ZoneOffset.UTC)

    private fun nowOf(): OffsetDateTime = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)
}
