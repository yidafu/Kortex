package dev.yidafu.kortex.flow.web

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.CompleteResult
import dev.yidafu.kortex.design.api.model.FlowActivityState
import dev.yidafu.kortex.design.api.model.FlowInstanceOperationRequest
import dev.yidafu.kortex.design.api.model.FlowInstanceStartRequest
import dev.yidafu.kortex.design.api.model.FlowTaskAddSignRequest
import dev.yidafu.kortex.design.api.model.FlowTaskCompleteRequest
import dev.yidafu.kortex.design.api.model.FlowTaskTransferRequest
import dev.yidafu.kortex.design.api.model.InstanceState
import dev.yidafu.kortex.design.api.model.JobOperationRequest
import dev.yidafu.kortex.design.api.model.JobState
import dev.yidafu.kortex.design.api.model.TaskPage
import dev.yidafu.kortex.design.api.model.TaskState
import dev.yidafu.kortex.design.api.model.TaskSummary
import dev.yidafu.kortex.design.api.model.TimelineEntry
import dev.yidafu.kortex.design.api.model.TimelinePage
import dev.yidafu.kortex.design.api.rest.FlowApi
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceSnapshot
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.core.task.TaskActionCommand
import dev.yidafu.kortex.flow.core.task.TaskView
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * F5 任务面 / 运行面 web 薄层（流程域 §2.10 契约——运行面随 F5；命令全经 CommandDispatcher，
 * I6 无旁路；查询直读不过命令）。complete 语义分派在 FlowTaskService（REJECT 打回 JUMP /
 * 驳回即投票两臂）；rejectMode = TERMINATE 映射 ForceTerminate（强终全树——实例终态事件桥
 * 反向驱动工单 REJECT，与驳回即投票同汇）。formData 提交集一期不消费（E18 onTaskSubmit
 * 跨域写单编排随任务面联调批，spec 注记）。
 */

