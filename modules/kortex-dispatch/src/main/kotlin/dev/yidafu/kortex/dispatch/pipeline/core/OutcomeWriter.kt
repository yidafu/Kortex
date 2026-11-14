package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.api.DispatchEvent
import dev.yidafu.kortex.dispatch.api.DispatchEventPublisher
import dev.yidafu.kortex.dispatch.api.DispatchEvents
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.dispatch.api.WriteBackSnapshot
import dev.yidafu.kortex.dispatch.decision.domain.table.FallbackReason
import dev.yidafu.kortex.dispatch.decision.domain.table.WriteBackChannels
import org.springframework.stereotype.Component

/*
 * 写回器（§2.4.1 步 9⑥a）：端口四通道编排——CC 角色仅 dispatch.cc 事件不写任务；否则
 * addCandidatesIfUnclaimed（原子未签收校验 + 候选人/候选组写回，组维度 groupKey=分派角色）
 * → setVariables（dispatch_<role>_assignees）→ dispatch.completed 入箱。⑥a 归调用方事务
 * （TaskAssignmentPort 实现自理）；写回失败不重试不阻塞（WRITE_BACK_FAILED 注记——任务空
 * 候选进「未分配」）。dryRun 仅出预案不执行（三断言之一）。
 */

@Component
class OutcomeWriter(
    private val taskAssignment: TaskAssignmentPort,
    private val eventPublisher: DispatchEventPublisher,
) {
    /** 写回（预案/执行双形态）：通道组合 + failures + claimedSkip 快照 */
    fun writeBack(
        ctx: DispatchContext,
        result: PipelineResult,
    ): WriteBackSnapshot {
        if (ctx.trigger.dryRun) return planOf(claimedSkip = false, failures = emptyList())
        val taskId = ctx.trigger.taskId
        if (taskId == null) {
            // 无任务面触发（实例级/工单族）——仅事件通道（completed 入箱）
            eventPublisher.publishAfterCommit(
                DispatchEvent(
                    type = DispatchEvents.COMPLETED,
                    anchors =
                        buildMap {
                            put("businessKey", ctx.trigger.businessKey ?: ctx.trigger.instanceId)
                            result.resolution.hitRules
                                .firstOrNull()
                                ?.let { put("ruleKey", it.ruleKey) }
                        },
                ),
            )
            return planOf(claimedSkip = false, failures = emptyList())
        }
        val plan = planOf(claimedSkip = false, failures = emptyList())
        if (ctx.role == DispatchRole.CC) {
            // CC 角色仅事件不写任务
            eventPublisher.publishAfterCommit(DispatchEvent(type = DispatchEvents.CC, anchors = mapOf("taskId" to taskId)))
            return plan
        }
        val failures = mutableListOf<String>()
        val usernames = result.finalKeys.map { it.username }
        // 候选写回 = 原子「未签收校验 + 候选人/候选组」单命令（双通道同体）——异常按写回失败记账
        // （不重试不阻塞，§2.4.1 步 9）：候选双通道进 failures + WRITE_BACK_FAILED 注记，事件照发
        val unclaimed =
            try {
                taskAssignment.addCandidatesIfUnclaimed(taskId, usernames, groupKeyOf(ctx))
            } catch (exception: Exception) {
                failures += WriteBackChannels.TASK_CANDIDATE
                failures += WriteBackChannels.CANDIDATE_GROUP
                ctx.note("${FallbackReason.WRITE_BACK_FAILED.name}：${exception.message}") // 异常面进留痕不丢
                null
            }
        if (unclaimed == false) {
            // 已签收 → claimedSkip=true 整体跳过 + TASK_CLAIMED 注记（不自动改派）
            ctx.note(FallbackReason.TASK_CLAIMED.name)
            return planOf(claimedSkip = true, failures = emptyList())
        }
        runCatching {
            taskAssignment.setVariables(
                ctx.trigger.instanceId,
                mapOf(variableKeyOf(ctx) to usernames),
            )
        }.onFailure { failures += WriteBackChannels.VARIABLE }
        eventPublisher.publishAfterCommit(
            DispatchEvent(
                type = DispatchEvents.COMPLETED,
                anchors =
                    buildMap {
                        put("taskId", taskId)
                        put("businessKey", ctx.trigger.businessKey ?: ctx.trigger.instanceId)
                    },
            ),
        )
        return planOf(claimedSkip = false, failures = failures)
    }

    /** 写回预案快照（dryRun=预案；执行后=快照——通道组合与实际一致） */
    private fun planOf(
        claimedSkip: Boolean,
        failures: List<String>,
    ): WriteBackSnapshot =
        WriteBackSnapshot(
            plan =
                buildList {
                    add(WriteBackChannels.TASK_CANDIDATE)
                    add(WriteBackChannels.CANDIDATE_GROUP)
                    add(WriteBackChannels.VARIABLE)
                    add(WriteBackChannels.OUTBOX_PUSH)
                },
            failures = failures,
            claimedSkip = claimedSkip,
        )

    companion object {
        /** 候选组维度 groupKey = 分派角色（§2.4.1 步 9） */
        fun groupKeyOf(ctx: DispatchContext): String = "dispatch:${ctx.role.name.lowercase()}"

        /** 流程变量键 dispatch_<role>_assignees */
        fun variableKeyOf(ctx: DispatchContext): String = "dispatch_${ctx.role.name.lowercase()}_assignees"
    }
}
