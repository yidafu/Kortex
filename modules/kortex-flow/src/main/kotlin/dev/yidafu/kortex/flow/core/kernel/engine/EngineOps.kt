package dev.yidafu.kortex.flow.core.kernel.engine

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.WaitReason
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 共享引擎操作（handler 族的公共编排件——TaskComplete 与 TIMEOUT_ACTION·AUTO_APPROVE 同走
 * [completeTaskAndAdvance]；各取消命令同走 [cancelSet]，I6 无旁路的实现面收口）。
 */
internal object EngineOps {
    /** CancelSet 应用：活动 / 任务取消（分码）+ 挂接作业 DONE + flow.activity.cancelled 事件 */
    fun cancelSet(
        ctx: CommandContext,
        set: CancelSet,
        taskState: TaskState,
    ) {
        set.activityInsts.forEach { inst ->
            ctx.aggregate.cancelActivityInst(inst, taskState, ctx.now())
            ctx.events.event(FlowEventTypes.ACTIVITY_CANCELLED, inst.activityId, buildJsonObject { put("reason", taskState.name) })
        }
        set.jobs.forEach { ctx.aggregate.doneJob(it, "CANCELLED_${taskState.name}", ctx.now()) }
    }

    /** 宿主活动完结 → 挂接作业（边界定时 / 超时动作）失活 */
    fun cancelHostJobs(
        ctx: CommandContext,
        nodeKey: String,
    ) {
        ctx.aggregate.activeJobsAttachedTo(nodeKey).forEach { ctx.aggregate.doneJob(it, "HOST_COMPLETED", ctx.now()) }
    }

