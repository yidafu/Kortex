package dev.yidafu.kortex.flow.core.kernel.engine

import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Normal end decides approval from effective activity activations, not from all votes ever cast. */
internal object ApprovalConclusion {
    fun payload(ctx: CommandContext): JsonObject {
        val lastByNode =
            ctx.aggregate.activityInsts.values
                .filter { it.miRole != MiRole.CHILD }
                .groupBy { it.activityId }
                .values
                .mapNotNull { activations -> activations.maxByOrNull { it.id } }
                .filter { it.state == ActivityInstState.COMPLETED }
        val tasksByActivity =
            ctx.aggregate.tasks.values
                .groupBy { it.activityInstId }
        val tasksByMultiInstance =
            ctx.aggregate.tasks.values
                .groupBy { it.miInstId }
        val decisions =
            lastByNode.mapNotNull { activation ->
                val approval = ctx.ir.node(activation.activityId)?.approval
                if (activation.miRole != MiRole.PARENT || approval == null) {
                    tasksByActivity[activation.id].orEmpty().lastOrNull { it.vote != null }?.let { Decision(it.vote == Vote.APPROVE, it) }
                } else {
                    val approved =
                        when (approval.policy) {
                            ApprovalPolicyIr.ALL -> activation.miReject == 0
                            ApprovalPolicyIr.ANY -> activation.miCompleted > 0
                            ApprovalPolicyIr.M_OF_N -> activation.miCompleted >= requireNotNull(approval.m)
                        }
                    val decidingVote = if (approved) Vote.APPROVE else Vote.REJECT
                    val task = tasksByMultiInstance[activation.id].orEmpty().filter { it.vote == decidingVote }.maxByOrNull { it.id }
                    Decision(approved, task)
                }
            }
        val rejection = decisions.lastOrNull { !it.approved }
        val decisiveTask = (rejection ?: decisions.maxByOrNull { it.task?.id ?: 0L })?.task
        return buildJsonObject {
            put("approvalConclusion", if (rejection == null) "APPROVED" else "REJECTED")
            (decisiveTask?.assignee ?: decisiveTask?.candidateUsers?.firstOrNull())?.let { put("decidedBy", it) }
            if (rejection != null) decisiveTask?.comment?.let { put("decisionComment", it) }
        }
    }

    private data class Decision(
        val approved: Boolean,
        val task: TaskRow?,
    )
}
