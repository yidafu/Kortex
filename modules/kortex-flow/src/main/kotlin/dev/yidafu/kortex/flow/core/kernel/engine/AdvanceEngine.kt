package dev.yidafu.kortex.flow.core.kernel.engine

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.IrEdge
import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext

/**
 * 推进引擎（§2.5.6）：「离活动 → 边选择 → 网关穿越 → 停靠」链式推进，命令事务内原子可见；
 * 步数上界 = 动态死环纵深（kortex.flow.kernel.max-advance-steps，越界 40964）。
 */
object AdvanceEngine {
    fun advance(
        ctx: CommandContext,
        from: ExecutionRow,
    ): DockResult {
        var cursor = from
        var steps = 0
        while (true) {
            if (++steps > ctx.config.maxAdvanceSteps) {
                throw KortexException(FlowErrorCodes.CONCURRENT_MODIFICATION, "advance 步数上界（动态死环纵深）：${from.id}")
            }
            val currentKey =
                cursor.activityId
                    ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "执行行缺当前活动键：${cursor.id}")
            val node =
                ctx.ir.node(currentKey)
                    ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "IR 节点缺失（迁移映射残余）：$currentKey")
            when (val d = NodeBehaviors.of(node.type).enter(ctx, node, cursor)) {
                is DockOrPass.Dock -> {
                    return DockResult.Docked(d.wait)
                }

                is DockOrPass.Complete -> {
                    if (node.type == NodeType.END) {
                        recordTransientHistory(ctx, cursor, node)
                        return ScopeResolver.finishScope(ctx, cursor, d.terminate)
                    } else {
                        // 行为模型实例级传播（子流程收尾连带全实例完成）——不再重复收尾
                        return if (d.terminate) DockResult.InstanceTerminated else DockResult.InstanceCompleted
                    }
                }

                is DockOrPass.Pass -> {
                    recordTransientHistory(ctx, cursor, node)
                    val outcome = cross(ctx, cursor, d.chosen)
                    outcome.terminal?.let { return it }
                    cursor = outcome.cursor
                }
            }
        }
    }

    /**
     * 边选择（§2.5.6 cross）：单出边原位推进；多出边 = fork——本执行走首边，其余每边派生子执行
     * 分别同步 advance（事务内链式，§2.5.6「每出边派生子执行分别 advance」）。子支全实例终局即时传播。
     */
    private fun cross(
        ctx: CommandContext,
        exec: ExecutionRow,
        edges: List<IrEdge>,
    ): CrossOutcome {
        moveCursor(ctx, exec, edges[0].target)
        for (i in 1 until edges.size) {
            val branch = ctx.aggregate.newChildExecution(exec, exec.scope, edges[i].target, ctx.now())
            val r = advance(ctx, branch)
            if (r !is DockResult.Docked) {
                // 子支实例级终局即时传播（§2.5.6「每出边派生子执行分别 advance」）
                return CrossOutcome(exec, r)
            }
        }
        return CrossOutcome(exec, null)
    }

    /** 执行行原位推进（瞬态过渡不落库——activity_id 原位更新即推进，§2.6） */
    private fun moveCursor(
        ctx: CommandContext,
        exec: ExecutionRow,
        target: String,
    ) {
        exec.activityId = target
        ctx.aggregate.markDirty(exec)
    }

    /** 瞬态节点历史全记（hi_activity 瞬态行 entered = completed 同刻——§2.5.6，与 Flowable hi_actinst 同口径） */
    private fun recordTransientHistory(
        ctx: CommandContext,
        exec: ExecutionRow,
        node: IrNode,
    ) {
        val now = ctx.now()
        ctx.aggregate.hiActivities.add(
            dev.yidafu.kortex.flow.core.kernel.engine.HiActivityRow(
                instanceId = exec.instanceId,
                activityId = node.key,
                executionId = exec.id,
                enteredAt = now,
                completedAt = now,
                finalState = null,
            ),
        )
    }
}

/** 穿越结果：光标执行 + 子支传播的实例级终局（null = 无） */
data class CrossOutcome(
    val cursor: ExecutionRow,
    val terminal: DockResult?,
)
