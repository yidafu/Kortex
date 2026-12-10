package dev.yidafu.kortex.flow.core.kernel.command.handlers

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.TimeoutActionIr
import dev.yidafu.kortex.flow.core.kernel.DenyReason
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.engine.AdvanceEngine
import dev.yidafu.kortex.flow.core.kernel.engine.CancelSet
import dev.yidafu.kortex.flow.core.kernel.engine.EngineOps
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow
import dev.yidafu.kortex.flow.core.kernel.engine.JobRow
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeResolver
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * BOUNDARY_TIMER_FIRE 边界定时触发（调度器命令——job DONE 单次语义即幂等）：中断 = 取消宿主
 * （含 MI 全部实例）+ 走边界出边；非中断 = 派生并行子执行。与 TASK_COMPLETE 同串行化点。
 */
object BoundaryTimerFireHandler : CommandHandler {
    // 卫语句早退链（作业消亡 / 已 DONE / 租约失效 / 宿主先决各有幂等出口）——折叠为辅助函数只会打碎判型
    @Suppress("ReturnCount")
    override fun apply(ctx: CommandContext): CommandReceipt {
        val cmd = ctx.command as FlowCommand.BoundaryTimerFire
        val job =
            ctx.aggregate.job(cmd.jobId)
                ?: return goneReceipt(cmd.jobId, "JOB_GONE")
        if (job.state == JobState.DONE) {
            return doneReceipt(cmd.jobId)
        }
        verifyLease(job, cmd.leaseOwner)?.let { return it }
        val hostInsts = ctx.aggregate.instsOfNode(job.attachedToKey).filter { !it.state.isFinal }
        if (hostInsts.isEmpty()) {
            // 矩阵「超时 vs 人工」：宿主已完（任务先决）→ 作业重载后 SKIPPED
            ctx.aggregate.doneJob(job, "SKIPPED_HOST_COMPLETED", ctx.now())
            return CommandReceipt(
                Trigger.BOUNDARY_FIRE.name,
                ctx.aggregate.businessKey(),
                mapOf(
                    "jobId" to job.id.toString(),
                    "outcome" to "SKIPPED",
                ),
            )
        }
        val anchor = hostInsts.firstOrNull { it.miRole != MiRole.CHILD }
        if (anchor == null) {
            throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "宿主锚活动实例缺失：${job.attachedToKey}")
        }
        val exec = ctx.aggregate.execution(anchor.executionId)
        if (exec == null) {
            throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "宿主执行缺失：${anchor.id}")
        }
        ctx.events.transitionLog(ctx.aggregate, Trigger.BOUNDARY_FIRE, fromRef = job.attachedToKey, toRef = job.nodeKey)
        ctx.aggregate.doneJob(job, "FIRED", ctx.now())
        if (job.nodeKey == job.attachedToKey) {
            // 中间定时捕获到点：完成活动 + 同执行放行（非边界、无打断面）
            EngineOps.completeSingleAndAdvance(ctx, anchor)
            return CommandReceipt(
                Trigger.BOUNDARY_FIRE.name,
                ctx.aggregate.businessKey(),
                mapOf("jobId" to job.id.toString(), "nodeKey" to job.nodeKey, "kind" to "INTERMEDIATE"),
            )
        }
        val target = boundaryTarget(ctx, job.nodeKey)
        if (job.cancelActivity) {
            EngineOps.cancelSet(ctx, hostCancelSet(ctx, exec, hostKey = job.attachedToKey), TaskState.CANCELLED_BY_TIMEOUT)
            exec.activityId = target
            ctx.aggregate.markDirty(exec)
            AdvanceEngine.advance(ctx, exec)
        } else {
            val child = ctx.aggregate.newChildExecution(exec, exec.scope, target, ctx.now())
            AdvanceEngine.advance(ctx, child)
        }
        return CommandReceipt(
            Trigger.BOUNDARY_FIRE.name,
            ctx.aggregate.businessKey(),
            mapOf("jobId" to job.id.toString(), "boundary" to job.nodeKey, "interrupt" to job.cancelActivity.toString()),
        )
    }

    /** 中断取消集：宿主执行子树内的活跃活动 / 任务 / 挂接作业（不含已 DONE 的触发作业） */
    internal fun hostCancelSet(
        ctx: CommandContext,
        exec: ExecutionRow,
        hostKey: String,
    ): CancelSet {
        val subtree = ctx.aggregate.executionsInSubtree(exec.id).filter { !it.isTerminal }
        val subtreeIds = subtree.map { it.id }.toSet()
        val insts =
            ctx.aggregate.activityInsts.values
                .filter { it.executionId in subtreeIds && !it.state.isFinal && it.activityId == hostKey }
        val instIds = insts.map { it.id }.toSet()
        val tasks =
            ctx.aggregate.tasks.values
                .filter { it.activityInstId in instIds && !it.state.isFinal }
        val jobs =
            ctx.aggregate.jobs.values
                .filter { it.attachedToKey == hostKey && it.state != JobState.DONE && it.state != JobState.DEAD }
        return CancelSet(executions = subtree, activityInsts = insts, tasks = tasks, jobs = jobs)
    }

    /** 边界出边目标（单出边由 V1 保证；残余 = 防御 50001） */
    private fun boundaryTarget(
        ctx: CommandContext,
        boundaryKey: String,
    ): String {
        val target =
            ctx.ir
                .outgoing(boundaryKey)
                .firstOrNull()
                ?.target
        if (target == null) {
            throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "边界事件无出边（V1 拦截面外）：$boundaryKey")
        }
        return target
    }
}

