package dev.yidafu.kortex.flow.web

import dev.yidafu.kortex.design.api.model.JobState
import dev.yidafu.kortex.design.api.model.TaskPage
import dev.yidafu.kortex.design.api.model.TaskSummary
import dev.yidafu.kortex.design.api.model.TimelineEntry
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceSnapshot
import dev.yidafu.kortex.flow.core.task.TaskView
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import kotlinx.datetime.Instant
import org.springframework.http.ResponseEntity

/*
 * F5 任务面 wire 投影族（2026-12-06 行数预算拆分批自 FlowTaskController 拆出——端点层与投影层分离；
 * web 协议层 kover 排除口径按 package 生效）。清单过滤/轨迹/作业态投影纯函数无状态，
 * store 经参数注入（defKey 过滤需实例装载）。
 */

/** 任务清单查询面入参束（web 面——detekt LongParameterList 收参对象） */
internal data class TaskListFace(
    val sort: String?,
    val defKeys: List<String>?,
    val keyword: String?,
    val page: Int,
    val size: Int,
)

internal fun todoPage(
    views: List<TaskView>,
    face: TaskListFace,
    store: ExecutionStore,
): ResponseEntity<TaskPage> {
    val defKeyByBusiness =
        if (face.defKeys.isNullOrEmpty()) {
            emptyMap()
        } else {
            val wanted = face.defKeys.toSet()
            views
                .map { it.businessKey }
                .distinct()
                .associateWith { store.loadInstance(it)?.defKey }
                .filterValues { it != null && it in wanted }
        }
    val filtered =
        views
            .filter { defKeyByBusiness.isEmpty() || defKeyByBusiness[it.businessKey] != null }
            .filter {
                face.keyword.isNullOrBlank() ||
                    it.businessKey.contains(face.keyword, true) ||
                    it.nodeName.orEmpty().contains(face.keyword, true)
            }.let {
                when (face.sort) {
                    "LONGEST_STAY" -> it.sortedBy { v -> createdAtOf(v) }

                    // DEADLINE（工单截止升序）权威在 runtime 主表——flow 面降级缺省序，注记 §2.7
                    else -> it
                }
            }
    val total = filtered.size.toLong()
    val items =
        filtered.drop((face.page - 1) * face.size).take(face.size).map { it.toWireSummary(defKeyByBusiness[it.businessKey]) }
    return ResponseEntity.ok(
        TaskPage(
            items = items,
            page = face.page,
            propertySize = face.size,
            total = total,
            totalPages = totalPages(total, face.size),
        ),
    )
}

internal fun TaskView.toWireSummary(defKey: String?): TaskSummary =
    TaskSummary(
        taskId = taskId.toString(),
        instanceId = instanceId,
        businessKey = businessKey,
        nodeKey = nodeKey,
        state = enumOf(state, TaskSummary.State::valueOf) ?: TaskSummary.State.CREATED,
        createdAt = createdAtOf(this),
        defKey = defKey,
        nodeName = nodeName,
        assignee = assignee,
        claimAt = claimAt?.toWireInstant(),
        completeAt = completeAt?.toWireInstant(),
        vote = vote,
        businessTitle = null,
        businessDeptName = null,
        businessWoTypeCode = null,
        businessDeadlineAt = null,
    )

/** 创建时刻单源（created_at 库缺省盖戳；历史行回落 completeAt） */
internal fun createdAtOf(view: TaskView): Instant =
    (view.createdAt ?: view.claimAt ?: view.completeAt)?.toWireInstant() ?: Instant.fromEpochMilliseconds(0)

/** 轨迹（§2.10 活动/任务/审批/运维联查——一期 ACTIVITY + TASK 两族；APPROVAL 悬置 §7-11、
 * OPERATION 随 F6 transition_log 读面批） */
internal fun timelineOf(snapshot: InstanceSnapshot): List<TimelineEntry> {
    val nodeNameOf = { key: String -> snapshot.ir.node(key)?.name }
    val activities =
        snapshot.hiActivities.map { hi ->
            TimelineEntry(
                entryType = TimelineEntry.EntryType.ACTIVITY,
                occurredAt = hi.completedAt,
                seq = null,
                nodeKey = hi.activityId,
                nodeName = nodeNameOf(hi.activityId),
                actor = null,
                state = hi.finalState?.name,
                vote = null,
                comment = null,
                reason = null,
                detail = null,
            )
        }
    val hiTasks =
        snapshot.hiTasks.map { hi ->
            TimelineEntry(
                entryType = TimelineEntry.EntryType.TASK,
                occurredAt = hi.completedAt,
                seq = null,
                nodeKey = hi.nodeKey,
                nodeName = nodeNameOf(hi.nodeKey),
                actor = hi.assignee,
                state = "COMPLETED",
                vote = hi.vote?.name,
                comment = hi.comment,
                reason = null,
                detail = null,
            )
        }
    val liveTasks =
        snapshot.tasks
            .filter { it.state.name == "CREATED" || it.state.name == "CLAIMED" }
            .map { task ->
                TimelineEntry(
                    entryType = TimelineEntry.EntryType.TASK,
                    occurredAt =
                        snapshot.activityInsts
                            .firstOrNull { it.id == task.activityInstId }
                            ?.enteredAt
                            ?: snapshot.root().startedAt,
                    seq = null,
                    nodeKey = task.nodeKey,
                    nodeName = task.nodeName,
                    actor = task.assignee,
                    state = task.state.name,
                    vote = null,
                    comment = null,
                    reason = null,
                    detail = null,
                )
            }
    return activities + hiTasks + liveTasks
}

internal fun jobStateOf(row: FlowJobOpsRepository.JobWireRow?): JobState {
    val job =
        row ?: throw dev.yidafu.kortex.common.api.KortexException(
            dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes.OPERATION_NOT_ALLOWED,
            "作业行已终结或不存在",
        )
    return JobState(
        jobId = job.id.toString(),
        jobType = if (job.type == "TIMEOUT_ACTION") JobState.JobType.ASYNC else JobState.JobType.TIMER,
        state = enumOf(job.state, JobState.State::valueOf) ?: JobState.State.DEAD,
        retryCount = job.retryCount,
        instanceId = job.instanceId,
        businessKey = job.businessKey,
        dueAt = job.dueAt.toWireInstant(),
        lockOwner = job.lockOwner,
        lockExpiresAt = null,
        doneAt = null,
        payload = null,
    )
}
