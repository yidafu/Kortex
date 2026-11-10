package dev.yidafu.kortex.flow.core.kernel.command.handlers

import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.engine.TaskRow

object MsgProbe {
    fun call(
        ctx: CommandContext,
        taskId: Long,
    ): TaskRow = requireTask(ctx, taskId)
}
