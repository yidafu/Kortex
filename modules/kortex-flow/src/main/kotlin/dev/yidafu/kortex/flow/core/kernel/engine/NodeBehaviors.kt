package dev.yidafu.kortex.flow.core.kernel.engine

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.IrEdge
import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.WaitReason
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.ports.AssignmentQuery
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskRequest
import kotlin.time.Duration
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 行为模型（§2.5.7 NodeBehavior 契约）：enter = 停靠 / 穿越 / 收尾判定；行为实现无状态，
 * 状态全在聚合行（差分与单测替身面就绪）。完成触发（onComplete）归各命令 handler——
 * 触发源即命令（行为卡 onComplete 列 = TASK_COMPLETE / job 到点命令 / 到达分支推进）；
 * 取消集枚举单点 = [ExecutionAggregate.activeInScope]（CancelSet）——与 §2.5.7 行为卡逐行对应。
 */
sealed interface DockOrPass {
    /** 停靠等待点（userTask / MI / 定时捕获 / join 未满 / 子流程作用域） */
    data class Dock(
        val wait: WaitReason,
    ) : DockOrPass

    /** 网关 / start / join 放行；join 可把游标交还给原 fork 执行。 */
    data class Pass(
        val chosen: List<IrEdge>,
        val continuation: ExecutionRow? = null,
    ) : DockOrPass

    /** end：作用域收尾 / 全树终结 */
    data class Complete(
        val terminate: Boolean,
    ) : DockOrPass
}

/** NodeType → Behavior 注册表（sealed 注册——T1 新型 = 增 Behavior 不改旧，§2.5.7） */
interface NodeBehavior {
    fun enter(
        ctx: CommandContext,
        node: IrNode,
        exec: ExecutionRow,
    ): DockOrPass
}

object NodeBehaviors {
    /** 注册表单点（exhaustive when——编译期保证 T0 全型覆盖） */
    fun of(type: NodeType): NodeBehavior =
        when (type) {
            NodeType.START -> StartBehavior
            NodeType.END -> EndBehavior
            NodeType.USER_TASK -> UserTaskBehavior
            NodeType.EXCLUSIVE_GATEWAY -> ExclusiveGatewayBehavior
            NodeType.PARALLEL_GATEWAY -> ParallelGatewayBehavior
            NodeType.MI_TASK -> MiTaskBehavior
            NodeType.INTERMEDIATE_TIMER -> IntermediateTimerBehavior
            NodeType.BOUNDARY_TIMER -> BoundaryTimerBehavior
            NodeType.SUBPROCESS -> SubprocessBehavior
            NodeType.SERVICE_TASK -> ServiceTaskBehavior
        }
}

/** start：瞬态 Pass（出边数 = 1 由 V1 保证；运行期残余多出边按 fork 形态处理） */
object StartBehavior : NodeBehavior {
    override fun enter(
        ctx: CommandContext,
        node: IrNode,
        exec: ExecutionRow,
    ): DockOrPass {
        val out = ctx.ir.outgoing(node.key)
        if (out.isEmpty()) {
            throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "start 无出边（V1 配平拦截面外）：${node.key}")
        }
        return DockOrPass.Pass(out)
    }
}

/** end：Complete（terminate 位由 IR 承载——§2.3 endEvent 卡；错误 end = T0 语义位同无类型处理） */
object EndBehavior : NodeBehavior {
    override fun enter(
        ctx: CommandContext,
        node: IrNode,
        exec: ExecutionRow,
    ): DockOrPass = DockOrPass.Complete(node.terminate)
}

/** 候选集解析查询组装（三调用点单源——节点 + FL8 投影 + 实例锚；S1 候选直取接线） */
private fun assignmentQuery(
    ctx: CommandContext,
    node: IrNode,
): AssignmentQuery =
    AssignmentQuery(
        node = node,
        projection = ctx.projection.projectionFor(node.key),
        instanceId = ctx.aggregate.businessKey(),
        releaseId = ctx.releaseId,
        defKey = ctx.ir.processKey,
        defVersion = ctx.defVersion,
        // 根执行行命令上下文内必在（I7）；started_by 自 V17 建表即有且 START 恒写 actor——
        // orEmpty 仅为类型收口（String? → String），无数据面缺位臂
        initiator =
            ctx.aggregate
                .root()
                .startedBy
                .orEmpty(),
    )

/**
 * userTask：活动实例 ACTIVE + 候选集解析（AssignmentPort 唯一入口）→ 任务行 + 边界 / 超时作业登记。
 * 候选集空 = 分派解析配置错误 → 40950（DenyReason.TASK——任务面不可开工）。
 */
