package dev.yidafu.kortex.flow.web.mapper

import dev.yidafu.kortex.design.api.model.CompleteResult
import dev.yidafu.kortex.design.api.model.FlowActivityState
import dev.yidafu.kortex.design.api.model.InstanceState
import dev.yidafu.kortex.design.api.model.JobState
import dev.yidafu.kortex.design.api.model.TaskPage
import dev.yidafu.kortex.design.api.model.TaskState
import dev.yidafu.kortex.design.api.model.TaskSummary
import dev.yidafu.kortex.design.api.model.TimelineEntry
import dev.yidafu.kortex.design.api.model.TimelinePage
import dev.yidafu.kortex.flow.core.facade.TaskCompletion
import dev.yidafu.kortex.flow.core.scheduler.DeadJobView
import dev.yidafu.kortex.flow.core.task.ActivityView
import dev.yidafu.kortex.flow.core.task.CompletionOutcome
import dev.yidafu.kortex.flow.core.task.InstanceView
import dev.yidafu.kortex.flow.core.task.TaskListRow
import dev.yidafu.kortex.flow.core.task.TaskListView
import dev.yidafu.kortex.flow.core.task.TaskView
import dev.yidafu.kortex.flow.core.task.TimelineEntryKind
import dev.yidafu.kortex.flow.core.task.TimelineRow
import dev.yidafu.kortex.flow.core.task.TimelineView
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * F5 任务面 wire 投影族（端点层与投影层分离；web 协议层 kover 排除口径按 package 生效）。
 * 本文件只剩 Domain → Wire 的词表映射与承载形状：清单过滤 / 排序 / 分页 / 钳制 / 事务与轨迹合流
 * 已随读面门面下沉（FlowTaskQueryService / FlowInstanceQueryService），这里不再触碰仓与执行树。
 * totalPages / enumOf / toWireInstant 留本层——它们就是 wire 的形状，不是领域语义。
 */

/** 任务清单视图 → wire */
internal fun taskPageOf(view: TaskListView): TaskPage =
    TaskPage(
        items = view.rows.map { it.toWireSummary() },
        page = view.page,
        propertySize = view.size,
        total = view.total,
        totalPages = totalPages(view.total, view.size),
    )

/** 清单一行 → wire（business* 四列权威在 runtime 工单主表，flow 面不出数） */
internal fun TaskListRow.toWireSummary(): TaskSummary =
    TaskSummary(
        taskId = task.taskId.toString(),
        instanceId = task.instanceId,
        businessKey = task.businessKey,
        nodeKey = task.nodeKey,
        state = enumOf(task.state, TaskSummary.State::valueOf) ?: TaskSummary.State.CREATED,
        createdAt = stayedSince.toWireInstant(),
        defKey = defKey,
        nodeName = task.nodeName,
        assignee = task.assignee,
        claimAt = task.claimAt?.toWireInstant(),
        completeAt = task.completeAt?.toWireInstant(),
        vote = task.vote,
        businessTitle = null,
        businessDeptName = null,
        businessWoTypeCode = null,
        businessDeadlineAt = null,
    )

/** 实例视图 → wire（词表窄化 + di 的 JSON 对象承载） */
internal fun instanceStateOf(view: InstanceView): InstanceState =
    InstanceState(
        businessKey = view.businessKey,
        defKey = view.defKey,
        state = enumOf(view.state, InstanceState.State::valueOf) ?: InstanceState.State.RUNNING,
        startedAt = view.startedAt,
        instanceId = view.instanceId,
        defVersion = view.defVersion,
        initiator = view.initiator,
        endedAt = view.endedAt,
        activities = view.activities.map { it.toWireActivity() },
        di = view.diXml?.let { xml -> buildJsonObject { put("bpmnXml", xml) } },
    )

internal fun ActivityView.toWireActivity(): FlowActivityState =
    FlowActivityState(
        activityId = activityId,
        state = enumOf(state, FlowActivityState.State::valueOf) ?: FlowActivityState.State.ACTIVE,
        activityName = activityName,
        assignee = assignee,
        enteredAt = enteredAt,
        miTotal = miTotal,
        miActive = miActive,
        miCompleted = miCompleted,
    )

/** 轨迹视图 → wire */
internal fun timelinePageOf(view: TimelineView): TimelinePage =
    TimelinePage(
        items = view.rows.map { it.toWireEntry() },
        page = view.page,
        propertySize = view.size,
        total = view.total,
        totalPages = totalPages(view.total, view.size),
    )

/** 轨迹条目 → wire（reason / detail = APPROVAL 与 OPERATION 两族占位，读面尚无供给） */
internal fun TimelineRow.toWireEntry(): TimelineEntry =
    TimelineEntry(
        entryType = wireEntryTypeOf(entryType),
        occurredAt = occurredAt,
        seq = seq,
        nodeKey = nodeKey,
        nodeName = nodeName,
        actor = actor,
        state = state,
        vote = vote,
        comment = comment,
        reason = null,
        detail = null,
    )

/** 轨迹分型 → wire（穷举 when：核心加分型时编译器点名，不靠名字解析静默降级） */
private fun wireEntryTypeOf(kind: TimelineEntryKind): TimelineEntry.EntryType =
    when (kind) {
        TimelineEntryKind.ACTIVITY -> TimelineEntry.EntryType.ACTIVITY
        TimelineEntryKind.TASK -> TimelineEntry.EntryType.TASK
    }

/** 死信运维响应投影（核心回读视图 → 契约作业态；作业态词表值域外落 DEAD = 契约未同步时的显式兜底） */
internal fun jobStateOf(view: DeadJobView): JobState =
    JobState(
        jobId = view.id.toString(),
        jobType = if (view.type == "TIMEOUT_ACTION") JobState.JobType.ASYNC else JobState.JobType.TIMER,
        state = enumOf(view.state, JobState.State::valueOf) ?: JobState.State.DEAD,
        retryCount = view.retryCount,
        instanceId = view.instanceId,
        businessKey = view.businessKey,
        dueAt = view.dueAt.toWireInstant(),
        lockOwner = view.lockOwner,
        lockExpiresAt = null,
        doneAt = null,
        payload = null,
    )

/** 任务命令结果 → wire（写面回读只在核心发生，这里纯词表映射） */
internal fun taskStateOf(view: TaskView): TaskState =
    TaskState(
        taskId = view.taskId.toString(),
        state = enumOf(view.state, TaskState.State::valueOf) ?: TaskState.State.CREATED,
        instanceId = view.instanceId,
        businessKey = view.businessKey,
        nodeKey = view.nodeKey,
        nodeName = view.nodeName,
        assignee = view.assignee,
        rev = null,
    )

/** 办理结果 → wire（强终臂的任务随实例取消，无独立任务终态可读；实例视图由门面同一次回读给出） */
internal fun completeResultOf(completion: TaskCompletion): CompleteResult =
    when (val outcome = completion.outcome) {
        is CompletionOutcome.Completed ->
            CompleteResult(
                taskId = outcome.taskId.toString(),
                taskState = enumOf(outcome.taskState, CompleteResult.TaskState::valueOf) ?: CompleteResult.TaskState.COMPLETED,
                instanceState = instanceStateOf(completion.instance),
            )

        is CompletionOutcome.Terminated ->
            CompleteResult(
                taskId = outcome.taskId.toString(),
                taskState = CompleteResult.TaskState.CANCELLED_BY_TERMINATE,
                instanceState = instanceStateOf(completion.instance),
            )
    }
