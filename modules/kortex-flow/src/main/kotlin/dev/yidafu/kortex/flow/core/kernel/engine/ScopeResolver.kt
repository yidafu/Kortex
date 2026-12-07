package dev.yidafu.kortex.flow.core.kernel.engine

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 作用域解析（§2.5.5 ScopeResolver）：打回域级打断的作用域定位（§2.5.8③）+ 作用域收尾与
 * 实例完成判定（§2.5.8⑤）+ 全树终结。
 */
object ScopeResolver {
    /** 作用域收尾分发（AdvanceEngine Complete 臂入口） */
    fun finishScope(
        ctx: CommandContext,
        exec: ExecutionRow,
        terminate: Boolean,
    ): DockResult =
        if (terminate) {
            terminateInstance(ctx, Trigger.FORCE_TERMINATE, FlowEventTypes.INSTANCE_TERMINATED)
        } else {
            when (exec.scope) {
                ScopeType.PROCESS -> finishInstance(ctx, exec)
                ScopeType.SUBPROCESS -> finishSubprocess(ctx, exec)
            }
        }

    /** 根作用域收尾：实例完成判定 = 抵达 end 且根作用域内无其余活跃执行（§2.5.8⑤） */
    fun finishInstance(
        ctx: CommandContext,
        root: ExecutionRow,
    ): DockResult {
        val others =
            ctx.aggregate.executions.values
                .filter { it.id != root.id && !it.isTerminal }
        if (others.isNotEmpty()) {
            throw KortexException(
                FlowErrorCodes.KERNEL_DEFENSIVE,
                "实例收尾时存在其余活跃执行（V1 配平拦截面外）：" + others.joinToString { it.id.toString() },
            )
        }
        ctx.aggregate.endExecution(root, ExecutionState.COMPLETED, ctx.now())
        ctx.events.event(FlowEventTypes.INSTANCE_COMPLETED, payload = ApprovalConclusion.payload(ctx))
        return DockResult.InstanceCompleted
    }

    /** 子流程作用域收尾：锚活动完成 → 外层执行继续推进（§2.5.8⑤「内部 end → 作用域收尾」） */
    fun finishSubprocess(
        ctx: CommandContext,
        scopeExec: ExecutionRow,
    ): DockResult {
        val innerOthers =
            ctx.aggregate
                .executionsInSubtree(scopeExec.id)
                .filter { !scopeExec.id.equals(it.id) }
                .filter { !it.isTerminal }
        if (innerOthers.isNotEmpty()) {
            throw KortexException(
                FlowErrorCodes.KERNEL_DEFENSIVE,
                "子流程收尾时存在其余活跃内部执行（V1 拦截面外）：" + innerOthers.joinToString { it.id.toString() },
            )
        }
        ctx.aggregate.endExecution(scopeExec, ExecutionState.COMPLETED, ctx.now())
        val parentExec =
            ctx.aggregate.execution(requireNotNull(scopeExec.parentExecutionId) { "子流程作用域执行必有父执行" })
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "子流程父执行缺失：${scopeExec.id}")
        val anchorKey =
            parentExec.activityId
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "父执行缺锚活动：${parentExec.id}")
        val anchor =
            ctx.aggregate.instsOfNode(anchorKey).firstOrNull { parentExec.id.equals(it.executionId) && !it.state.isFinal }
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "子流程锚活动实例缺失：$anchorKey")
        ctx.aggregate.completeActivityInst(anchor, ctx.now())
        ctx.events.event(FlowEventTypes.ACTIVITY_COMPLETED, anchorKey)
        // 父执行沿锚活动出边移出（防重入子流程——父停靠位仍在 sp 键上）
        val outEdge =
            ctx.ir.outgoing(anchorKey).firstOrNull()
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "子流程锚活动无出边（V1 拦截面外）：$anchorKey")
        parentExec.activityId = outEdge.target
        ctx.aggregate.markDirty(parentExec)
        return AdvanceEngine.advance(ctx, parentExec)
    }

    /**
     * 全树终结（§2.3 terminate end / FORCE_TERMINATE / REJECT·TERMINATE / AUTO_REJECT 共用）：
     * 全活动 / 任务 CANCELLED_BY_TERMINATE + 挂接作业 DONE + 全执行终值 TERMINATED。
     */
    fun terminateInstance(
        ctx: CommandContext,
        trigger: Trigger,
        eventType: String,
    ): DockResult {
        val root = ctx.aggregate.root()
        EngineOps.cancelSet(ctx, ctx.aggregate.activeInScope(root.id), TaskState.CANCELLED_BY_TERMINATE)
        ctx.aggregate.executions.values
            .filter { !it.isTerminal }
            .forEach { ctx.aggregate.endExecution(it, ExecutionState.TERMINATED, ctx.now()) }
        ctx.events.transitionLog(ctx.aggregate, trigger, detail = buildJsonObject { put("reason", trigger.name) })
        // 终止原因随事件载荷发射（AUTO_REJECT / FORCE_TERMINATE / REJECT_TERMINATE / terminate end 共用）：
        // 审批桥据此区分「驳回终止」与「强终/超时」——不得把无 REJECT 票的终止误判为审批通过。
        ctx.events.event(eventType, payload = buildJsonObject { put("reason", trigger.name) })
        return DockResult.InstanceTerminated
    }

    /**
     * 打回目标作用域定位（§2.5.8③）：目标所在（子）流程作用域执行——沿 parentKey 链自内向外
     * 找首个活跃作用域执行；根作用域目标 = 根执行。目标作用域已消亡（子流程已收尾且外层已前进）
     * = 40967（作用域重建随 F3 差分批——T0 内核只回退活跃作用域）。
     */
    fun scopeOf(
        ctx: CommandContext,
        targetKey: String,
    ): ExecutionRow {
        val targetNode =
            ctx.ir.node(targetKey)
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "打回目标节点缺失：$targetKey")
        var parentKey: String? = targetNode.parentKey
        while (parentKey != null) {
            val scopeExec =
                ctx.aggregate.executions.values.firstOrNull {
                    it.scope == ScopeType.SUBPROCESS &&
                        !it.isTerminal &&
                        ctx.aggregate.execution(it.parentExecutionId ?: -1)?.activityId == parentKey
                }
            if (scopeExec != null) return scopeExec
            parentKey = ctx.ir.node(parentKey)?.parentKey
        }
        return ctx.aggregate.root()
    }
}