object UserTaskBehavior : NodeBehavior {
    override fun enter(
        ctx: CommandContext,
        node: IrNode,
        exec: ExecutionRow,
    ): DockOrPass {
        val candidates = ctx.assignment.resolve(assignmentQuery(ctx, node))
        if (candidates.isEmpty()) {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "候选集解析为空（任务面不可开工）：${node.key}")
        }
        val inst = ctx.aggregate.newActivityInst(exec, node.key, ctx.now())
        val task = ctx.aggregate.newTask(inst, node.name, candidates)
        // R12-c onTaskCreated（E18）：任务行创建后、聚合 flush 前——seed 产物落 kx_flow_task.seed_json
        ctx.taskHook
            ?.onTaskCreated(
                dev.yidafu.kortex.flow.core.kernel.ports.TaskHookContext(
                    businessKey = ctx.aggregate.businessKey(),
                    defKey = ctx.ir.processKey,
                    nodeKey = node.key,
                    taskId = task.id,
                    assignee = task.assignee,
                    candidateUsers = candidates,
                ),
            )?.let { seed -> task.seedJson = seed }
        registerHostJobs(ctx, node, inst.id)
        return DockOrPass.Dock(WaitReason.USER_TASK)
    }
}

/**
 * MI：父实例（计数四列）+ 并行全展开 / 顺序仅首个（§2.5.8②）。基数 = 候选集 size——
 * 不开放 loopCardinality 字面量（§2.3 防漂移）；空候选 = 40950 同 userTask。
 */
object MiTaskBehavior : NodeBehavior {
    override fun enter(
        ctx: CommandContext,
        node: IrNode,
        exec: ExecutionRow,
    ): DockOrPass {
        val approval = requireApproval(node)
        val assignees = ctx.assignment.resolve(assignmentQuery(ctx, node))
        if (assignees.isEmpty()) {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "MI 基数解析为空（会签不可展开）：${node.key}")
        }
        val parent =
            ctx.aggregate.newActivityInst(exec, node.key, ctx.now()).apply {
                miRole = MiRole.PARENT
                miTotal = assignees.size
                miActive = if (approval.sequential) 1 else assignees.size
                if (approval.sequential) miRemainingAssignees = assignees.drop(1)
            }
        val count = if (approval.sequential) 1 else assignees.size
        expand(ctx, node, parent, exec, assignees.take(count))
        registerHostJobs(ctx, node, parent.id)
        return DockOrPass.Dock(WaitReason.MI)
    }

    /** 顺序 MI 递产下一个子任务（完成推进时调用——§2.5.8②「完成递产下一个」） */
    fun spawnNext(
        ctx: CommandContext,
        node: IrNode,
        parent: ActivityInstRow,
    ) {
        if (parent.miActive == 0) {
            val remaining =
                parent.miRemainingAssignees
                    ?: throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "存量顺序会签缺冻结名单，无法安全继续")
            val next =
                remaining.firstOrNull()
                    ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "顺序会签未收敛但冻结名单已耗尽")
            val nextIndex =
                ctx.aggregate.activityInsts.values
                    .count { it.parentInstId == parent.id }
            val exec =
                ctx.aggregate.execution(parent.executionId)
                    ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "聚合行引用缺失（I7 违例路径）")
            val child =
                ctx.aggregate.newActivityInst(exec, node.key, ctx.now()).apply {
                    parentInstId = parent.id
                    miRole = MiRole.CHILD
                    miIndex = nextIndex
                }
            ctx.aggregate.newTask(child, node.name, listOf(next), miInstId = parent.id)
            parent.miRemainingAssignees = remaining.drop(1)
            parent.miActive = 1
            ctx.aggregate.markDirty(parent)
        }
    }

    private fun expand(
        ctx: CommandContext,
        node: IrNode,
        parent: ActivityInstRow,
        exec: ExecutionRow,
        assignees: List<String>,
    ) {
        for (index in assignees.indices) {
            val child =
                ctx.aggregate.newActivityInst(exec, node.key, ctx.now()).apply {
                    parentInstId = parent.id
                    miRole = MiRole.CHILD
                    miIndex = index
                }
            ctx.aggregate.newTask(child, node.name, listOf(assignees[index]), miInstId = parent.id)
        }
    }

    private fun requireApproval(node: IrNode) =
        node.approval ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "MI 节点缺 approval 声明（V5 拦截面外）：${node.key}")
}

/** 排他网关：条件序求值首真 + default 兜底（无真无默认 = V1 已拦，运行期残余 50001） */
object ExclusiveGatewayBehavior : NodeBehavior {
    override fun enter(
        ctx: CommandContext,
        node: IrNode,
        exec: ExecutionRow,
    ): DockOrPass {
        val outgoing = ctx.ir.outgoing(node.key)
        val firstTrue = outgoing.firstOrNull { !it.isDefault && ctx.evaluateCondition(it) }
        if (firstTrue != null) {
            return DockOrPass.Pass(listOf(firstTrue))
        }
        val defaultEdge = outgoing.firstOrNull { it.isDefault }
        if (defaultEdge != null) {
            return DockOrPass.Pass(listOf(defaultEdge))
        }
        throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "排他网关无真无默认出边（V1 拦截面外）：${node.key}")
    }
}

