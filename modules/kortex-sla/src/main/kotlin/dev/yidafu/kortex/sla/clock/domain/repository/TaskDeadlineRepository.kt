package dev.yidafu.kortex.sla.clock.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.sla.clock.domain.table.TaskClockStatus
import dev.yidafu.kortex.sla.clock.domain.table.TaskClockType
import dev.yidafu.kortex.sla.clock.domain.table.TaskDeadlineRow
import dev.yidafu.kortex.sla.clock.domain.table.TaskDeadlineTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * 任务时钟仓（§2.3.4 / §2.5.7-⑨——insertStart 幂等〔查空 + ON CONFLICT 回读〕/ markEscalated /
 * markRemind / pause·resume CAS / stopClock / listRunningAfter）。幂等主闸 = 状态谓词 CAS；
 * 仓不发起事务。行为锚 = SlaRepositories.kt:166-323（Kortex2 Exposed 1.6 顶层函数收口）。
 */

@Repository
class TaskDeadlineRepository {
    /** 起算幂等（查空 + ON CONFLICT 回读——先查后插在事件并发重放下撞 UQ 改形，:166-194 行为锚） */
    fun insertStart(row: TaskDeadlineInsert): TaskDeadlineRow {
        findByTaskId(row.taskId)?.let { return it }
        TaskDeadlineTable.insertIgnore {
            it[TaskDeadlineTable.taskId] = row.taskId
            it[TaskDeadlineTable.instanceId] = row.instanceId
            it[TaskDeadlineTable.businessKey] = row.businessKey
            it[TaskDeadlineTable.nodeKey] = row.nodeKey
            it[TaskDeadlineTable.slaKey] = row.slaKey
            it[TaskDeadlineTable.startedAt] = row.startedAt
            it[TaskDeadlineTable.ttoType] = row.ttoType.name
            it[TaskDeadlineTable.ttoValue] = row.ttoValue
            it.stampCreated(TaskDeadlineTable, ScannerActor.SYSTEM, row.startedAt)
        }
        return findByTaskId(row.taskId)
            ?: error("kx_task_deadline insertStart 后行缺位：${row.taskId}")
    }

    fun findByTaskId(taskId: String): TaskDeadlineRow? =
        TaskDeadlineTable
            .selectAll()
            .where { TaskDeadlineTable.taskId eq taskId }
            .limit(1)
            .singleOrNull()
            ?.let(TaskDeadlineRow.Companion::of)

    fun findByBusinessKey(businessKey: String): List<TaskDeadlineRow> =
        TaskDeadlineTable
            .selectAll()
            .where { TaskDeadlineTable.businessKey eq businessKey }
            .orderBy(TaskDeadlineTable.startedAt, SortOrder.ASC)
            .map(TaskDeadlineRow.Companion::of)

    /** 签收止表段一：signed_at 置位（CAS status=RUNNING；0 行 = 重放吸收/已止表） */
    fun markSigned(
        taskId: String,
        signedAt: OffsetDateTime,
    ): Int =
        TaskDeadlineTable.update({
            (TaskDeadlineTable.taskId eq taskId) and (TaskDeadlineTable.status eq TaskClockStatus.RUNNING.name)
        }) {
            it[TaskDeadlineTable.signedAt] = signedAt
            it.stampUpdated(TaskDeadlineTable, ScannerActor.SYSTEM, signedAt)
        }

    /** 止表 CAS（签收/完成/取消/兜底共用——conclusion 由 conclude 判定先行；0 行 = 重放吸收） */
    fun stopClock(
        taskId: String,
        stoppedAt: OffsetDateTime,
        conclusion: String?,
    ): Int =
        TaskDeadlineTable.update({
            (TaskDeadlineTable.taskId eq taskId) and (TaskDeadlineTable.status eq TaskClockStatus.RUNNING.name)
        }) {
            it[TaskDeadlineTable.stoppedAt] = stoppedAt
            it[TaskDeadlineTable.conclusion] = conclusion
            it[TaskDeadlineTable.status] = TaskClockStatus.STOPPED.name
            it.stampUpdated(TaskDeadlineTable, ScannerActor.SYSTEM, stoppedAt)
        }

