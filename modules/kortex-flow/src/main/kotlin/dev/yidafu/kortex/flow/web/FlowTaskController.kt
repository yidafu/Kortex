package dev.yidafu.kortex.flow.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.CompleteResult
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
import dev.yidafu.kortex.design.api.model.TimelinePage
import dev.yidafu.kortex.design.api.rest.FlowApi
import dev.yidafu.kortex.flow.core.scheduler.FlowDeadJobService
import dev.yidafu.kortex.flow.core.task.FlowInstanceQueryService
import dev.yidafu.kortex.flow.core.task.FlowTaskQueryService
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.core.task.InstanceOperationCommand
import dev.yidafu.kortex.flow.core.task.InstanceOperationKind
import dev.yidafu.kortex.flow.core.task.RejectMode
import dev.yidafu.kortex.flow.core.task.TaskActionCommand
import dev.yidafu.kortex.flow.core.task.TaskListQuery
import dev.yidafu.kortex.flow.web.mapper.completeResultOf
import dev.yidafu.kortex.flow.web.mapper.instanceStateOf
import dev.yidafu.kortex.flow.web.mapper.jobStateOf
import dev.yidafu.kortex.flow.web.mapper.taskPageOf
import dev.yidafu.kortex.flow.web.mapper.taskStateOf
import dev.yidafu.kortex.flow.web.mapper.timelinePageOf
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * F5 任务面 / 运行面 web 薄层（流程域契约——运行面随 F5）：本层只做三件事——身份提取
 * （requireHumanFlowActor）、wire 词表映射、单行调核心门面。命令装配、授权闸、载荷校验、写后回读、
 * 读面投影与入参钳制一律在核心门面（写面 = FlowTaskService，清单读面 = FlowTaskQueryService，
 * 实例与轨迹读面 = FlowInstanceQueryService，死信运维 = FlowDeadJobService）。
 */

