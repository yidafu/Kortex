package dev.yidafu.kortex.flow.core.task

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.OperationsIr
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.core.kernel.ports.FlowOperationsAccess
import dev.yidafu.kortex.flow.core.kernel.ports.requireAdministrator
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import java.time.OffsetDateTime

/*
 * F5 任务面编排（任务 API 面的 core 服务层——**任务 / 实例写面的唯一入口**：命令落点 = 命令目录
 * 全经 CommandDispatcher，I6 无旁路；查询 = 任务表直读不过命令（写后回读用；清单读面在
 * FlowTaskQueryService，实例与轨迹读面在 FlowInstanceQueryService——读写各自成面，不互相牵制）。
 * 协议层只做词表映射与身份提取，
 * 授权、载荷校验、跳步源选择与命令后状态回读全部在这里——嵌入式调用方与 REST 面同一条路，
 * 谁都不能绕过管理员闸直接改流程状态。
 *
 * complete 语义分派：vote REJECT 且节点 operations.rejectToNodes 非空且携目标 = REJECT 打回命令
 * （REJECT + rejectMode = JUMP = 打回命令）；rejectMode = TERMINATE = 强终变体（管理员专属，
 * 强终全树——实例终态事件桥反向驱动工单 REJECT，与驳回即投票同汇）；否则 vote REJECT 原样走
 * TASK_COMPLETE（审批型模板——驳回即投票，网关条件驱动分流）。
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

/** 驳回分型（缺省 JUMP = 打回命令；TERMINATE = 强终变体，管理员专属） */
enum class RejectMode {
    JUMP,
    TERMINATE,
}

/** 实例运维操作领域词表（撤回是发起人自用面，其余是管理型操作） */
enum class InstanceOperationKind {
    SKIP,
    FORCE_TERMINATE,
    SUSPEND,
    RESUME,
    RECALL,
}

/**
 * 实例运维操作入参束（actor = 已由协议层确认的人工主体）。
 * reason 非空 = 审计留痕必填的口径下移——运维动作没有理由就不该构造得出命令入参。
 */
data class InstanceOperationCommand(
    val businessKey: String,
    val op: InstanceOperationKind,
    val actor: String,
    val target: String? = null,
    val reason: String,
    val idemKey: String? = null,
)

/**
 * 办理结论（领域载体）。
 * trigger = 命令回执的触发器名——「这次办理到底走了哪条臂」（投票 COMPLETE / 打回 REJECT_SCOPE /
 * 强终 FORCE_TERMINATE）对调用方是可判别事实，不能只留在内核回执里。
 */
sealed interface CompletionOutcome {
    val businessKey: String
    val trigger: String

    /** 常规臂：命令后任务行回读（taskState = 任务态词表名，行已不可读时取完成态兜底） */
    data class Completed(
        val taskId: Long,
        val taskState: String,
        override val trigger: String,
        override val businessKey: String,
    ) : CompletionOutcome

    /** 强终臂：任务随实例取消，无独立任务终态可读 */
    data class Terminated(
        val taskId: Long,
        override val trigger: String,
        override val businessKey: String,
    ) : CompletionOutcome
}

/** 任务命令面入参（actor = 规范快照操作人；idemKey = Idempotency-Key 头） */
data class TaskActionCommand(
    val taskId: Long,
    val actor: String,
    val idemKey: String? = null,
    val newAssignee: String? = null,
    val vote: String? = null,
    val comment: String? = null,
    val rejectTarget: String? = null,
    val addedAssignee: String? = null,
    val rejectMode: RejectMode? = null,
)