    /** TTO 越限落标（status=RUNNING ∧ escalated_at IS NULL 双条件 CAS——SlaRepositories.kt:261-275） */
    fun markEscalated(
        taskId: String,
        escalatedAt: OffsetDateTime,
    ): Int =
        TaskDeadlineTable.update({
            (TaskDeadlineTable.taskId eq taskId) and
                (TaskDeadlineTable.status eq TaskClockStatus.RUNNING.name) and
                TaskDeadlineTable.escalatedAt.isNull()
        }) {
            it[TaskDeadlineTable.escalatedAt] = escalatedAt
            it.stampUpdated(TaskDeadlineTable, ScannerActor.SYSTEM, escalatedAt)
        }

    /** REMIND 计痕（先读后写不参与幂等——幂等在事件/执行记录侧，:277-288） */
    fun markRemind(
        taskId: String,
        now: OffsetDateTime,
    ): Int =
        TaskDeadlineTable.update({ TaskDeadlineTable.taskId eq taskId }) {
            it[TaskDeadlineTable.remindCount] = TaskDeadlineTable.remindCount + 1
            it[TaskDeadlineTable.lastRemindAt] = now
            it.stampUpdated(TaskDeadlineTable, ScannerActor.SYSTEM, now)
        }

    /** 暂停置位（CAS paused_at IS NULL——重放幂等） */
    fun pause(
        taskId: String,
        pausedAt: OffsetDateTime,
    ): Int =
        TaskDeadlineTable.update({
            (TaskDeadlineTable.taskId eq taskId) and TaskDeadlineTable.pausedAt.isNull()
        }) {
            it[TaskDeadlineTable.pausedAt] = pausedAt
            it.stampUpdated(TaskDeadlineTable, ScannerActor.SYSTEM, pausedAt)
        }

    /**
     * 暂停复位累计归位（CAS paused_at=期望值防并发错账 + workingMillisBetween 折算——:290-323；
     * [pausedWorkingMs] = 调用方按日历折算的暂停区间工作时长）。
     */
    fun resume(
        taskId: String,
        expectedPausedAt: OffsetDateTime,
        pausedWorkingMs: Long,
        now: OffsetDateTime,
    ): Int =
        TaskDeadlineTable.update({
            (TaskDeadlineTable.taskId eq taskId) and (TaskDeadlineTable.pausedAt eq expectedPausedAt)
        }) {
            it[TaskDeadlineTable.pausedAt] = null
            it[TaskDeadlineTable.pausedTotalMs] = TaskDeadlineTable.pausedTotalMs + pausedWorkingMs
            it.stampUpdated(TaskDeadlineTable, ScannerActor.SYSTEM, now)
        }

    /** ④ 段 RUNNING 游标推进（idx_task_deadline_scan 前缀承载） */
    fun listRunningAfter(
        afterId: Long,
        batch: Int,
    ): List<TaskDeadlineRow> =
        TaskDeadlineTable
            .selectAll()
            .where {
                (TaskDeadlineTable.status eq TaskClockStatus.RUNNING.name) and (TaskDeadlineTable.id greater afterId)
            }.orderBy(TaskDeadlineTable.id)
            .limit(batch)
            .map(TaskDeadlineRow.Companion::of)

    /** 调度线程审计署名（R5 机器主体 sys:*） */
    object ScannerActor {
        const val SYSTEM = "sys:sla-scanner"
    }
}

/** 起算插入载体（口径快照锁定落值面——TaskClockService 组装） */
data class TaskDeadlineInsert(
    val taskId: String,
    val instanceId: String,
    val businessKey: String,
    val nodeKey: String?,
    val slaKey: String,
    val startedAt: OffsetDateTime,
    val ttoType: TaskClockType,
    val ttoValue: String,
)
