package dev.yidafu.kortex.flow.core.kernel.command.handlers

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * MIGRATE 迁移单单执行体（§2.5.8⑦）：预检（映射存在 / 停靠语义同型 / join 基数一致——dry-run
 * 同规则单源，BLOCKING = 42260）→ 执行重挂（activity_id 换目标版节点 + MI / join 记账平移 +
 * 作业节点引用重映射、due 保留）→ 目标版 IR 换钉（store 落绑定）。
 */
object MigrateHandler : CommandHandler {
    override fun apply(ctx: CommandContext): CommandReceipt {
        val cmd = ctx.command as FlowCommand.Migrate
        val root = ctx.aggregate.root()
        if (root.isTerminal) {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "实例已终局（迁移拒）")
        }
        precheck(ctx, cmd)
        val mapping = cmd.activityMapping
        ctx.aggregate.executions.values
            .filter { !it.isTerminal }
            .forEach { exec ->
                exec.activityId = mapping[exec.activityId]
                ctx.aggregate.markDirty(exec)
            }
        ctx.aggregate.activityInsts.values
            .filter { !it.state.isFinal }
            .forEach { inst ->
                // 预检已验证执行停靠节点全集；getValue = 防御性硬失败（预检面外零容错）
                inst.activityId = mapping.getValue(inst.activityId)
                ctx.aggregate.markDirty(inst)
            }
        ctx.aggregate.jobs.values
            .filter { it.state != JobState.DONE && it.state != JobState.DEAD }
            .forEach { job ->
                job.nodeKey = cmd.activityMapping[job.nodeKey] ?: job.nodeKey
                job.attachedToKey = cmd.activityMapping[job.attachedToKey] ?: job.attachedToKey
                ctx.aggregate.markDirty(job)
            }
        ctx.aggregate.migratedIr = cmd.targetIr
        ctx.events.transitionLog(
            ctx.aggregate,
            Trigger.MIGRATE,
            detail =
                buildJsonObject {
                    put("targetDefKey", cmd.targetDefKey)
                    put("targetVersion", cmd.targetVersion)
                },
        )
        ctx.events.event(FlowEventTypes.INSTANCE_MIGRATED)
        return CommandReceipt(
            Trigger.MIGRATE.name,
            ctx.aggregate.businessKey(),
            mapOf("targetDefKey" to cmd.targetDefKey, "targetVersion" to cmd.targetVersion.toString()),
        )
    }

    /** 预检（§2.5.9/§2.9：BLOCKING 项硬阻断——映射缺失 / 目标节点不存在 / 停靠语义不同型 / join 基数不一致） */
    private fun precheck(
        ctx: CommandContext,
        cmd: FlowCommand.Migrate,
    ) {
        precheckExecutions(ctx, cmd)
        precheckInstances(ctx, cmd)
        precheckJoinRecords(ctx, cmd)
    }

    /** 执行行停靠预检：映射存在 / 目标节点存在 / 停靠语义同型 */
    private fun precheckExecutions(
        ctx: CommandContext,
        cmd: FlowCommand.Migrate,
    ) {
        ctx.aggregate.executions.values
            .filter { !it.isTerminal }
            .forEach { exec ->
                val sourceKey = exec.activityId
                if (sourceKey == null) {
                    throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "执行行缺当前活动：${exec.id}")
                }
                val targetKey =
                    cmd.activityMapping[sourceKey]
                        ?: throw KortexException(FlowErrorCodes.MIGRATION_PRECHECK_BLOCKING, "迁移预检 BLOCKING：活动映射缺失：$sourceKey")
                val targetNode =
                    cmd.targetIr.node(targetKey)
                        ?: throw KortexException(FlowErrorCodes.MIGRATION_PRECHECK_BLOCKING, "迁移预检 BLOCKING：目标版节点不存在：$targetKey")
                val sourceNode = ctx.ir.node(sourceKey)
                if (sourceNode == null) {
                    throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "IR 节点缺失：$sourceKey")
                }
                if (sourceNode.type != targetNode.type) {
                    throw KortexException(
                        FlowErrorCodes.MIGRATION_PRECHECK_BLOCKING,
                        "迁移预检 BLOCKING：停靠语义不同型（${sourceNode.type} → ${targetNode.type}）：$sourceKey",
                    )
                }
            }
    }

    /** 活动实例映射预检（join 记账行随全集覆盖） */
    private fun precheckInstances(
        ctx: CommandContext,
        cmd: FlowCommand.Migrate,
    ) {
        ctx.aggregate.activityInsts.values
            .filter { !it.state.isFinal }
            .forEach { inst ->
                if (cmd.activityMapping[inst.activityId] == null) {
                    throw KortexException(FlowErrorCodes.MIGRATION_PRECHECK_BLOCKING, "迁移预检 BLOCKING：活动实例映射缺失：${inst.activityId}")
                }
            }
    }

    /** join 记账预检：映射直取（insts 全集已验）+ 基数一致性（入度 = fork_base） */
    private fun precheckJoinRecords(
        ctx: CommandContext,
        cmd: FlowCommand.Migrate,
    ) {
        ctx.aggregate.activityInsts.values
            .filter { it.forkBase != null && !it.state.isFinal }
            .forEach { record ->
                // 预检 insts 全集已验映射存在——此处直取（getValue 硬失败为预检面外零容错）
                val targetKey = cmd.activityMapping.getValue(record.activityId)
                val targetInDegree = cmd.targetIr.inDegree(targetKey)
                if (!targetInDegree.equals(record.forkBase)) {
                    throw KortexException(
                        FlowErrorCodes.MIGRATION_PRECHECK_BLOCKING,
                        "迁移预检 BLOCKING：join 基数不一致（${record.forkBase} → $targetInDegree）：${record.activityId}",
                    )
                }
            }
    }
}