class FlowTaskService(
    private val dispatcher: CommandDispatcher,
    private val queryRepo: FlowTaskQueryRepository,
    private val store: ExecutionStore,
    private val tx: TransactionExecutor,
    private val access: FlowOperationsAccess,
) {
    /** 发起实例（一单据一实例；定义缺失 / 挂起 / 重复发起三守卫在命令前置校验） */
    fun start(
        businessKey: String,
        defKey: String,
        actor: String,
        idemKey: String? = null,
    ): CommandReceipt = dispatcher.dispatch(FlowCommand.Start(businessKey = businessKey, defKey = defKey, actor = actor, idemKey = idemKey))

    fun claim(cmd: TaskActionCommand): TaskView =
        afterTaskCommand(cmd.taskId) {
            dispatcher.dispatch(
                FlowCommand.Claim(
                    taskId = cmd.taskId,
                    actor = cmd.actor,
                    idemKey = cmd.idemKey,
                ),
            )
        }

    fun transfer(cmd: TaskActionCommand): TaskView {
        val target =
            cmd.newAssignee
                ?: throw KortexException(ErrorCodes.BAD_REQUEST, "转派目标处理人必填")
        return afterTaskCommand(cmd.taskId) {
            dispatcher.dispatch(
                FlowCommand.Transfer(
                    taskId = cmd.taskId,
                    newAssignee = target,
                    actor = cmd.actor,
                    idemKey = cmd.idemKey,
                ),
            )
        }
    }

    fun addSign(cmd: TaskActionCommand): TaskView {
        val target =
            cmd.addedAssignee
                ?: throw KortexException(ErrorCodes.BAD_REQUEST, "加签目标处理人必填")
        return afterTaskCommand(cmd.taskId) {
            dispatcher.dispatch(
                FlowCommand.AddSign(
                    taskId = cmd.taskId,
                    addedAssignee = target,
                    actor = cmd.actor,
                    idemKey = cmd.idemKey,
                ),
            )
        }
    }

    /**
     * 办理提交（vote APPROVE/REJECT + 意见；驳回意见必填 8.2 强制项——任务面同口径）。
     * 强终变体先过管理员闸再看载荷——越权者不该知道缺哪个字段。
     */
    fun complete(cmd: TaskActionCommand): CompletionOutcome {
        if (cmd.rejectMode == RejectMode.TERMINATE) {
            access.requireAdministrator(cmd.actor)
            if (cmd.vote != Vote.REJECT.name || cmd.comment.isNullOrBlank()) {
                throw KortexException(ErrorCodes.BAD_REQUEST, "驳回意见必填（8.2 强制项）")
            }
            val businessKey = businessKeyOf(cmd.taskId)
            val receipt =
                dispatcher.dispatch(
                    FlowCommand.ForceTerminate(
                        businessKey = businessKey,
                        comment = cmd.comment,
                        actor = cmd.actor,
                        idemKey = cmd.idemKey,
                    ),
                )
            return CompletionOutcome.Terminated(cmd.taskId, receipt.trigger, businessKey)
        }
        val vote =
            when (cmd.vote) {
                Vote.APPROVE.name -> Vote.APPROVE
                Vote.REJECT.name -> Vote.REJECT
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
        val receipt =
            if (vote == Vote.REJECT && rejectTarget != null) {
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
        // 命令成功后状态回读（幂等重放同型——完成态或取消分码；行已不可读 = 完成态兜底）
        val state = tx.inTransaction { queryRepo.taskOf(cmd.taskId) }?.state ?: "COMPLETED"
        return CompletionOutcome.Completed(cmd.taskId, state, receipt.trigger, receipt.businessKey)
    }

    /**
     * 实例运维操作（跳步 / 强终 / 挂起 / 恢复 / 撤回）。
     * 非撤回一律管理型操作——闸在这里，不在协议层：任何调用方都得过同一道闸。
     */
    fun instanceOperation(cmd: InstanceOperationCommand): CommandReceipt {
        if (cmd.op != InstanceOperationKind.RECALL) {
            access.requireAdministrator(cmd.actor)
        }
        return when (cmd.op) {
            InstanceOperationKind.SKIP -> {
                val target =
                    cmd.target
                        ?: throw KortexException(ErrorCodes.BAD_REQUEST, "SKIP 目标节点必填（target）")
                dispatcher.dispatch(
                    FlowCommand.Skip(
                        sourceActivityInstId = skipSourceOf(cmd.businessKey),
                        targetNodeKey = target,
                        comment = cmd.reason,
                        actor = cmd.actor,
                        idemKey = cmd.idemKey,
                    ),
                )
            }

            InstanceOperationKind.FORCE_TERMINATE -> {
                dispatcher.dispatch(
                    FlowCommand.ForceTerminate(cmd.businessKey, cmd.reason, cmd.actor, cmd.idemKey),
                )
            }

            InstanceOperationKind.SUSPEND -> {
                dispatcher.dispatch(FlowCommand.Suspend(cmd.businessKey, cmd.actor, cmd.idemKey))
            }

            InstanceOperationKind.RESUME -> {
                dispatcher.dispatch(FlowCommand.Resume(cmd.businessKey, cmd.actor, cmd.idemKey))
            }

            InstanceOperationKind.RECALL -> {
                dispatcher.dispatch(
                    FlowCommand.Recall(cmd.businessKey, cmd.reason, cmd.actor, cmd.idemKey),
                )
            }
        }
    }

    /** 实例轨迹（timeline 查询面最小位——任务维已办 + 活动历史；活动/运维联查随 F6 契约批） */
    fun timeline(businessKey: String): List<TaskView> = queryRepo.tasksOfBusiness(businessKey)

    // ------------------------------------------------------------ 内部装配

    /** 命令后任务行回读（命令成功 → 重查——claim / transfer / addSign 共用） */
    private fun afterTaskCommand(
        taskId: Long,
        dispatch: () -> CommandReceipt,
    ): TaskView {
        dispatch()
        return tx.inTransaction { queryRepo.taskOf(taskId) }
            ?: throw KortexException(FlowErrorCodes.TASK_NOT_FOUND, "任务不存在：$taskId")
    }

    private fun businessKeyOf(taskId: Long): String =
        tx.inTransaction { queryRepo.businessKeyOfTask(taskId) }
            ?: throw KortexException(FlowErrorCodes.TASK_NOT_FOUND, "任务不存在：$taskId")

    /**
     * 跳步源停留点：无 MI 角色的 ACTIVE 优先（MI 父节点跳步会带走整组子任务，宁可先跳普通停留点）；
     * 全无 ACTIVE = 无可跳之处（实例已终态或停在非人工节点）。
     */
    private fun skipSourceOf(businessKey: String): Long {
        val snapshot =
            tx.inTransaction { store.loadInstance(businessKey) }
                ?: throw KortexException(FlowErrorCodes.INSTANCE_NOT_FOUND, "实例不存在：$businessKey")
        return snapshot.activityInsts
            .firstOrNull { it.state == ActivityInstState.ACTIVE && it.miRole == null }
            ?.id
            ?: snapshot.activityInsts
                .firstOrNull { it.state == ActivityInstState.ACTIVE }
                ?.id
            ?: throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "无活动停留点可跳步")
    }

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
