package dev.yidafu.kortex.flow.core.kernel.command

import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.DenyReason
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow
import dev.yidafu.kortex.flow.core.kernel.engine.TaskRow
import dev.yidafu.kortex.flow.core.kernel.ports.requireAdministrator

/**
 * 守卫链（CommandGuard）：四源（单据 / 实例 / 任务 / 身份）→ DenyReason 四类 →
 * 40950（M08 OperationGuard 同构）；挂起态 40960、任务不存在 40414、实例不存在 40413。
 *
 * 任务终态细分（40965 已签收 / 40966 已完）与配置门（operations / recall 开关）归各 handler
 * ——幂等回放优先于终态拒绝（I4），故终态判定在 handler 内部（可先命中回放）。
 */
object CommandGuard {
    fun check(
        command: FlowCommand,
        ctx: CommandContext,
    ) {
        when (command) {
            is FlowCommand.Start -> {
                checkStart(command, ctx)
            }

            is FlowCommand.Claim -> {
                withTask(ctx, command.taskId) {
                    checkSuspended(ctx)
                    checkClaimIdentity(it, command.actor)
                }
            }

            is FlowCommand.TaskComplete -> {
                withTask(ctx, command.taskId) {
                    checkSuspended(ctx)
                    checkTaskActor(it, command.actor)
                }
            }

            is FlowCommand.Reject -> {
                withTask(ctx, command.taskId) {
                    checkSuspended(ctx)
                    checkTaskActor(it, command.actor)
                }
            }

            is FlowCommand.Transfer -> {
                withTask(ctx, command.taskId) {
                    checkSuspended(ctx)
                    checkTaskActor(it, command.actor)
                }
            }

            is FlowCommand.AddSign -> {
                withTask(ctx, command.taskId) { checkSuspended(ctx) }
            }

            is FlowCommand.RemoveSign -> {
                withTask(ctx, command.taskId) { checkSuspended(ctx) }
            }

            is FlowCommand.Recall -> {
                withInstance(ctx) {
                    checkSuspended(ctx)
                    if (it.startedBy != command.actor) throw deny(command, DenyReason.IDENTITY, "撤回仅限发起人（startedBy = ${it.startedBy}）")
                }
            }

            is FlowCommand.BoundaryTimerFire -> {
                withInstance(ctx) { checkSuspended(ctx) }
            }

            is FlowCommand.TimeoutAction -> {
                withInstance(ctx) { checkSuspended(ctx) }
            }

            is FlowCommand.Skip -> {
                withInstance(ctx) { checkSuspended(ctx) }
            }

            is FlowCommand.ForceTerminate -> {
                withInstance(ctx) { checkSuspended(ctx) }
            }

            is FlowCommand.Suspend -> {
                withInstance(ctx) { }
            }

            is FlowCommand.Resume -> {
                withInstance(ctx) { }
            }

            is FlowCommand.Migrate -> {
                withInstance(ctx) { checkSuspended(ctx) }
            }

            // 死信管理两命令：只问身份闸。作业态守卫（DEAD 才可处置）在 handler——
            // 幂等回放优先于态拒；实例挂起与终态都不问（处置对象是作业行，认领侧另有挂起谓词）
            is FlowCommand.ReplayDeadJob -> {
                ctx.operationsAccess.requireAdministrator(command.actor)
            }

            is FlowCommand.DiscardDeadJob -> {
                ctx.operationsAccess.requireAdministrator(command.actor)
            }
        }
    }

    private fun checkStart(
        command: FlowCommand.Start,
        ctx: CommandContext,
    ) {
        // 定义缺失（40412）/ 挂起（40951）/ 重复发起（40961）三守卫——直连守卫面（差分驱动器同走）
        val suspended =
            ctx.startDefinitionSuspended ?: (
                ctx.definitions.latestPublished(command.defKey)?.suspended
                    ?: throw KortexException(FlowErrorCodes.DEF_NOT_FOUND, "定义无已发布版本：${command.defKey}")
            )
        if (suspended) throw KortexException(FlowErrorCodes.PROC_DEF_SUSPENDED, "定义挂起拒新发起（M4①）：${command.defKey}")
        if (ctx.aggregate.rootOrNull() != null) {
            throw KortexException(FlowErrorCodes.INSTANCE_ALREADY_EXISTS, "同 businessKey 已存在实例（一单据一实例）：${command.businessKey}")
        }
    }

    /** 挂起期操作拒（40960）——Suspend / Resume 自身不走本检查（幂等返回语义在 handler） */
    private fun checkSuspended(ctx: CommandContext) {
        val root = ctx.aggregate.root()
        if (root.state == ExecutionState.SUSPENDED) {
            throw KortexException(FlowErrorCodes.INSTANCE_SUSPENDED, "实例挂起期操作拒（M4①）：${root.instanceId}")
        }
    }

    private fun checkClaimIdentity(
        task: TaskRow,
        actor: String,
    ) {
        if (task.assignee != null) return // 已签收 → handler 40965（终态细分归 handler）
        val candidates = task.candidateUsers + task.candidateGroups
        if (candidates.isNotEmpty() && actor !in candidates) {
            throw denyTask(actor, "非候选集成员不可签收")
        }
    }

    /** 办理 / 驳回 / 转派身份守卫：签收人本人或待签收候选（sys:* 机器主体直通——R5） */
    private fun checkTaskActor(
        task: TaskRow,
        actor: String,
    ) {
        if (actor.startsWith(FlowCommand.SYSTEM_ACTOR.substringBefore(':') + ":")) return
        if (task.assignee != null) {
            if (task.assignee != actor) throw denyTask(actor, "非签收人不可办理")
        } else {
            val candidates = task.candidateUsers + task.candidateGroups
            if (candidates.isNotEmpty() && actor !in candidates) throw denyTask(actor, "非候选集成员不可办理")
        }
    }

    private inline fun withTask(
        ctx: CommandContext,
        taskId: Long,
        block: (TaskRow) -> Unit,
    ) {
        val task =
            ctx.aggregate.task(taskId)
                ?: throw KortexException(FlowErrorCodes.TASK_NOT_FOUND, "任务不存在：$taskId")
        block(task)
    }

    private fun withInstance(
        ctx: CommandContext,
        block: (ExecutionRow) -> Unit,
    ) {
        block(ctx.aggregate.root())
    }

    private fun deny(
        command: FlowCommand,
        reason: DenyReason,
        message: String,
    ): KortexException =
        KortexException(
            FlowErrorCodes.OPERATION_NOT_ALLOWED,
            message,
            listOf(FieldIssue("denyReason", reason.name), FieldIssue("command", command.javaClass.simpleName)),
        )

    private fun denyTask(
        actor: String,
        message: String,
    ): KortexException =
        KortexException(
            FlowErrorCodes.OPERATION_NOT_ALLOWED,
            message,
            listOf(FieldIssue("denyReason", DenyReason.IDENTITY.name), FieldIssue("actor", actor)),
        )
}