    /**
     * 任务完成 + 推进（§2.5.1 TASK_COMPLETE 行核心）：任务终值 → MI 父行计数推进 / 单活动完成 →
     * AdvanceEngine 接力。返回 null = MI 未收敛（实例仍停靠等待）。
     */
    fun completeTaskAndAdvance(
        ctx: CommandContext,
        task: TaskRow,
        vote: Vote,
        comment: String?,
    ): DockResult? {
        ctx.aggregate.completeTask(task, vote, comment, ctx.now())
        ctx.events.event(FlowEventTypes.TASK_COMPLETED, task.nodeKey)
        val inst =
            ctx.aggregate.activityInst(task.activityInstId)
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "任务挂接活动实例缺失：${task.id}")
        val parent = inst.parentInstId?.let { ctx.aggregate.activityInst(it) }
        return if (parent != null) {
            advanceMi(ctx, parent, vote, inst)
        } else {
            completeSingleAndAdvance(ctx, inst)
        }
    }

    /**
     * 单实例完成 → 沿出边移出停靠位 → 推进其执行（停靠完成 = token 离活动，§2.5.1）。
     * 返回契约恒非空（单实例无 MI 未收敛态——收尾即推进，advance 恒携结论；T1 serviceTask 批收窄）。
     */
    fun completeSingleAndAdvance(
        ctx: CommandContext,
        inst: ActivityInstRow,
    ): DockResult {
        ctx.aggregate.completeActivityInst(inst, ctx.now())
        ctx.events.event(FlowEventTypes.ACTIVITY_COMPLETED, inst.activityId)
        cancelHostJobs(ctx, inst.activityId)
        val exec =
            ctx.aggregate.execution(inst.executionId)
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "活动实例挂接执行缺失：${inst.id}")
        movePast(ctx, exec, inst.activityId)
        return AdvanceEngine.advance(ctx, exec)
    }

    /** 停靠完成后的离活动原位推进（userTask / 定时捕获 / MI 出边恒一——V1 保证） */
    private fun movePast(
        ctx: CommandContext,
        exec: ExecutionRow,
        dockedKey: String,
    ) {
        val outEdge =
            ctx.ir.outgoing(dockedKey).firstOrNull()
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "停靠活动无出边（V1 拦截面外）：$dockedKey")
        exec.activityId = outEdge.target
        ctx.aggregate.markDirty(exec)
    }

    /** MI 计数推进 + 收敛评估（§2.5.8②）；vote = null（减签）只重评估不计数；voter = 投票者子行 */
    fun advanceMi(
        ctx: CommandContext,
        parent: ActivityInstRow,
        vote: Vote?,
        voter: ActivityInstRow?,
    ): DockResult? {
        val node =
            ctx.ir.node(parent.activityId)
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "MI 父行节点缺失：${parent.activityId}")
        val approval = node.approval ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "MI 节点缺 approval：${node.key}")
        if (vote != null) {
            parent.miActive = (parent.miActive - 1).coerceAtLeast(0)
            when (vote) {
                Vote.APPROVE -> parent.miCompleted += 1
                Vote.REJECT -> parent.miReject += 1
            }
            ctx.aggregate.markDirty(parent)
            voter?.let {
                ctx.aggregate.completeActivityInst(it, ctx.now())
                ctx.events.event(FlowEventTypes.ACTIVITY_COMPLETED, it.activityId)
            }
        }
        if (!converged(approval, parent)) {
            if (approval.sequential) MiTaskBehavior.spawnNext(ctx, node, parent)
            return null
        }
        // 收敛：余下子行 CANCELLED_BY_SHORT_CIRCUIT + MI 父活动 COMPLETED + 父执行 advance（§2.5.2②）
        // voter 已随上方 completeActivityInst 终结 → 过滤器无需再排除
        ctx.aggregate.activityInsts.values
            .filter { parent.id.equals(it.parentInstId) && !it.state.isFinal }
            .forEach { child ->
                ctx.aggregate.cancelActivityInst(child, TaskState.CANCELLED_BY_SHORT_CIRCUIT, ctx.now())
                ctx.events.event(
                    FlowEventTypes.ACTIVITY_CANCELLED,
                    parent.activityId,
                    buildJsonObject {
                        put("reason", TaskState.CANCELLED_BY_SHORT_CIRCUIT.name)
                    },
                )
            }
        ctx.aggregate.completeActivityInst(parent, ctx.now())
        ctx.events.event(FlowEventTypes.ACTIVITY_COMPLETED, parent.activityId)
        cancelHostJobs(ctx, parent.activityId)
        val exec =
            ctx.aggregate.execution(parent.executionId)
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "MI 父行挂接执行缺失：${parent.id}")
        movePast(ctx, exec, parent.activityId)
        return AdvanceEngine.advance(ctx, exec)
    }

    /** 完成条件（§2.3 映射表：ALL 任一拒短路 / ANY 首过 / M_OF_N 双收敛式） */
    fun converged(
        approval: ApprovalIr,
        parent: ActivityInstRow,
    ): Boolean =
        when (approval.policy) {
            ApprovalPolicyIr.ALL -> {
                parent.miReject > 0 || parent.miCompleted == parent.miTotal
            }

            ApprovalPolicyIr.ANY -> {
                parent.miCompleted > 0 || parent.miReject == parent.miTotal
            }

            ApprovalPolicyIr.M_OF_N -> {
                val m =
                    approval.m
                        ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "M_OF_N 缺 m（V5 拦截面外）")
                parent.miCompleted >= m || parent.miReject > parent.miTotal - m
            }
        }

    /** 停靠结果 → 回执 summary 片段 */
    fun outcomeOf(result: DockResult?): String =
        when (result) {
            null -> "DOCKED"
            DockResult.InstanceCompleted -> "INSTANCE_COMPLETED"
            DockResult.InstanceTerminated -> "INSTANCE_TERMINATED"
            is DockResult.Docked -> "DOCKED"
        }

    /** WAIT 原因 → 回执 summary 片段（Docked 细分用） */
    fun waitOf(result: DockResult?): String = if (result is DockResult.Docked) result.wait.name else WaitReason.USER_TASK.name
}