/**
 * 并行网关：fork 放行全出边，join 未满停靠，满时消费分支并交回原 fork 执行续流。
 */
object ParallelGatewayBehavior : NodeBehavior {
    override fun enter(
        ctx: CommandContext,
        node: IrNode,
        exec: ExecutionRow,
    ): DockOrPass {
        val inDegree = ctx.ir.inDegree(node.key)
        val outgoing = ctx.ir.outgoing(node.key)
        if (inDegree <= 1) {
            if (outgoing.isEmpty()) {
                throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "网关无出边（V1 拦截面外）：${node.key}")
            }
            return DockOrPass.Pass(outgoing)
        }
        val record = arriveAtJoin(ctx, node, exec, inDegree)
        if (record.arrivedCount < inDegree) {
            return DockOrPass.Dock(WaitReason.JOIN)
        }
        val arrived = ctx.aggregate.runningExecutionsAt(node.key)
        val anchor =
            ctx.aggregate.joinAnchor(arrived, inDegree)
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "并行汇聚缺少同一 fork 的完整分支：${node.key}")
        arrived
            .filter { it.id != anchor.id }
            .forEach { ctx.aggregate.endExecution(it, ExecutionState.TERMINATED, ctx.now()) }
        record.arrivedCount = 0
        ctx.aggregate.completeActivityInst(record, ctx.now())
        return DockOrPass.Pass(outgoing, continuation = anchor)
    }

    /** 到达记账（并发首达竞态 = 活跃记账行部分唯一索引拦一 → 冲突重试收敛，§2.5.8①） */
    private fun arriveAtJoin(
        ctx: CommandContext,
        node: IrNode,
        exec: ExecutionRow,
        inDegree: Int,
    ): ActivityInstRow {
        val record =
            ctx.aggregate.activeJoinRecord(node.key)
                ?: ctx.aggregate.newActivityInst(exec, node.key, ctx.now()).apply { forkBase = inDegree }
        record.arrivedCount += 1
        ctx.aggregate.markDirty(record)
        return record
    }
}

/** 中间定时捕获：活动实例 ACTIVE + TIMER job（timeDuration ISO-8601）→ 停靠等待到点命令 */
object IntermediateTimerBehavior : NodeBehavior {
    override fun enter(
        ctx: CommandContext,
        node: IrNode,
        exec: ExecutionRow,
    ): DockOrPass {
        val timer = node.timer ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "定时捕获缺 timeDuration（V1 拦截面外）：${node.key}")
        ctx.aggregate.newActivityInst(exec, node.key, ctx.now())
        ctx.aggregate.newIntermediateJob(node.key, ctx.now() + parseDuration(timer.timeDuration, node.key))
        return DockOrPass.Dock(WaitReason.TIMER)
    }
}

/** 边界事件不独立停靠（随宿主登记 job）——直接进入 = 编译期配平漏网，防御 50001 */
object BoundaryTimerBehavior : NodeBehavior {
    override fun enter(
        ctx: CommandContext,
        node: IrNode,
        exec: ExecutionRow,
    ): DockOrPass = throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "边界事件不可独立进入（挂接宿主经随行作业）：${node.key}")
}

/**
 * 嵌入子流程：作用域锚活动实例（挂当前执行，当前执行停靠等待内部收尾）+ 作用域子执行进入
 * 内部 start 推进（§2.5.7 行为卡 SUBPROCESS 行）；内部 end → 作用域收尾续外层（ScopeResolver）。
 */
object SubprocessBehavior : NodeBehavior {
    override fun enter(
        ctx: CommandContext,
        node: IrNode,
        exec: ExecutionRow,
    ): DockOrPass {
        ctx.aggregate.newActivityInst(exec, node.key, ctx.now())
        val start =
            ctx.ir.startOf(node.key)
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "子流程缺内部 start（V1 拦截面外）：${node.key}")
        val scopeExec = ctx.aggregate.newChildExecution(exec, ScopeType.SUBPROCESS, start.key, ctx.now())
        val inner = AdvanceEngine.advance(ctx, scopeExec)
        return if (inner == DockResult.InstanceCompleted || inner == DockResult.InstanceTerminated) {
            inner.toDockOrPass()
        } else {
            DockOrPass.Dock(WaitReason.SUBPROCESS)
        }
    }
}

