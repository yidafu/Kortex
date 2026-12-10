package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class ApprovalConclusionTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("或签首拒保持等待直到首过或全拒") {
            for (secondVote in Vote.entries) {
                val harness = Harness(miIr(approvalAny()), assignment = FakeAssignment(default = listOf("u1", "u2")))
                harness.start()
                val tasks = harness.store.tasksOf("BK-1").sortedBy { it.id }
                val first =
                    harness.dispatcher.dispatch(
                        FlowCommand.TaskComplete(tasks[0].id, Vote.REJECT, "first", "u1"),
                    )
                first.summary["outcome"] shouldBe "DOCKED"
                harness.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[1].id, secondVote, "second", "u2"))
                assertConclusion(harness, if (secondVote == Vote.APPROVE) "APPROVED" else "REJECTED")
            }
        }

        test("三取二有历史拒票但通过结论仍为通过") {
            val harness = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2", "u3")))
            harness.start()
            val tasks = harness.store.tasksOf("BK-1").sortedBy { it.id }
            tasks.zip(listOf(Vote.REJECT, Vote.APPROVE, Vote.APPROVE)).forEachIndexed { index, (task, vote) ->
                harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, vote, "opinion", "u${index + 1}"))
            }
            assertConclusion(harness, "APPROVED")
        }

        test("会签驳回结论携带否决人与意见") {
            val harness = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2", "u3")))
            harness.start()
            val tasks = harness.store.tasksOf("BK-1").sortedBy { it.id }
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[0].id, Vote.REJECT, "no way", "u1"))
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[1].id, Vote.REJECT, "me too", "u2"))
            val payload = completedPayload(harness)
            payload["approvalConclusion"] shouldBe JsonPrimitive("REJECTED")
            payload["decidedBy"] shouldBe JsonPrimitive("u2")
            payload["decisionComment"] shouldBe JsonPrimitive("me too")
        }

        test("会签全票通过不携带决策意见") {
            val harness = Harness(miIr(approvalAll()), assignment = FakeAssignment(default = listOf("u1", "u2")))
            harness.start()
            val tasks = harness.store.tasksOf("BK-1").sortedBy { it.id }
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[0].id, Vote.APPROVE, "a", "u1"))
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[1].id, Vote.APPROVE, "b", "u2"))
            val payload = completedPayload(harness)
            payload["approvalConclusion"] shouldBe JsonPrimitive("APPROVED")
            payload["decidedBy"] shouldBe JsonPrimitive("u2")
            payload["decisionComment"].shouldBeNull()
        }

        test("普通任务按最后决策产出通过结论") {
            val harness = Harness(linearIr())
            harness.start()
            val task = harness.store.tasksOf("BK-1").single()
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
            val payload = completedPayload(harness)
            payload["approvalConclusion"] shouldBe JsonPrimitive("APPROVED")
            payload["decidedBy"] shouldBe JsonPrimitive("alice")
            payload["decisionComment"].shouldBeNull()
        }

        test("普通任务驳回结论携带意见") {
            val harness = Harness(linearIr())
            harness.start()
            val task = harness.store.tasksOf("BK-1").single()
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.REJECT, "nope", "alice"))
            val payload = completedPayload(harness)
            payload["approvalConclusion"] shouldBe JsonPrimitive("REJECTED")
            payload["decisionComment"] shouldBe JsonPrimitive("nope")
        }

        test("无决策任务的正常结束仍给出通过结论") {
            val harness =
                Harness(
                    irOf(
                        nodes = listOf(nodeOf("start", NodeType.START), nodeOf("end", NodeType.END)),
                        edges = listOf(edgeOf("e1", "start", "end")),
                    ),
                )
            harness.start()
            val payload = completedPayload(harness)
            payload["approvalConclusion"] shouldBe JsonPrimitive("APPROVED")
            payload["decidedBy"].shouldBeNull()
        }

        test("正常结束只带瞬态节点的活动不携带决策人") {
            val harness =
                Harness(
                    irOf(
                        nodes =
                            listOf(
                                nodeOf("start", NodeType.START),
                                nodeOf("svc", NodeType.SERVICE_TASK) {
                                    copy(serviceTask = ServiceTaskIr(spiTypeKey = "noop"))
                                },
                                nodeOf("end", NodeType.END),
                            ),
                        edges = listOf(edgeOf("e1", "start", "svc"), edgeOf("e2", "svc", "end")),
                    ),
                )
            harness.start()
            val payload = completedPayload(harness)
            payload["approvalConclusion"] shouldBe JsonPrimitive("APPROVED")
            payload["decidedBy"].shouldBeNull()
        }
    })

private fun completedPayload(harness: Harness): JsonObject =
    requireNotNull(
        harness.publisher.events
            .single { it.eventType == FlowEventTypes.INSTANCE_COMPLETED }
            .payload,
    )

private fun assertConclusion(
    harness: Harness,
    expected: String,
) {
    val event = harness.publisher.events.single { it.eventType == FlowEventTypes.INSTANCE_COMPLETED }
    event.payload?.get("approvalConclusion") shouldBe JsonPrimitive(expected)
}