@RestController
class FlowTaskController(
    private val tasks: FlowTaskService,
    private val taskQuery: FlowTaskQueryService,
    private val instanceQuery: FlowInstanceQueryService,
    private val deadJobs: FlowDeadJobService,
) : FlowApi {
    // ------------------------------------------------------------ 任务操作族

    override fun claimFlowTask(
        xActorId: String,
        taskId: String,
    ): ResponseEntity<TaskState> = ResponseEntity.ok(taskStateOf(tasks.claim(TaskActionCommand(taskIdOf(taskId), xActorId))))

    override fun transferFlowTask(
        xActorId: String,
        taskId: String,
        flowTaskTransferRequest: FlowTaskTransferRequest,
    ): ResponseEntity<TaskState> =
        ResponseEntity.ok(
            taskStateOf(
                tasks.transfer(
                    TaskActionCommand(taskIdOf(taskId), xActorId, newAssignee = flowTaskTransferRequest.targetAssignee),
                ),
            ),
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
        return ResponseEntity.ok(taskStateOf(tasks.addSign(TaskActionCommand(taskIdOf(taskId), xActorId, addedAssignee = target))))
    }

    override fun completeFlowTask(
        xActorId: String,
        taskId: String,
        flowTaskCompleteRequest: FlowTaskCompleteRequest,
        idempotencyKey: String?,
    ): ResponseEntity<CompleteResult> {
        val outcome =
            tasks.complete(
                TaskActionCommand(
                    taskId = taskIdOf(taskId),
                    actor = requireHumanFlowActor(),
                    idemKey = idempotencyKey,
                    vote = flowTaskCompleteRequest.vote.name,
                    comment = flowTaskCompleteRequest.comment,
                    rejectTarget = flowTaskCompleteRequest.rejectTarget,
                    rejectMode = wireRejectModeOf(flowTaskCompleteRequest.rejectMode),
                ),
            )
        return ResponseEntity.ok(completeResultOf(outcome, instanceStateOf(instanceQuery.view(outcome.businessKey))))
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
    ): ResponseEntity<TaskPage> =
        ResponseEntity.ok(taskPageOf(taskQuery.todo(xActorId, tab, TaskListQuery(sort, defKeys, keyword, page, size))))

    override fun listFlowDoneTasks(
        xActorId: String,
        tab: String,
        sort: String?,
        defKeys: List<String>?,
        keyword: String?,
        page: Int,
        size: Int,
    ): ResponseEntity<TaskPage> = ResponseEntity.ok(taskPageOf(taskQuery.done(xActorId, TaskListQuery(sort, defKeys, keyword, page, size))))

    // ------------------------------------------------------------ 实例面

    override fun startFlowInstance(
        flowInstanceStartRequest: FlowInstanceStartRequest,
        idempotencyKey: String?,
    ): ResponseEntity<InstanceState> {
        tasks.start(
            businessKey = flowInstanceStartRequest.businessKey,
            defKey = flowInstanceStartRequest.defKey,
            actor = flowInstanceStartRequest.initiator,
            idemKey = idempotencyKey,
        )
        return ResponseEntity.ok(instanceStateOf(instanceQuery.view(flowInstanceStartRequest.businessKey)))
    }

    override fun getFlowInstance(businessKey: String): ResponseEntity<InstanceState> =
        ResponseEntity.ok(instanceStateOf(instanceQuery.view(businessKey)))

    override fun postFlowInstanceOperation(
        businessKey: String,
        flowInstanceOperationRequest: FlowInstanceOperationRequest,
        idempotencyKey: String?,
    ): ResponseEntity<InstanceState> {
        tasks.instanceOperation(
            InstanceOperationCommand(
                businessKey = businessKey,
                op = wireOperationOf(flowInstanceOperationRequest.op),
                actor = requireHumanFlowActor(),
                target = flowInstanceOperationRequest.target,
                reason = flowInstanceOperationRequest.reason,
                idemKey = idempotencyKey,
            ),
        )
        return ResponseEntity.ok(instanceStateOf(instanceQuery.view(businessKey)))
    }

    override fun listFlowInstanceTimeline(
        businessKey: String,
        page: Int,
        size: Int,
        entryType: String?,
    ): ResponseEntity<TimelinePage> = ResponseEntity.ok(timelinePageOf(instanceQuery.timeline(businessKey, entryType, page, size)))

    // ------------------------------------------------------------ 死信运维（管理闸与 CAS 写都在命令面）

    override fun replayFlowJob(
        jobId: String,
        jobOperationRequest: JobOperationRequest,
    ): ResponseEntity<JobState> = ResponseEntity.ok(jobStateOf(deadJobs.replay(jobIdOf(jobId), requireHumanFlowActor())))

    override fun discardFlowJob(
        jobId: String,
        jobOperationRequest: JobOperationRequest,
    ): ResponseEntity<JobState> = ResponseEntity.ok(jobStateOf(deadJobs.discard(jobIdOf(jobId), requireHumanFlowActor())))

    // ------------------------------------------------------------ 内部装配（投影族见 FlowTaskWireMappers，读面与钳制见 core 门面）

    private fun taskIdOf(taskId: String): Long = taskId.toLongOrNull() ?: throw KortexException(ErrorCodes.BAD_REQUEST, "任务 id 非法：$taskId")

    private fun jobIdOf(jobId: String): Long = jobId.toLongOrNull() ?: throw KortexException(ErrorCodes.BAD_REQUEST, "作业 id 非法：$jobId")
}

/** wire 词表 → 领域词表（穷举 when：契约加分型时编译器点名，不靠名字解析静默降级） */
private fun wireRejectModeOf(mode: FlowTaskCompleteRequest.RejectMode?): RejectMode? =
    when (mode) {
        null -> null
        FlowTaskCompleteRequest.RejectMode.JUMP -> RejectMode.JUMP
        FlowTaskCompleteRequest.RejectMode.TERMINATE -> RejectMode.TERMINATE
    }

private fun wireOperationOf(op: FlowInstanceOperationRequest.Op): InstanceOperationKind =
    when (op) {
        FlowInstanceOperationRequest.Op.SKIP -> InstanceOperationKind.SKIP
        FlowInstanceOperationRequest.Op.FORCE_TERMINATE -> InstanceOperationKind.FORCE_TERMINATE
        FlowInstanceOperationRequest.Op.SUSPEND -> InstanceOperationKind.SUSPEND
        FlowInstanceOperationRequest.Op.RESUME -> InstanceOperationKind.RESUME
        FlowInstanceOperationRequest.Op.RECALL -> InstanceOperationKind.RECALL
    }
