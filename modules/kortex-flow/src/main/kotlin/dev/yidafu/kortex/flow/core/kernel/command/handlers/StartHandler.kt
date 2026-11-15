package dev.yidafu.kortex.flow.core.kernel.command.handlers

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.engine.AdvanceEngine
import dev.yidafu.kortex.flow.core.kernel.engine.EngineOps

/** START 启动（§2.5.1 命令目录行 1）：根执行 + 首活动推进 + transition_log(START) + instance.started */
object StartHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val cmd = ctx.command as FlowCommand.Start
        val startNode =
            ctx.ir.startOf(null)
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "定义缺 startEvent（V1 拦截面外）：${cmd.defKey}")
        val root = ctx.aggregate.newRootExecution(cmd.businessKey, cmd.actor, startNode.key, ctx.now())
        ctx.aggregate.instanceBinding =
            dev.yidafu.kortex.flow.core.kernel.engine
                .InstanceBinding(ctx.ir, cmd.defKey, ctx.defVersion, cmd.releaseId)
        ctx.events.transitionLog(ctx.aggregate, Trigger.START, toRef = startNode.key)
        ctx.events.event(FlowEventTypes.INSTANCE_STARTED)
        val outcome = AdvanceEngine.advance(ctx, root)
        return CommandReceipt(
            Trigger.START.name,
            cmd.businessKey,
            mapOf(
                "defKey" to cmd.defKey,
                "defVersion" to ctx.defVersion.toString(),
                "outcome" to EngineOps.outcomeOf(outcome),
                "wait" to EngineOps.waitOf(outcome),
            ),
        )
    }
}
