package dev.yidafu.kortex.sla.clock.web.mapper

import dev.yidafu.kortex.sla.api.model.DocumentDeadline
import dev.yidafu.kortex.sla.clock.domain.table.WoDeadlineRow
import dev.yidafu.kortex.sla.policy.web.mapper.toKotlinInstant

/*
 * 时限投影 Wire 映射（§2.6.1 #6——kx_wo_deadline 读面；deadlineMark = 前端 deadline-view 三档
 * 同源口径 + URGED 单独标记：优先级 BREACHED > OVERDUE > URGED > NONE）。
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

/** 投影标记（谓词单源——URGED = 自动催办已占用〔urgedAt 在场〕；BREACHED = escalated_at 在场） */
private fun markOf(row: WoDeadlineRow): DocumentDeadline.DeadlineMark =
    when {
        row.escalatedAt != null -> DocumentDeadline.DeadlineMark.BREACHED
        row.overdueAt != null -> DocumentDeadline.DeadlineMark.OVERDUE
        row.urgedAt != null -> DocumentDeadline.DeadlineMark.URGED
        else -> DocumentDeadline.DeadlineMark.NONE
    }