@RestController
@Suppress("LongParameterList") // web 薄层 DI 面——构造参数即依赖清单（命令/查询/仓/事务桥七点）
class FlowTaskController(
    private val tasks: FlowTaskService,
    private val dispatcher: CommandDispatcher,
    private val store: ExecutionStore,
    private val queryRepo: FlowTaskQueryRepository,
    private val jobOps: FlowJobOpsRepository,
    private val definitions: ProcessDefinitionRepository,
    private val tx: TransactionExecutor,
) : FlowApi {
    // ------------------------------------------------------------ 任务操作族

    override fun claimFlowTask(
        xActorId: String,
        taskId: String,
    ): ResponseEntity<TaskState> = ResponseEntity.ok(taskStateOf(taskIdOf(taskId)) { tasks.claim(TaskActionCommand(it, xActorId)) })

    override fun transferFlowTask(
        xActorId: String,
        taskId: String,
        flowTaskTransferRequest: FlowTaskTransferRequest,
    ): ResponseEntity<TaskState> =
        ResponseEntity.ok(
            taskStateOf(taskIdOf(taskId)) {
                tasks.transfer(TaskActionCommand(it, xActorId, newAssignee = flowTaskTransferRequest.targetAssignee))
            },
        )

    override fun addSignFlowTask(
        xActorId: String,
        taskId: String,
        flowTaskAddSignRequest: FlowTaskAddSignRequest,
    ): ResponseEntity<TaskState> {
        // 一期单签位：assignees 首元素（FRONT/BACK × SERIAL/PARALLEL/ORSIGN 多签位词表随 F3 MI 批）
        val target =
            flowTaskAddSignRequest.assignees.firstOrNull()
                ?: throw KortexException(ErrorCodes.BAD_REQUEST, "加签目标处理人必填（assignees 空）")
        return ResponseEntity.ok(
            taskStateOf(taskIdOf(taskId)) {
                tasks.addSign(TaskActionCommand(it, xActorId, addedAssignee = target))
            },
        )
    }

    override fun completeFlowTask(
        xActorId: String,
        taskId: String,
        flowTaskCompleteRequest: FlowTaskCompleteRequest,
        idempotencyKey: String?,
    ): ResponseEntity<CompleteResult> {
        val id = taskIdOf(taskId)
        val comment = flowTaskCompleteRequest.comment
        if (flowTaskCompleteRequest.rejectMode == FlowTaskCompleteRequest.RejectMode.TERMINATE) {
            if (comment.isNullOrBlank()) {
                throw KortexException(ErrorCodes.BAD_REQUEST, "驳回意见必填（8.2 强制项）")
            }
            val businessKey =
                tx.inTransaction { queryRepo.businessKeyOfTask(id) }
                    ?: throw KortexException(FlowErrorCodes.TASK_NOT_FOUND, "任务不存在：$taskId")
            dispatcher.dispatch(
                FlowCommand.ForceTerminate(
                    businessKey = businessKey,
                    comment = comment,
                    actor = xActorId,
                    idemKey = idempotencyKey,
                ),
            )
            return ResponseEntity.ok(
                CompleteResult(
                    taskId = taskId,
                    taskState = CompleteResult.TaskState.CANCELLED_BY_TERMINATE,
                    instanceState = instanceStateOf(businessKey),
                ),
            )
        }
        val receipt =
            tasks.complete(
                TaskActionCommand(
                    taskId = id,
                    actor = xActorId,
                    idemKey = idempotencyKey,
                    vote = flowTaskCompleteRequest.vote.name,
                    comment = flowTaskCompleteRequest.comment,
                    rejectTarget = flowTaskCompleteRequest.rejectTarget,
                ),
            )
        // 命令成功后状态回读（幂等重放同型——完成态或取消分码）
        val state =
            tx.inTransaction { queryRepo.taskOf(id)?.state }
                ?: "COMPLETED"
        return ResponseEntity.ok(
            CompleteResult(
                taskId = taskId,
                taskState = enumOf(state, CompleteResult.TaskState::valueOf) ?: CompleteResult.TaskState.COMPLETED,
                instanceState = instanceStateOf(receipt.businessKey),
            ),
        )
    }

    // ------------------------------------------------------------ 任务查询族

    override fun listFlowTodoTasks(
        xActorId: String,
        tab: String,
        sort: String?,
        defKeys: List<String>?,
        keyword: String?,
        page: Int,
        size: Int,
    ): ResponseEntity<TaskPage> = tx.inTransaction { todoPage(tasks.todo(xActorId, tab), TaskListFace(sort, defKeys, keyword, page, size)) }

    override fun listFlowDoneTasks(
        xActorId: String,
        tab: String,
        sort: String?,
        defKeys: List<String>?,
        keyword: String?,
        page: Int,
        size: Int,
    ): ResponseEntity<TaskPage> = tx.inTransaction { todoPage(tasks.done(xActorId), TaskListFace(sort, defKeys, keyword, page, size)) }

    // ------------------------------------------------------------ 实例面

    override fun startFlowInstance(
        flowInstanceStartRequest: FlowInstanceStartRequest,
        idempotencyKey: String?,
    ): ResponseEntity<InstanceState> {
        dispatcher.dispatch(
            FlowCommand.Start(
                businessKey = flowInstanceStartRequest.businessKey,
                defKey = flowInstanceStartRequest.defKey,
                actor = flowInstanceStartRequest.initiator,
                idemKey = idempotencyKey,
            ),
        )
        return ResponseEntity.ok(instanceStateOf(flowInstanceStartRequest.businessKey))
    }

    override fun getFlowInstance(businessKey: String): ResponseEntity<InstanceState> = ResponseEntity.ok(instanceStateOf(businessKey))

    override fun postFlowInstanceOperation(
        businessKey: String,
        flowInstanceOperationRequest: FlowInstanceOperationRequest,
        idempotencyKey: String?,
    ): ResponseEntity<InstanceState> {
        // 运维族 actor：生成接口无 X-Actor-Id 形参——过滤器装配位取用（缺省机器主体，reason 已审计锚）
        val actor = ActorContext.get()?.username ?: "sys:flow-ops"
        when (flowInstanceOperationRequest.op) {
            FlowInstanceOperationRequest.Op.SKIP -> {
                val target =
                    flowInstanceOperationRequest.target
                        ?: throw KortexException(ErrorCodes.BAD_REQUEST, "SKIP 目标节点必填（target）")
                val snapshot = requireSnapshot(businessKey)
                val source =
                    snapshot.activityInsts
                        .firstOrNull { it.state == ActivityInstState.ACTIVE && it.miRole == null }
                        ?: snapshot.activityInsts.firstOrNull { it.state == ActivityInstState.ACTIVE }
                        ?: throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "无活动停留点可跳步")
                dispatcher.dispatch(
                    FlowCommand.Skip(
                        sourceActivityInstId = source.id,
                        targetNodeKey = target,
                        comment = flowInstanceOperationRequest.reason,
                        actor = actor,
                        idemKey = idempotencyKey,
                    ),
                )
            }

            FlowInstanceOperationRequest.Op.FORCE_TERMINATE ->
                dispatcher.dispatch(
                    FlowCommand.ForceTerminate(businessKey, flowInstanceOperationRequest.reason, actor, idempotencyKey),
                )

            FlowInstanceOperationRequest.Op.SUSPEND ->
                dispatcher.dispatch(FlowCommand.Suspend(businessKey, actor, idempotencyKey))

            FlowInstanceOperationRequest.Op.RESUME ->
                dispatcher.dispatch(FlowCommand.Resume(businessKey, actor, idempotencyKey))

            FlowInstanceOperationRequest.Op.RECALL ->
                dispatcher.dispatch(
                    FlowCommand.Recall(businessKey, flowInstanceOperationRequest.reason, actor, idempotencyKey),
                )
        }
        return ResponseEntity.ok(instanceStateOf(businessKey))
    }

    override fun listFlowInstanceTimeline(
        businessKey: String,
        page: Int,
        size: Int,
        entryType: String?,
    ): ResponseEntity<TimelinePage> {
        val snapshot = requireSnapshot(businessKey)
        val all =
            timelineOf(snapshot)
                .filter { entryType == null || it.entryType.value == entryType }
                .sortedWith(compareBy({ it.occurredAt }, { it.seq ?: 0 }))
        val seq = all.mapIndexed { index, entry -> entry.copy(seq = index + 1L) }
        val total = seq.size.toLong()
        return ResponseEntity.ok(
            TimelinePage(
                items = seq.drop((page - 1) * size).take(size),
                page = page,
                propertySize = size,
                total = total,
                totalPages = totalPages(total, size),
            ),
        )
    }

    // ------------------------------------------------------------ 死信管理

    override fun replayFlowJob(
        jobId: String,
        jobOperationRequest: JobOperationRequest,
    ): ResponseEntity<JobState> {
        val id = jobIdOf(jobId)
        jobRowOf(id, "重放")
        jobOps.replayDead(id, OffsetDateTime.now(ZoneOffset.UTC))
        return ResponseEntity.ok(jobStateOf(tx.inTransaction { jobOps.findJob(id) }))
    }

    override fun discardFlowJob(
        jobId: String,
        jobOperationRequest: JobOperationRequest,
    ): ResponseEntity<JobState> {
        val id = jobIdOf(jobId)
        jobRowOf(id, "丢弃")
        jobOps.discard(id)
        return ResponseEntity.ok(jobStateOf(tx.inTransaction { jobOps.findJob(id) }))
    }

    // ------------------------------------------------------------ 内部装配

    /** 任务清单查询面入参束（web 面——detekt LongParameterList 收参对象） */
    private data class TaskListFace(
        val sort: String?,
        val defKeys: List<String>?,
        val keyword: String?,
        val page: Int,
        val size: Int,
    )

    private fun todoPage(
        views: List<TaskView>,
        face: TaskListFace,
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

    private fun TaskView.toWireSummary(defKey: String?): TaskSummary =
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
    private fun createdAtOf(view: TaskView): Instant =
        (view.createdAt ?: view.claimAt ?: view.completeAt)?.toWireInstant() ?: Instant.fromEpochMilliseconds(0)

    /** 命令后状态回读（命令成功 → 重查任务行——claim/transfer/addSign 共用） */
    private fun taskStateOf(
        taskId: Long,
        dispatch: (Long) -> CommandReceipt,
    ): TaskState {
        dispatch(taskId)
        val view =
            tx.inTransaction { queryRepo.taskOf(taskId) }
                ?: throw KortexException(FlowErrorCodes.TASK_NOT_FOUND, "任务不存在：$taskId")
        return TaskState(
            taskId = taskId.toString(),
            state = enumOf(view.state, TaskState.State::valueOf) ?: TaskState.State.CREATED,
            instanceId = view.instanceId,
            businessKey = view.businessKey,
            nodeKey = view.nodeKey,
            nodeName = view.nodeName,
            assignee = view.assignee,
            rev = null,
        )
    }

    private fun instanceStateOf(businessKey: String): InstanceState {
        val snapshot = requireSnapshot(businessKey)
        val root = snapshot.root()
        val assigneeByInst = snapshot.tasks.associate { it.activityInstId to it.assignee }
        return InstanceState(
            businessKey = businessKey,
            defKey = snapshot.defKey,
            state = enumOf(root.state.name, InstanceState.State::valueOf) ?: InstanceState.State.RUNNING,
            startedAt = root.startedAt,
            instanceId = root.instanceId,
            defVersion = snapshot.version,
            initiator = root.startedBy,
            endedAt = root.endedAt,
            activities =
                snapshot.activityInsts.map { inst ->
                    FlowActivityState(
                        activityId = inst.activityId,
                        state = enumOf(inst.state.name, FlowActivityState.State::valueOf) ?: FlowActivityState.State.ACTIVE,
                        activityName = snapshot.ir.node(inst.activityId)?.name,
                        assignee = assigneeByInst[inst.id],
                        enteredAt = inst.enteredAt,
                        miTotal = inst.miTotal.takeIf { v -> v > 0 },
                        miActive = inst.miActive.takeIf { v -> inst.miTotal > 0 },
                        miCompleted = inst.miCompleted.takeIf { v -> inst.miTotal > 0 },
                    )
                },
            di = diOf(snapshot),
        )
    }

    /** di 图形投影（§2.10「InstanceState 含 di 供流程进度卡」——bpmnXml 包一 JSON 对象承载） */
    private fun diOf(snapshot: InstanceSnapshot) =
        tx
            .inTransaction { definitions.findVersion(snapshot.defKey, snapshot.version) }
            ?.bpmnXml
            ?.let { xml -> buildJsonObject { put("bpmnXml", xml) } }

    /** 轨迹（§2.10 活动/任务/审批/运维联查——一期 ACTIVITY + TASK 两族；APPROVAL 悬置 §7-11、
     *  OPERATION 随 F6 transition_log 读面批） */
    private fun timelineOf(snapshot: InstanceSnapshot): List<TimelineEntry> {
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

    private fun jobStateOf(row: FlowJobOpsRepository.JobWireRow?): JobState {
        val job =
            row ?: throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "作业行已终结或不存在")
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

    private fun requireSnapshot(businessKey: String): InstanceSnapshot =
        tx.inTransaction { store.loadInstance(businessKey) }
            ?: throw KortexException(FlowErrorCodes.INSTANCE_NOT_FOUND, "实例不存在：$businessKey")

    private fun jobRowOf(
        id: Long,
        action: String,
    ): FlowJobOpsRepository.JobWireRow {
        val job = tx.inTransaction { jobOps.findJob(id) } ?: throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "作业不存在：#$id")
        if (job.state != "DEAD") {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "仅 DEAD 作业可$action：当前 ${job.state}")
        }
        return job
    }

    private fun taskIdOf(taskId: String): Long = taskId.toLongOrNull() ?: throw KortexException(ErrorCodes.BAD_REQUEST, "任务 id 非法：$taskId")

    private fun jobIdOf(jobId: String): Long = jobId.toLongOrNull() ?: throw KortexException(ErrorCodes.BAD_REQUEST, "作业 id 非法：$jobId")

    private fun totalPages(
        total: Long,
        size: Int,
    ): Int = ((total + size - 1) / size).toInt()

    /** 词表值 → 枚举安全窄化（库值越表 = 兜底而非抛——读面宽容） */
    private inline fun <reified E : Enum<E>> enumOf(
        value: String,
        parse: (String) -> E,
    ): E? = runCatching { parse(value) }.getOrNull()

    private fun java.time.OffsetDateTime.toWireInstant(): Instant = Instant.fromEpochMilliseconds(toInstant().toEpochMilli())
}
