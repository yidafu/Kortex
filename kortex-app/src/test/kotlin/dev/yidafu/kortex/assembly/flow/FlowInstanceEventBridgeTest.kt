package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.flow.api.ApprovalDecisionPort
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceSnapshot
import dev.yidafu.kortex.flow.core.kernel.engine.TaskRow
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlinx.datetime.Instant
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 审批桥终态语义回归（P0：终止 ≠ 通过）：
 * - INSTANCE_TERMINATED（AUTO_REJECT / FORCE_TERMINATE / REJECT·TERMINATE / terminate end）
 *   一律映射驳回，无 REJECT 票时携带终止原因——原实现与 COMPLETED 同臂、只查 REJECT 票，
 *   无票终止会回落 onApproved 变相放行工单；
 * - INSTANCE_COMPLETED 仍按票型分流（无 REJECT = 通过）。
 */
class FlowInstanceEventBridgeTest : FunSpec() {
    private val decided = mutableListOf<String>()

    init {
        isolationMode = IsolationMode.InstancePerTest

        test("无驳回票的终止必须判驳回而非通过") {
            bridge(listOf(Vote.APPROVE)).publish(event(FlowEventTypes.INSTANCE_TERMINATED, "AUTO_REJECT"))
            decided.size shouldBe 1
            decided.single().shouldStartWith("REJECTED:bk-1:approver:")
            decided.single().shouldContain("AUTO_REJECT")
        }

        test("有驳回票的终止沿用票面意见") {
            bridge(listOf(Vote.REJECT)).publish(event(FlowEventTypes.INSTANCE_TERMINATED, "REJECT_TERMINATE"))
            decided.single() shouldBe "REJECTED:bk-1:approver:意见"
        }

        test("完成态以明确通过结论为准而不是历史拒票") {
            bridge(listOf(Vote.REJECT)).publish(event(FlowEventTypes.INSTANCE_COMPLETED, conclusion = "APPROVED"))
            decided.single() shouldBe "APPROVED:bk-1:approver"
        }

        test("完成态以明确驳回结论与意见判驳回") {
            bridge(listOf(Vote.APPROVE)).publish(event(FlowEventTypes.INSTANCE_COMPLETED, conclusion = "REJECTED"))
            decided.single() shouldBe "REJECTED:bk-1:approver:意见"
        }
    }

    private fun bridge(votes: List<Vote>): FlowInstanceEventBridge {
        val decisions =
            object : ApprovalDecisionPort {
                override fun onApproved(
                    approvalInstanceId: String,
                    businessKey: String,
                    actor: String,
                ) {
                    decided += "APPROVED:$approvalInstanceId:$actor"
                }

                override fun onRejected(
                    approvalInstanceId: String,
                    businessKey: String,
                    actor: String,
                    comment: String?,
                ) {
                    decided += "REJECTED:$approvalInstanceId:$actor:${comment.orEmpty()}"
                }

                override fun onWithdrawn(
                    approvalInstanceId: String,
                    businessKey: String,
                    actor: String,
                ) {
                    decided += "WITHDRAWN:$approvalInstanceId:$actor"
                }
            }
        val snapshot =
            InstanceSnapshot(
                ir = ProcessIr(irVersion = 1, processKey = "p", nodes = emptyList(), edges = emptyList()),
                defKey = "d",
                version = 1,
                executions = emptyList(),
                activityInsts = emptyList(),
                tasks =
                    votes.mapIndexed { index, vote ->
                        TaskRow(
                            id = index.toLong() + 1,
                            instanceId = "bk-1",
                            activityInstId = 1,
                            businessKey = "bk-1",
                            nodeKey = "approve",
                            nodeName = "审批",
                            assignee = "approver",
                            vote = vote,
                            comment = "意见",
                        )
                    },
                jobs = emptyList(),
            )
        val store =
            object : ExecutionStore {
                override fun loadInstance(businessKey: String): InstanceSnapshot? = snapshot

                override fun apply(change: AggregateChangeSet) = Unit

                override fun taskBusinessKey(taskId: Long): String? = "bk-1"

                override fun jobBusinessKey(jobId: Long): String? = "bk-1"

                override fun activityInstBusinessKey(activityInstId: Long): String? = "bk-1"
            }
        val outbox =
            object : OutboxPublisher {
                override fun publish(event: KEvent) = Unit
            }
        return FlowInstanceEventBridge(outbox, store, decisions, WorkOrderRepository())
    }

    private fun event(
        type: String,
        reason: String? = null,
        conclusion: String? = null,
    ): KEvent =
        KEvent(
            eventId = "e-1",
            eventType = type,
            occurredAt = Instant.parse("2026-12-07T00:00:00Z"),
            scope = KEventScope(businessKey = "bk-1"),
            payload =
                buildJsonObject {
                    reason?.let { put("reason", it) }
                    conclusion?.let {
                        put("approvalConclusion", it)
                        put("decidedBy", "approver")
                        put("decisionComment", "意见")
                    }
                },
        )
}
