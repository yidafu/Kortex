package dev.yidafu.kortex.flow.core.kernel.command.handlers

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.OperationsIr
import dev.yidafu.kortex.flow.core.definition.ir.RejectModeIr
import dev.yidafu.kortex.flow.core.kernel.DenyReason
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.engine.AdvanceEngine
import dev.yidafu.kortex.flow.core.kernel.engine.EngineOps
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeResolver
import dev.yidafu.kortex.flow.core.kernel.engine.TaskRow
import dev.yidafu.kortex.flow.core.kernel.ports.TaskHookContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** CLAIM 签收：CREATED → CLAIMED + 签收人 + 候选集清空（原仓「签收后候选清除」引擎语义） */
object ClaimHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val cmd = ctx.command as FlowCommand.Claim
        val task = requireTask(ctx, cmd.taskId)
        if (task.state != TaskState.CREATED) {
            throw KortexException(FlowErrorCodes.TASK_ALREADY_CLAIMED, "任务已签收或已终局（40965）：${task.id}")
        }
        task.assignee = cmd.actor
        task.candidateUsers = emptyList()
        task.candidateGroups = emptyList()
        task.state = TaskState.CLAIMED
        task.claimAt = ctx.now()
        ctx.aggregate.markDirty(task)
        ctx.events.transitionLog(ctx.aggregate, Trigger.CLAIM, fromRef = task.nodeKey, toRef = task.nodeKey)
        ctx.events.event(FlowEventTypes.TASK_CLAIMED, task.nodeKey)
        return CommandReceipt(
            Trigger.CLAIM.name,
            ctx.aggregate.businessKey(),
            mapOf("taskId" to task.id.toString(), "assignee" to cmd.actor),
        )
    }
}

/** TASK_COMPLETE 任务完成（vote）：MI 子任务 = 计数推进 + 收敛评估；幂等键命中 = 回放（I2/I4） */
object TaskCompleteHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val cmd = ctx.command as FlowCommand.TaskComplete
        val task = requireTask(ctx, cmd.taskId)
        if (task.state.isFinal) {
            if (cmd.idemKey != null && task.idempotencyKey == cmd.idemKey) {
                return replayReceipt(ctx, Trigger.COMPLETE, task.id.toString())
            }
            throw KortexException(FlowErrorCodes.TASK_NOT_ACTIVE, "任务非活动（已完/已取消，40966）：${task.id}")
        }
        // R12-c onTaskSubmit（E18）：跨域写单编排前置 veto 位——抛 KortexException 即整体回滚
        // （任务停留原状态；不可重试失败直接透出）
        taskHookVeto(ctx, task)
        task.idempotencyKey = cmd.idemKey
        val outcome = EngineOps.completeTaskAndAdvance(ctx, task, cmd.vote, cmd.comment)
        ctx.events.transitionLog(
            ctx.aggregate,
            Trigger.COMPLETE,
            fromRef = task.nodeKey,
            toRef = task.nodeKey,
            detail = buildJsonObject { put("vote", cmd.vote.name) },
        )
        return CommandReceipt(
            Trigger.COMPLETE.name,
            ctx.aggregate.businessKey(),
            mapOf(
                "taskId" to task.id.toString(),
                "outcome" to EngineOps.outcomeOf(outcome),
                "wait" to EngineOps.waitOf(outcome),
            ),
        )
    }
}

