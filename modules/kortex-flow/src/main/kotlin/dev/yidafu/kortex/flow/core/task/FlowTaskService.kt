package dev.yidafu.kortex.flow.core.task

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.OperationsIr
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import java.time.OffsetDateTime

/*
 * F5 任务面编排（§2.7 任务 API 面的 core 服务层——命令落点 = §2.5.1 命令目录全经 CommandDispatcher，
 * I6 无旁路；查询 = 任务表直读不过命令。web 薄层随契约面批（/flow/tasks* 生成接口）落位）。
 *
 * complete 语义分派：vote REJECT 且节点 operations.rejectToNodes 非空且携目标 = REJECT 打回命令
 * （§2.7「REJECT + rejectMode = JUMP = 打回命令」）；否则 vote REJECT 原样走 TASK_COMPLETE
 * （审批型模板——驳回即投票，网关条件驱动分流，§2.3 元素卡）。
 */

/** 任务行视图（查询面载体——timeline / 待办已办；createdAt = kx_flow_task.created_at 库缺省盖戳） */
data class TaskView(
    val taskId: Long,
    val businessKey: String,
    val instanceId: String,
    val nodeKey: String,
    val nodeName: String?,
    val assignee: String?,
    val candidateUsers: List<String>,
    val state: String,
    val vote: String?,
    val claimAt: OffsetDateTime?,
    val completeAt: OffsetDateTime?,
    val createdAt: OffsetDateTime? = null,
)

/** 任务命令面入参（web 装配——actor = X-Actor-Id 规范快照；idemKey = Idempotency-Key 头） */
data class TaskActionCommand(
    val taskId: Long,
    val actor: String,
    val idemKey: String? = null,
    val newAssignee: String? = null,
    val vote: String? = null,
    val comment: String? = null,
    val rejectTarget: String? = null,
    val addedAssignee: String? = null,
)

class FlowTaskService(
    private val dispatcher: CommandDispatcher,
    private val queryRepo: FlowTaskQueryRepository,
    private val store: ExecutionStore,
    private val tx: TransactionExecutor,
) {
    /** 待办（tab 语义：CANDIDATE = 待签收 / CLAIMED = 已签收 / ALL = 全量；§2.7 排序筛选语义一期最小面） */
    fun todo(
        actor: String,
        tab: String = "ALL",
    ): List<TaskView> =
        queryRepo
            .activeTasksOfActor(actor)
            .filter {
                when (tab) {
                    "CANDIDATE" -> it.state == TaskState.CREATED.name
                    "CLAIMED" -> it.state == TaskState.CLAIMED.name
                    else -> true
                }
            }

    /** 已办（assignee 维度历史——含转办前后记录，§2.7 done 语义） */
    fun done(actor: String): List<TaskView> = queryRepo.doneTasksOfActor(actor)

    fun claim(cmd: TaskActionCommand): CommandReceipt =
        dispatcher.dispatch(
            FlowCommand.Claim(
                taskId = cmd.taskId,
                actor = cmd.actor,
                idemKey = cmd.idemKey,
            ),
        )

    fun transfer(cmd: TaskActionCommand): CommandReceipt {
        val target =
            cmd.newAssignee
                ?: throw KortexException(ErrorCodes.BAD_REQUEST, "转派目标处理人必填")
        return dispatcher.dispatch(
            FlowCommand.Transfer(
                taskId = cmd.taskId,
                newAssignee = target,
                actor = cmd.actor,
                idemKey = cmd.idemKey,
            ),
        )
    }

    fun addSign(cmd: TaskActionCommand): CommandReceipt {
        val target =
            cmd.addedAssignee
                ?: throw KortexException(ErrorCodes.BAD_REQUEST, "加签目标处理人必填")
        return dispatcher.dispatch(
            FlowCommand.AddSign(
                taskId = cmd.taskId,
                addedAssignee = target,
                actor = cmd.actor,
                idemKey = cmd.idemKey,
            ),
        )
    }

    /**
     * 办理提交（vote APPROVE/REJECT + 意见；驳回意见必填 8.2 强制项——任务面同口径）。
     */
    fun complete(cmd: TaskActionCommand): CommandReceipt {
        val vote =
            when (cmd.vote) {
                "APPROVE" -> Vote.APPROVE
                "REJECT" -> Vote.REJECT
                else -> throw KortexException(ErrorCodes.BAD_REQUEST, "vote 值域外（APPROVE / REJECT）：${cmd.vote}")
            }
        if (vote == Vote.REJECT && cmd.comment.isNullOrBlank()) {
            throw KortexException(ErrorCodes.BAD_REQUEST, "驳回意见必填（8.2 强制项）")
        }
        // REJECT + rejectToNodes 白名单节点 + 携目标 = 打回命令（JUMP 回跳）；否则驳回即投票
        val rejectTarget =
            cmd.rejectTarget?.takeIf { target ->
                rejectTargetsOf(cmd.taskId).contains(target)
            }
        return if (vote == Vote.REJECT && rejectTarget != null) {
            dispatcher.dispatch(
                FlowCommand.Reject(
                    taskId = cmd.taskId,
                    targetNodeKey = rejectTarget,
                    comment = cmd.comment.orEmpty(),
                    actor = cmd.actor,
                    idemKey = cmd.idemKey,
                ),
            )
        } else {
            dispatcher.dispatch(
                FlowCommand.TaskComplete(
                    taskId = cmd.taskId,
                    vote = vote,
                    comment = cmd.comment,
                    actor = cmd.actor,
                    idemKey = cmd.idemKey,
                ),
            )
        }
    }

    /** 实例轨迹（timeline 查询面最小位——任务维已办 + 活动历史；活动/运维联查随 F6 契约批） */
    fun timeline(businessKey: String): List<TaskView> = queryRepo.tasksOfBusiness(businessKey)

    // ------------------------------------------------------------ 内部装配

    /** 任务节点的打回白名单（rejectToNodes——空 = 可驳至任意已经过节点，命令侧守卫收口）；读面自带短事务——complete 命令路径无事务上下文 */
    private fun rejectTargetsOf(taskId: Long): Set<String> =
        tx.inTransaction {
            val businessKey = queryRepo.businessKeyOfTask(taskId) ?: return@inTransaction emptySet()
            val ir: ProcessIr = store.loadInstance(businessKey)?.ir ?: return@inTransaction emptySet()
            val nodeKey = queryRepo.nodeKeyOfTask(taskId) ?: return@inTransaction emptySet()
            val ops: OperationsIr? = ir.node(nodeKey)?.operations
            ops?.rejectToNodes?.toSet().orEmpty()
        }
}
