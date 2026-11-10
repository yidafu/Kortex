package dev.yidafu.kortex.flow.core.kernel.command.handlers

import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.engine.ActivityInstRow
import dev.yidafu.kortex.flow.core.kernel.engine.TaskRow

object ProbeBridge {
    fun callTask(
        ctx: CommandContext,
        taskId: Long,
    ): TaskRow = requireTask(ctx, taskId)

    fun callInst(
        ctx: CommandContext,
        instId: Long,
    ): ActivityInstRow = requireInst(ctx, instId)
}
