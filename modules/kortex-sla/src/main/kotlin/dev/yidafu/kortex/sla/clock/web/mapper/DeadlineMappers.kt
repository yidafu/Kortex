package dev.yidafu.kortex.sla.clock.web.mapper

import dev.yidafu.kortex.sla.api.model.DocumentDeadline
import dev.yidafu.kortex.sla.api.model.TaskDeadlineRecord
import dev.yidafu.kortex.sla.clock.domain.table.TaskDeadlineRow
import dev.yidafu.kortex.sla.clock.domain.table.WoDeadlineRow
import dev.yidafu.kortex.sla.policy.web.mapper.toKotlinInstant

/*
 * 时限投影 Wire 映射（§2.6.1 #6/#7——kx_wo_deadline 读面 + kx_task_deadline 读面（S6）；
 * deadlineMark = 前端 deadline-view 三档同源口径 + URGED 单独标记：优先级 BREACHED > OVERDUE > URGED > NONE）。
 */

fun WoDeadlineRow.toWire(): DocumentDeadline =
    DocumentDeadline(
        businessKey = businessKey,
        slaKey = slaKey,
        status = DocumentDeadline.Status.valueOf(status.name),
        docStatus = DocumentDeadline.DocStatus.valueOf(docStatus.name),
        conclusion = DocumentDeadline.Conclusion.valueOf((conclusion?.name ?: "NONE")),
        deadlineMark = markOf(this),
        deadlineAt = deadlineAt?.toKotlinInstant(),
        dueAt = nextDueAt?.toKotlinInstant(),
        suspended = suspended,
        urgeDeadlineAt = urgeDeadlineAt?.toKotlinInstant(),
        overdueAt = overdueAt?.toKotlinInstant(),
        escalatedAt = escalatedAt?.toKotlinInstant(),
        updateTime = updateTime.toKotlinInstant(),
    )

/** 任务时钟行 Wire 映射（§2.6.1 #7——起算/签收/止表/结论/已升级/口径快照全列投影） */
fun TaskDeadlineRow.toWire(): TaskDeadlineRecord =
    TaskDeadlineRecord(
        taskId = taskId,
        businessKey = businessKey,
        instanceId = instanceId,
        nodeKey = nodeKey,
        slaKey = slaKey,
        startedAt = startedAt.toKotlinInstant(),
        signedAt = signedAt?.toKotlinInstant(),
        stoppedAt = stoppedAt?.toKotlinInstant(),
        conclusion = conclusion?.let { TaskDeadlineRecord.Conclusion.valueOf(it.name) },
        escalatedAt = escalatedAt?.toKotlinInstant(),
        ttoType = TaskDeadlineRecord.TtoType.valueOf(ttoType.name),
        ttoValue = ttoValue,
        remindCount = remindCount,
        lastRemindAt = lastRemindAt?.toKotlinInstant(),
        status = TaskDeadlineRecord.Status.valueOf(status.name),
    )

/** 投影标记（谓词单源——URGED = 自动催办已占用〔urgedAt 在场〕；BREACHED = escalated_at 在场） */
private fun markOf(row: WoDeadlineRow): DocumentDeadline.DeadlineMark =
    when {
        row.escalatedAt != null -> DocumentDeadline.DeadlineMark.BREACHED
        row.overdueAt != null -> DocumentDeadline.DeadlineMark.OVERDUE
        row.urgedAt != null -> DocumentDeadline.DeadlineMark.URGED
        else -> DocumentDeadline.DeadlineMark.NONE
    }