/**
 * TIMEOUT_ACTION 超时动作（M4③）：REMIND/URGE/ESCALATE/TRANSFER = outbox 事件；
 * AUTO_APPROVE = SYSTEM 通道 complete（M-6：待签收 / 已签收均可）；AUTO_REJECT = 打回终止。
 * 分派按 TimeoutActionIr 穷尽，词表外动作显式失败——不给「记成已处理」留出口。
 */
object TimeoutActionHandler : CommandHandler {
    // 卫语句早退链（作业消亡 / 已 DONE / 租约失效 / 任务先决各有幂等出口）——同 BoundaryTimerFire 口径
    @Suppress("ReturnCount")
    override fun apply(ctx: CommandContext): CommandReceipt {
        val cmd = ctx.command as FlowCommand.TimeoutAction
        val job =
            ctx.aggregate.job(cmd.jobId)
                ?: return goneReceipt(cmd.jobId, "JOB_GONE")
        if (job.state == JobState.DONE) {
            return doneReceipt(cmd.jobId)
        }
        verifyLease(job, cmd.leaseOwner)?.let { return it }
        val payload = job.payload
        if (payload == null) {
            throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "超时动作作业缺 payload：${job.id}")
        }
        // 分派按 TimeoutActionIr 本体走（动作词表唯一出处）。原先按字符串 when + else 放行：
        // 词表外动作（枚举新增第七值、payload 大小写 / 空白漂移）静默落进事件臂——作业 DONE、
        // 留痕记成「已处理」、引擎零动作、无错误。此处改为解析失败即显式失败：宁可作业重试到死信，
        // 也不给留痕写一条没发生过的处理。when 穷尽 ⇒ 新增枚举值编译期即拦，未登记动作无处可落。
        val action =
            TimeoutActionIr.entries.firstOrNull { it.name == payload.action }
                ?: throw KortexException(
                    FlowErrorCodes.KERNEL_DEFENSIVE,
                    "超时动作作业带词表外动作「${payload.action}」（作业 ${job.id}）——动作词表唯一出处 = TimeoutActionIr",
                )
        when (action) {
            TimeoutActionIr.AUTO_APPROVE -> {
                val task = payload.taskId?.let { ctx.aggregate.task(it) } ?: return goneReceipt(cmd.jobId, "TASK_GONE")
                if (task.state.isFinal) {
                    ctx.aggregate.doneJob(job, "SKIPPED_TASK_COMPLETED", ctx.now())
                    return CommandReceipt(
                        Trigger.TIMEOUT_ACTION.name,
                        ctx.aggregate.businessKey(),
                        mapOf(
                            "jobId" to job.id.toString(),
                            "outcome" to "SKIPPED",
                        ),
                    )
                }
                ctx.aggregate.doneJob(job, payload.action, ctx.now())
                EngineOps.completeTaskAndAdvance(ctx, task, Vote.APPROVE, "AUTO_APPROVE（SYSTEM 通道，M-6）")
            }

            TimeoutActionIr.AUTO_REJECT -> {
                ctx.aggregate.doneJob(job, payload.action, ctx.now())
                ScopeResolver.terminateInstance(ctx, Trigger.REJECT_TERMINATE, FlowEventTypes.INSTANCE_TERMINATED)
            }

            // 四个非引擎动作逐值列臂（动作同为 outbox 事件）：语义各自独立，不复用 else 兜底位
            TimeoutActionIr.REMIND,
            TimeoutActionIr.URGE,
            TimeoutActionIr.ESCALATE,
            TimeoutActionIr.TRANSFER,
            -> {
                ctx.aggregate.doneJob(job, action.name, ctx.now())
                ctx.events.event(FlowEventTypes.TIMEOUT_ACTION, job.nodeKey, buildJsonObject { put("action", action.name) })
            }
        }
        ctx.events.transitionLog(
            ctx.aggregate,
            Trigger.TIMEOUT_ACTION,
            toRef = job.nodeKey,
            detail = buildJsonObject { put("action", payload.action) },
        )
        return CommandReceipt(
            Trigger.TIMEOUT_ACTION.name,
            ctx.aggregate.businessKey(),
            mapOf("jobId" to job.id.toString(), "action" to payload.action),
        )
    }
}

/** 作业写入还会校验同一 rev，防止校验后到提交前租约被回收。 */
private fun verifyLease(
    job: JobRow,
    owner: String?,
): CommandReceipt? =
    when {
        job.state == JobState.LOCKED && job.lockOwner == owner -> null
        owner != null -> goneReceipt(job.id, "STALE_LEASE")
        else -> throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "作业未持有当前租约", denyIssues(DenyReason.INSTANCE))
    }

/** 作业已消亡（崩溃窗口：锁过期回收重派前被终结 / 任务先决）——job DONE 单次语义的幂等出口 */
internal fun goneReceipt(
    jobId: Long,
    outcome: String,
): CommandReceipt = CommandReceipt(Trigger.BOUNDARY_FIRE.name, "", mapOf("jobId" to jobId.toString(), "outcome" to outcome))

internal fun doneReceipt(jobId: Long): CommandReceipt = goneReceipt(jobId, "ALREADY_DONE")