/** REJECT 打回（域级打断）：JUMP = 作用域取消 + 目标重建；TERMINATE = 强终变体；意见必填 */
object RejectHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val cmd = ctx.command as FlowCommand.Reject
        val task = requireTask(ctx, cmd.taskId)
        if (cmd.comment.isBlank()) {
            throw KortexException(ErrorCodes.BAD_REQUEST, "驳回意见必填（8.2 强制项）")
        }
        if (task.state.isFinal) {
            if (cmd.idemKey != null && task.idempotencyKey == cmd.idemKey) {
                return replayReceipt(ctx, Trigger.REJECT_SCOPE, task.id.toString())
            }
            throw KortexException(FlowErrorCodes.TASK_NOT_ACTIVE, "任务非活动（已完/已取消，40966）：${task.id}")
        }
        taskHookVeto(ctx, task)
        val node =
            ctx.ir.node(task.nodeKey) ?: throw KortexException(
                FlowErrorCodes.KERNEL_DEFENSIVE,
                "任务节点缺失：${task.nodeKey}",
            )
        val ops = node.operations ?: OperationsIr()
        if (!ops.rejectEnabled) {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "驳回未开放（operations.reject = false）", denyIssues(DenyReason.TASK))
        }
        val passed = ctx.aggregate.passedNodeKeys()
        val legal = cmd.targetNodeKey in passed && (ops.rejectToNodes.isEmpty() || cmd.targetNodeKey in ops.rejectToNodes)
        if (!legal) {
            throw KortexException(FlowErrorCodes.REJECT_TARGET_INVALID, "驳回目标非法（∉ rejectToNodes ∩ 已经过节点集，40967）：${cmd.targetNodeKey}")
        }
        ctx.aggregate.completeTask(task, Vote.REJECT, cmd.comment, ctx.now())
        ctx.events.event(FlowEventTypes.TASK_COMPLETED, task.nodeKey)
        if (ops.rejectMode == RejectModeIr.TERMINATE) {
            ScopeResolver.terminateInstance(ctx, Trigger.REJECT_TERMINATE, FlowEventTypes.INSTANCE_TERMINATED)
            return CommandReceipt(Trigger.REJECT_TERMINATE.name, ctx.aggregate.businessKey(), mapOf("mode" to "TERMINATE"))
        }
        val scopeExec = ScopeResolver.scopeOf(ctx, cmd.targetNodeKey)
        val cancelSet = ctx.aggregate.activeInScope(scopeExec.id)
        EngineOps.cancelSet(ctx, cancelSet, TaskState.CANCELLED_BY_REJECT_SCOPE)
        cancelSet.executions
            .filter { it.id != scopeExec.id }
            .forEach { ctx.aggregate.endExecution(it, ExecutionState.TERMINATED, ctx.now()) }
        // 作用域执行复活 + 回退到目标重建（已收尾子流程重建随 F3——T0 只回退活跃作用域）
        scopeExec.state = ExecutionState.RUNNING
        scopeExec.isActive = true
        scopeExec.endedAt = null
        scopeExec.activityId = cmd.targetNodeKey
        ctx.aggregate.markDirty(scopeExec)
        ctx.events.transitionLog(
            ctx.aggregate,
            Trigger.REJECT_SCOPE,
            fromRef = task.nodeKey,
            toRef = cmd.targetNodeKey,
            detail =
                buildJsonObject {
                    put("comment", cmd.comment)
                    put("cancelledActivities", cancelSet.activityInsts.size)
                    put("cancelledTasks", cancelSet.tasks.size)
                    put("cancelledJobs", cancelSet.jobs.size)
                },
        )
        AdvanceEngine.advance(ctx, scopeExec)
        return CommandReceipt(
            Trigger.REJECT_SCOPE.name,
            ctx.aggregate.businessKey(),
            mapOf("target" to cmd.targetNodeKey, "cancelledActivities" to cancelSet.activityInsts.size.toString()),
        )
    }
}

/** TRANSFER 转派：assignee CAS + 旧候选收口（flowConfig.transferredHandlerVisibility 随读面）*/
object TransferHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val cmd = ctx.command as FlowCommand.Transfer
        val task = requireTask(ctx, cmd.taskId)
        if (task.state.isFinal) {
            throw KortexException(FlowErrorCodes.TASK_NOT_ACTIVE, "任务非活动（已完/已取消，40966）：${task.id}")
        }
        val node = ctx.ir.node(task.nodeKey)
        if (node == null) {
            throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "任务节点缺失：${task.nodeKey}")
        }
        if (node.operations?.transferEnabled == false) {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "转办未开放（operations.transfer = false）", denyIssues(DenyReason.TASK))
        }
        if (cmd.newAssignee.isBlank()) {
            throw KortexException(ErrorCodes.BAD_REQUEST, "转派目标处理人必填")
        }
        val previousAssignee = task.assignee
        task.assignee = cmd.newAssignee
        task.candidateUsers = emptyList()
        task.candidateGroups = emptyList()
        ctx.aggregate.markDirty(task)
        ctx.events.transitionLog(
            ctx.aggregate,
            Trigger.TRANSFER,
            fromRef = previousAssignee,
            toRef = cmd.newAssignee,
            detail = buildJsonObject { put("taskId", task.id) },
        )
        ctx.events.event(FlowEventTypes.TASK_TRANSFERRED, task.nodeKey)
        return CommandReceipt(
            Trigger.TRANSFER.name,
            ctx.aggregate.businessKey(),
            mapOf("taskId" to task.id.toString(), "newAssignee" to cmd.newAssignee),
        )
    }
}

/** 幂等回放回执（任务级 idempotency_key 命中——I4 决策幂等） */
internal fun replayReceipt(
    ctx: CommandContext,
    trigger: Trigger,
    taskId: String,
): CommandReceipt = CommandReceipt(trigger.name, ctx.aggregate.businessKey(), mapOf("taskId" to taskId, "replay" to "true"))

/** DenyReason 随 data（40950 issues 载体） */
internal fun denyIssues(reason: DenyReason) =
    listOf(
        FieldIssue("denyReason", reason.name),
    )

/** R12-c onTaskSubmit veto 位（E18——钩子缺省 null = 零挂点；抛出即整命令回滚，任务停留原状态） */
internal fun taskHookVeto(
    ctx: CommandContext,
    task: TaskRow,
) {
    ctx.taskHook?.onTaskSubmit(
        TaskHookContext(
            businessKey = task.businessKey,
            defKey = ctx.ir.processKey,
            nodeKey = task.nodeKey,
            taskId = task.id,
            assignee = task.assignee,
            candidateUsers = task.candidateUsers,
        ),
    )
}