/**
 * 服务任务（T1，§2.5.7 行为卡 SERVICE_TASK 行）：同步直执瞬态节点——持久活动实例 + 命令事务内
 * 执行器调用（重试 / 超时钳制 / 载体路由全在 ServiceTaskExecutorPort 实现侧），完成后沿唯一出边续推。
 * 失败 CONTINUE 语义（首批）= 不抛不阻塞走默认出线，失败摘要与 outputs 经 flow.service.executed
 * 事件留痕（ACTIVITY_COMPLETED 保持单发——由 completeSingleAndAdvance 内标准发射）。
 * 形态约束：不返回 Pass——AdvanceEngine Pass 臂无条件记瞬态历史，会与 completeActivityInst 的
 * hi 写双记；走 SubprocessBehavior 同款 enter 内递归。
 */
object ServiceTaskBehavior : NodeBehavior {
    override fun enter(
        ctx: CommandContext,
        node: IrNode,
        exec: ExecutionRow,
    ): DockOrPass {
        val outgoing = ctx.ir.outgoing(node.key)
        if (outgoing.size != 1) {
            throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "服务任务出边恒一（V1 拦截面外）：${node.key}")
        }
        val config =
            node.serviceTask
                ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "服务任务缺扩展（V3 拦截面外）：${node.key}")
        val inst = ctx.aggregate.newActivityInst(exec, node.key, ctx.now())
        val result =
            ctx.serviceTaskExecutor.execute(
                ServiceTaskRequest(
                    defKey = ctx.ir.processKey,
                    processVersion = ctx.defVersion,
                    nodeKey = node.key,
                    instanceId = exec.instanceId,
                    businessKey = ctx.aggregate.businessKey(),
                    startedBy = exec.startedBy,
                    config = config,
                ),
            )
        ctx.events.event(
            FlowEventTypes.SERVICE_EXECUTED,
            node.key,
            buildJsonObject {
                put("carrier", config.carrier.name)
                put("success", result.success)
                if (!result.success) put("error", result.error ?: "service-task-failed")
                if (result.outputs.isNotEmpty()) put("outputs", result.outputs)
            },
        )
        val inner = EngineOps.completeSingleAndAdvance(ctx, inst)
        return inner.toDockOrPass()
    }
}

/** 停靠 / 穿越后的推进结果（AdvanceEngine 返回面） */
sealed interface DockResult {
    data class Docked(
        val wait: WaitReason,
    ) : DockResult

    /** 根作用域收尾完成（§2.5.8⑤——根执行 COMPLETED + 无其余活跃执行） */
    data object InstanceCompleted : DockResult

    /** terminate end / 全树终结 */
    data object InstanceTerminated : DockResult

    fun toDockOrPass(): DockOrPass =
        when (this) {
            is Docked -> DockOrPass.Dock(wait)
            InstanceCompleted -> DockOrPass.Complete(false)
            InstanceTerminated -> DockOrPass.Complete(true)
        }
}

/** 宿主活动随行作业登记：边界定时（中断 / 非中断）+ M4③ 超时动作集（§2.5.7 行为卡） */
internal fun registerHostJobs(
    ctx: CommandContext,
    host: IrNode,
    hostInstId: Long,
) {
    ctx.ir.nodes
        .filter { it.type == NodeType.BOUNDARY_TIMER && it.attachedTo == host.key }
        .forEach { boundary ->
            val timer =
                boundary.timer
                    ?: throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "边界事件缺 timeDuration（V1 拦截面外）：${boundary.key}")
            val task = ctx.aggregate.tasksOfInst(hostInstId).firstOrNull()
            ctx.aggregate.newBoundaryJob(
                boundary.key,
                host.key,
                ctx.now() + parseDuration(timer.timeDuration, boundary.key),
                task?.id,
                boundary.cancelActivity ?: true,
            )
        }
    val timeout = host.timeout
    val timer = host.timer
    if (timeout != null && timer != null && timeout.actions.isNotEmpty()) {
        val task = ctx.aggregate.tasksOfInst(hostInstId).firstOrNull()
        timeout.actions.forEach { action ->
            ctx.aggregate.newTimeoutActionJob(
                host.key,
                host.key,
                ctx.now() + parseDuration(timer.timeDuration, host.key),
                task?.id,
                dev.yidafu.kortex.flow.core.kernel
                    .TimeoutJobPayload(action.name, task?.id, host.key),
            )
        }
    }
}

/** ISO-8601 duration 解析（非法 = 运行期防御 50001——V1 应拦；原因串入消息，异常体不透传内核边界） */
@Suppress("SwallowedException")
internal fun parseDuration(
    timeDuration: String,
    nodeKey: String,
): Duration =
    try {
        Duration.parseIsoString(timeDuration)
    } catch (e: IllegalArgumentException) {
        throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "timeDuration 非法 ISO-8601：$nodeKey/$timeDuration（${e.message}）")
    }
