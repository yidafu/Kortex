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
import dev.yidafu.kortex.flow.core.facade.FlowFacade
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
 * （requireHumanFlowActor）、wire 词表映射、单行调流程域单一门面 `FlowFacade`。
 *
 * 命令装配、授权闸、载荷校验、写后回读、读面投影与入参钳制一律在门面与它背后的编排服务里；
 * 本层不认识任何具体的 core 服务——「协议层只依赖一个接口」这条约束由 ArchUnit 机器钉住
 * （`FlowLayeringDependencyTest`：web 不得依赖 core 下任何 `*Service`）。
 */

@RestController
class FlowTaskController(
    private val flow: FlowFacade,
) : FlowApi {
    // ------------------------------------------------------------ 任务操作族

    override fun claimFlowTask(
        xActorId: String,
        taskId: String,
    ): ResponseEntity<TaskState> = ResponseEntity.ok(taskStateOf(flow.claimTask(taskIdOf(taskId), xActorId, idemKey = null)))

    override fun transferFlowTask(
        xActorId: String,
        taskId: String,
        flowTaskTransferRequest: FlowTaskTransferRequest,
    ): ResponseEntity<TaskState> =
        ResponseEntity.ok(
            taskStateOf(
                flow.transferTask(
                    taskId = taskIdOf(taskId),
                    actor = xActorId,
                    target = flowTaskTransferRequest.targetAssignee,
                    idemKey = null,
                ),
            ),
        )

    override fun addSignFlowTask(
        xActorId: String,
        taskId: String,
        flowTaskAddSignRequest: FlowTaskAddSignRequest,
    ): ResponseEntity<TaskState> =
        ResponseEntity.ok(
            taskStateOf(
                // 一期单签位（assignees 首元素）与空集合分码都在门面内，端点只搬 wire 字段
                flow.addSignTask(
                    taskId = taskIdOf(taskId),
                    actor = xActorId,
                    assignees = flowTaskAddSignRequest.assignees,
                    idemKey = null,
                ),
            ),
        )

    override fun completeFlowTask(
        xActorId: String,
        taskId: String,
        flowTaskCompleteRequest: FlowTaskCompleteRequest,
        idempotencyKey: String?,
    ): ResponseEntity<CompleteResult> =
        ResponseEntity.ok(
            completeResultOf(
                flow.completeTask(
                    TaskActionCommand(
                        taskId = taskIdOf(taskId),
                        actor = requireHumanFlowActor(),
                        idemKey = idempotencyKey,
                        vote = flowTaskCompleteRequest.vote.name,
                        comment = flowTaskCompleteRequest.comment,
                        rejectTarget = flowTaskCompleteRequest.rejectTarget,
                        rejectMode = wireRejectModeOf(flowTaskCompleteRequest.rejectMode),
                    ),
                ),
            ),
        )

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
        ResponseEntity.ok(
            taskPageOf(flow.todoTasks(xActorId, tab, TaskListQuery(sort, defKeys, keyword, page, size))),
        )

    override fun listFlowDoneTasks(
        xActorId: String,
        tab: String,
        sort: String?,
        defKeys: List<String>?,
        keyword: String?,
        page: Int,
        size: Int,
    ): ResponseEntity<TaskPage> =
        ResponseEntity.ok(
            taskPageOf(flow.doneTasks(xActorId, TaskListQuery(sort, defKeys, keyword, page, size))),
        )

    // ------------------------------------------------------------ 实例面

    override fun startFlowInstance(
        flowInstanceStartRequest: FlowInstanceStartRequest,
        idempotencyKey: String?,
    ): ResponseEntity<InstanceState> =
        ResponseEntity.ok(
            instanceStateOf(
                flow.startInstance(
                    businessKey = flowInstanceStartRequest.businessKey,
                    defKey = flowInstanceStartRequest.defKey,
                    actor = flowInstanceStartRequest.initiator,
                    idemKey = idempotencyKey,
                ),
            ),
        )

    override fun getFlowInstance(businessKey: String): ResponseEntity<InstanceState> =
        ResponseEntity.ok(instanceStateOf(flow.instance(businessKey)))

    override fun postFlowInstanceOperation(
        businessKey: String,
        flowInstanceOperationRequest: FlowInstanceOperationRequest,
        idempotencyKey: String?,
    ): ResponseEntity<InstanceState> =
        ResponseEntity.ok(
            instanceStateOf(
                flow.operateInstance(
                    InstanceOperationCommand(
                        businessKey = businessKey,
                        op = wireOperationOf(flowInstanceOperationRequest.op),
                        actor = requireHumanFlowActor(),
                        target = flowInstanceOperationRequest.target,
                        reason = flowInstanceOperationRequest.reason,
                        idemKey = idempotencyKey,
                    ),
                ),
            ),
        )

    override fun listFlowInstanceTimeline(
        businessKey: String,
        page: Int,
        size: Int,
        entryType: String?,
    ): ResponseEntity<TimelinePage> = ResponseEntity.ok(timelinePageOf(flow.timeline(businessKey, entryType, page, size)))

    // ------------------------------------------------------------ 死信运维（管理闸与 CAS 写都在门面背后的命令面）

    override fun replayFlowJob(
        jobId: String,
        jobOperationRequest: JobOperationRequest,
    ): ResponseEntity<JobState> = ResponseEntity.ok(jobStateOf(flow.replayDeadJob(jobIdOf(jobId), requireHumanFlowActor(), idemKey = null)))

    override fun discardFlowJob(
        jobId: String,
        jobOperationRequest: JobOperationRequest,
    ): ResponseEntity<JobState> =
        ResponseEntity.ok(jobStateOf(flow.discardDeadJob(jobIdOf(jobId), requireHumanFlowActor(), idemKey = null)))

    // ------------------------------------------------------------ 内部装配（wire 形状只在本层，投影族见 FlowTaskWireMappers）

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
