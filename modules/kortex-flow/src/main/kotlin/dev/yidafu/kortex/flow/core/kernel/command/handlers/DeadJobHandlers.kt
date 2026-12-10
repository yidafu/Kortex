package dev.yidafu.kortex.flow.core.kernel.command.handlers

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.engine.JobRow

/*
 * 死信管理 handler 族（F5 管理面：重放 / 丢弃）。两条命令只动作业行一列族，不碰执行树——
 * 死信处置不是流程转移，因此不发事件、不落转移日志（死信事件词表未开，随挂账批补）。
 * 写一律经聚合标脏随变更集刷写：与调度器认领写同一条 rev CAS，两边互相当场失效化过期写，
 * 不再有绕过聚合的裸 UPDATE。
 */

/** 重放回执触发器名（转移日志词表外——本操作不产生流程转移，只作回执与幂等快照自身标识） */
internal const val TRIGGER_REPLAY_DEAD_JOB = "REPLAY_DEAD_JOB"

/** 丢弃回执触发器名（同上） */
internal const val TRIGGER_DISCARD_DEAD_JOB = "DISCARD_DEAD_JOB"

/** REPLAY_DEAD_JOB 执行体：DEAD → READY + 到期时刻重排到当下（锁面由刷写侧随非 LOCKED 态清空） */
object ReplayDeadJobHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val command = ctx.command as FlowCommand.ReplayDeadJob
        val job = requireDeadJob(ctx, command.jobId, "重放")
        job.state = JobState.READY
        // 当下入队：调度器认领还叠了「实例挂起期不认领」的谓词，挂起实例的死信重放后照样待命
        job.dueAt = ctx.now()
        job.lockOwner = null
        ctx.aggregate.markDirty(job)
        return deadJobReceipt(TRIGGER_REPLAY_DEAD_JOB, ctx, command.jobId, job)
    }
}

/** DISCARD_DEAD_JOB 执行体：DEAD → DONE 终结（不再被认领；retryCount 保持原值，死因计数不抹） */
object DiscardDeadJobHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val command = ctx.command as FlowCommand.DiscardDeadJob
        val job = requireDeadJob(ctx, command.jobId, "丢弃")
        job.state = JobState.DONE
        job.lockOwner = null
        ctx.aggregate.markDirty(job)
        return deadJobReceipt(TRIGGER_DISCARD_DEAD_JOB, ctx, command.jobId, job)
    }
}

/**
 * 死信态守卫（终态细分归 handler——与任务面同规：幂等回放优先于态拒）。
 * 装载已在派发面反查过作业键，此处缺位 = 并发窗口防御，与反查缺位同码同文案。
 */
private fun requireDeadJob(
    ctx: CommandContext,
    jobId: Long,
    verb: String,
): JobRow {
    val job =
        ctx.aggregate.job(jobId)
            ?: throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "作业不存在：#$jobId")
    if (job.state != JobState.DEAD) {
        throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "仅 DEAD 作业可$verb：当前 ${job.state.name}")
    }
    return job
}

/** 死信回执（摘要带作业 id 与落定态——重放与丢弃的差别要在回执里看得见，不靠触发器名反推） */
private fun deadJobReceipt(
    trigger: String,
    ctx: CommandContext,
    jobId: Long,
    job: JobRow,
): CommandReceipt =
    CommandReceipt(
        trigger,
        ctx.aggregate.businessKey(),
        mapOf("jobId" to jobId.toString(), "state" to job.state.name),
    )
