package dev.yidafu.kortex.flow.core.kernel.command.handlers

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.engine.AdvanceEngine
import dev.yidafu.kortex.flow.core.kernel.engine.EngineOps
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeResolver
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** SKIP 跳步（人工干预）：源活动 CANCELLED_BY_SKIP + 目标重建 + reason 必填（审计三问） */
object SkipHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val cmd = ctx.command as FlowCommand.Skip
        if (cmd.comment.isBlank()) {
            throw KortexException(ErrorCodes.BAD_REQUEST, "跳步 reason 必填（人工干预审计三问）")
        }
        val inst =
            ctx.aggregate.activityInst(cmd.sourceActivityInstId)
                ?: throw KortexException(
                    FlowErrorCodes.OPERATION_NOT_ALLOWED,
                    "活动实例不存在：${cmd.sourceActivityInstId}",
                    listOf(FieldIssue("denyReason", "TASK")),
                )
        if (inst.state.isFinal) {
            throw KortexException(FlowErrorCodes.TASK_NOT_ACTIVE, "活动实例非活动（40966）：${inst.id}")
        }
        if (ctx.ir.node(cmd.targetNodeKey) == null) {
            throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "跳步目标节点缺失：${cmd.targetNodeKey}")
        }
        val exec = ctx.aggregate.execution(inst.executionId)
        if (exec == null) {
            throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "活动实例挂接执行缺失：${inst.id}")
        }
        ctx.aggregate.cancelActivityInst(inst, TaskState.CANCELLED_BY_SKIP, ctx.now())
        ctx.events.event(FlowEventTypes.ACTIVITY_CANCELLED, inst.activityId, buildJsonObject { put("reason", "SKIP") })
        EngineOps.cancelHostJobs(ctx, inst.activityId)
        exec.activityId = cmd.targetNodeKey
        ctx.aggregate.markDirty(exec)
        ctx.events.transitionLog(
            ctx.aggregate,
            Trigger.SKIP,
            fromRef = inst.activityId,
            toRef = cmd.targetNodeKey,
            detail = buildJsonObject { put("reason", cmd.comment) },
        )
        AdvanceEngine.advance(ctx, exec)
        return CommandReceipt(
            Trigger.SKIP.name,
            ctx.aggregate.businessKey(),
            mapOf("from" to inst.activityId, "to" to cmd.targetNodeKey),
        )
    }
}

/** FORCE_TERMINATE 强终（管理员）：全树终值 + 作业取消 + instance.terminated（SLA 止表消费） */
object ForceTerminateHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val cmd = ctx.command as FlowCommand.ForceTerminate
        if (cmd.comment.isBlank()) {
            throw KortexException(ErrorCodes.BAD_REQUEST, "强终 reason 必填（人工干预审计三问）")
        }
        val root = ctx.aggregate.root()
        if (root.isTerminal) {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "实例已终局（重复强终拒）", listOf(FieldIssue("denyReason", "INSTANCE")))
        }
        ScopeResolver.terminateInstance(ctx, Trigger.FORCE_TERMINATE, FlowEventTypes.INSTANCE_TERMINATED)
        return CommandReceipt(Trigger.FORCE_TERMINATE.name, ctx.aggregate.businessKey(), mapOf("reason" to cmd.comment))
    }
}

/** RECALL 撤回（发起人守卫已过；reason 必填；撤回不可撤销由终态守卫保证——原仓 8.2.1） */
object RecallHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val cmd = ctx.command as FlowCommand.Recall
        if (cmd.comment.isBlank()) {
            throw KortexException(ErrorCodes.BAD_REQUEST, "撤回 reason 必填（8.2.1 强制项）")
        }
        val root = ctx.aggregate.root()
        if (root.isTerminal) {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "实例已终局（撤回不可撤销）", listOf(FieldIssue("denyReason", "INSTANCE")))
        }
        if (!ctx.ir.flowConfig.recallEnabled) {
            throw KortexException(
                FlowErrorCodes.OPERATION_NOT_ALLOWED,
                "撤回未开放（flowConfig.recallEnabled = false）",
                listOf(FieldIssue("denyReason", "INSTANCE")),
            )
        }
        ScopeResolver.terminateInstance(ctx, Trigger.RECALL, FlowEventTypes.INSTANCE_RECALLED)
        return CommandReceipt(Trigger.RECALL.name, ctx.aggregate.businessKey(), mapOf("reason" to cmd.comment))
    }
}

/** SUSPEND 挂起（M4①）：作用域执行级联挂起 + READY/LOCKED 作业暂停并吊销租约；已挂起再挂 = 幂等返回 */
object SuspendHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val root = ctx.aggregate.root()
        if (root.isTerminal) {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "实例已终局（挂起拒）", listOf(FieldIssue("denyReason", "INSTANCE")))
        }
        if (root.state == ExecutionState.SUSPENDED) {
            return CommandReceipt(Trigger.SUSPEND.name, ctx.aggregate.businessKey(), mapOf("idempotent" to "true"))
        }
        ctx.aggregate.executions.values
            .filter { !it.isTerminal }
            .forEach {
                it.state = ExecutionState.SUSPENDED
                ctx.aggregate.markDirty(it)
            }
        ctx.aggregate.jobs.values
            .filter { it.state == JobState.READY || it.state == JobState.LOCKED }
            .forEach {
                it.state = JobState.SUSPENDED
                it.lockOwner = null
                ctx.aggregate.markDirty(it)
            }
        ctx.events.transitionLog(ctx.aggregate, Trigger.SUSPEND)
        ctx.events.event(FlowEventTypes.INSTANCE_SUSPENDED)
        return CommandReceipt(Trigger.SUSPEND.name, ctx.aggregate.businessKey())
    }
}

/** RESUME 恢复（M4① 对称）：定时器不丢（作业仍在）；运行态再恢复 = 幂等返回 */
object ResumeHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val root = ctx.aggregate.root()
        if (root.isTerminal) {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "实例已终局（恢复拒）", listOf(FieldIssue("denyReason", "INSTANCE")))
        }
        if (root.state != ExecutionState.SUSPENDED) {
            return CommandReceipt(Trigger.RESUME.name, ctx.aggregate.businessKey(), mapOf("idempotent" to "true"))
        }
        ctx.aggregate.executions.values
            .filter { it.state == ExecutionState.SUSPENDED }
            .forEach {
                it.state = ExecutionState.RUNNING
                ctx.aggregate.markDirty(it)
            }
        ctx.aggregate.jobs.values
            .filter { it.state == JobState.SUSPENDED }
            .forEach {
                it.state = JobState.READY
                ctx.aggregate.markDirty(it)
            }
        ctx.events.transitionLog(ctx.aggregate, Trigger.RESUME)
        ctx.events.event(FlowEventTypes.INSTANCE_RESUMED)
        return CommandReceipt(Trigger.RESUME.name, ctx.aggregate.businessKey())
    }
}
