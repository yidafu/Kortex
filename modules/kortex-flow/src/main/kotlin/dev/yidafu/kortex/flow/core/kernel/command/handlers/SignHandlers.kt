package dev.yidafu.kortex.flow.core.kernel.command.handlers

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.DenyReason
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.engine.EngineOps
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole

/**
 * ADD_SIGN 加签（§2.5.8②）：MI 计数扩张 + 子任务创建；M_OF_N 阈值随 total 动态重算（m 不变 total 变）。
 * 每主任务至多一 ACTIVE 加签门（原仓部分唯一索引同构）随并发治理批补，T0 内核串行命令天然无并发加签。
 */
object AddSignHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val cmd = ctx.command as FlowCommand.AddSign
        val task = requireTask(ctx, cmd.taskId)
        if (task.state.isFinal) {
            throw KortexException(FlowErrorCodes.TASK_NOT_ACTIVE, "任务非活动（已完/已取消，40966）：${task.id}")
        }
        val miInstId =
            task.miInstId
                ?: throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "加签仅适用于会签（MI）任务", denyIssues(DenyReason.TASK))
        val parent = requireInst(ctx, miInstId)
        val node = ctx.ir.node(parent.activityId)
        if (node == null) {
            throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "MI 节点缺失：${parent.activityId}")
        }
        if (node.approval?.sequential == true) {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "顺序会签暂不接受加签；避免破坏冻结顺序", denyIssues(DenyReason.TASK))
        }
        parent.miTotal += 1
        parent.miActive += 1
        ctx.aggregate.markDirty(parent)
        val exec = ctx.aggregate.execution(parent.executionId)
        if (exec == null) {
            throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "MI 父行挂接执行缺失：${parent.id}")
        }
        // 子行 = parentInstId 指向本父行的全部实例（children 恒驻父节点——节点维度冗余，全表计数消空迭代臂）
        val childIndex =
            ctx.aggregate.activityInsts.values
                .count { parent.id.equals(it.parentInstId) }
        val child =
            ctx.aggregate.newActivityInst(exec, node.key, ctx.now()).apply {
                parentInstId = parent.id
                miRole = MiRole.CHILD
                miIndex = childIndex
            }
        val added = ctx.aggregate.newTask(child, node.name, listOf(cmd.addedAssignee), miInstId = parent.id)
        ctx.events.transitionLog(
            ctx.aggregate,
            Trigger.ADD_SIGN,
            fromRef = task.nodeKey,
            toRef = cmd.addedAssignee,
        )
        return CommandReceipt(
            Trigger.ADD_SIGN.name,
            ctx.aggregate.businessKey(),
            mapOf("taskId" to added.id.toString(), "miTotal" to parent.miTotal.toString()),
        )
    }
}

/** REMOVE_SIGN 减签：MI 计数收缩 + 本子任务取消 + 收敛式随 total 重算（total 降可能触发收敛） */
object RemoveSignHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val cmd = ctx.command as FlowCommand.RemoveSign
        val task = requireTask(ctx, cmd.taskId)
        if (task.state.isFinal) {
            throw KortexException(FlowErrorCodes.TASK_NOT_ACTIVE, "任务非活动（已完/已取消，40966）：${task.id}")
        }
        val miInstId =
            task.miInstId
                ?: throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "减签仅适用于会签（MI）任务", denyIssues(DenyReason.TASK))
        val parent = requireInst(ctx, miInstId)
        parent.miTotal = (parent.miTotal - 1).coerceAtLeast(0)
        parent.miActive = (parent.miActive - 1).coerceAtLeast(0)
        ctx.aggregate.markDirty(parent)
        val inst = requireInst(ctx, task.activityInstId)
        ctx.aggregate.cancelActivityInst(inst, TaskState.CANCELLED_BY_SHORT_CIRCUIT, ctx.now())
        ctx.events.event(FlowEventTypes.ACTIVITY_CANCELLED, inst.activityId)
        val outcome = EngineOps.advanceMi(ctx, parent, vote = null, voter = null)
        ctx.events.transitionLog(ctx.aggregate, Trigger.REMOVE_SIGN, fromRef = task.nodeKey, toRef = task.assignee)
        return CommandReceipt(
            Trigger.REMOVE_SIGN.name,
            ctx.aggregate.businessKey(),
            mapOf(
                "taskId" to task.id.toString(),
                "miTotal" to parent.miTotal.toString(),
                "outcome" to EngineOps.outcomeOf(outcome),
            ),
        )
    }
}
