package dev.yidafu.kortex.flow.core.kernel.command.handlers

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt
import dev.yidafu.kortex.flow.core.kernel.engine.ActivityInstRow
import dev.yidafu.kortex.flow.core.kernel.engine.TaskRow

/**
 * 命令 handler 契约（handlers/ 每命令一 handler）：纯编排可重入——读集重载 → 前置校验 →
 * 聚合内存变更（AdvanceEngine / EngineOps 协作）→ 返回回执；flush 由 dispatcher 统一收口。
 */
interface CommandHandler {
    fun apply(ctx: CommandContext): CommandReceipt
}

/** 任务装载防御（守卫已保证存在性——此处为直连 handler 单测的防御位） */
internal fun requireTask(
    ctx: CommandContext,
    taskId: Long,
): TaskRow {
    val row = ctx.aggregate.task(taskId)
    if (row == null) {
        throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "任务行缺失（守卫拦截面外）：$taskId")
    }
    return row
}

internal fun requireInst(
    ctx: CommandContext,
    instId: Long,
): ActivityInstRow {
    val row = ctx.aggregate.activityInst(instId)
    if (row == null) {
        throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "活动实例行缺失（守卫拦截面外）：$instId")
    }
    return row
}
