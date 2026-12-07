package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonPrimitive

class ApprovalConclusionTest {
    @Test
    fun `或签首拒保持等待直到首过或全拒`() {
        for (secondVote in Vote.entries) {
            val harness = Harness(miIr(approvalAny()), assignment = FakeAssignment(default = listOf("u1", "u2")))
            harness.start()
            val tasks = harness.store.tasksOf("BK-1").sortedBy { it.id }
            val first =
                harness.dispatcher.dispatch(
                    FlowCommand.TaskComplete(tasks[0].id, Vote.REJECT, "first", "u1"),
                )
            assertEquals("DOCKED", first.summary["outcome"])
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[1].id, secondVote, "second", "u2"))
            assertConclusion(harness, if (secondVote == Vote.APPROVE) "APPROVED" else "REJECTED")
        }
    }

    @Test
    fun `三取二有历史拒票但通过结论仍为通过`() {
        val harness = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2", "u3")))
        harness.start()
        val tasks = harness.store.tasksOf("BK-1").sortedBy { it.id }
        tasks.zip(listOf(Vote.REJECT, Vote.APPROVE, Vote.APPROVE)).forEachIndexed { index, (task, vote) ->
            harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, vote, "opinion", "u${index + 1}"))
        }
        assertConclusion(harness, "APPROVED")
    }

    @Test
    fun `会签驳回结论携带否决人与意见`() {
        val harness = Harness(miIr(approvalM(2)), assignment = FakeAssignment(default = listOf("u1", "u2", "u3")))
        harness.start()
        val tasks = harness.store.tasksOf("BK-1").sortedBy { it.id }
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[0].id, Vote.REJECT, "no way", "u1"))
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[1].id, Vote.REJECT, "me too", "u2"))
        val payload = completedPayload(harness)
        assertEquals(JsonPrimitive("REJECTED"), payload["approvalConclusion"])
        assertEquals(JsonPrimitive("u2"), payload["decidedBy"])
        assertEquals(JsonPrimitive("me too"), payload["decisionComment"])
    }

    @Test
    fun `会签全票通过不携带决策意见`() {
        val harness = Harness(miIr(approvalAll()), assignment = FakeAssignment(default = listOf("u1", "u2")))
        harness.start()
        val tasks = harness.store.tasksOf("BK-1").sortedBy { it.id }
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[0].id, Vote.APPROVE, "a", "u1"))
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(tasks[1].id, Vote.APPROVE, "b", "u2"))
        val payload = completedPayload(harness)
        assertEquals(JsonPrimitive("APPROVED"), payload["approvalConclusion"])
        assertEquals(JsonPrimitive("u2"), payload["decidedBy"])
        assertNull(payload["decisionComment"])
    }

    @Test
    fun `普通任务按最后决策产出通过结论`() {
        val harness = Harness(linearIr())
        harness.start()
        val task = harness.store.tasksOf("BK-1").single()
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
        val payload = completedPayload(harness)
        assertEquals(JsonPrimitive("APPROVED"), payload["approvalConclusion"])
        assertEquals(JsonPrimitive("alice"), payload["decidedBy"])
        assertNull(payload["decisionComment"])
    }

    @Test
    fun `普通任务驳回结论携带意见`() {
        val harness = Harness(linearIr())
        harness.start()
        val task = harness.store.tasksOf("BK-1").single()
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.REJECT, "nope", "alice"))
        val payload = completedPayload(harness)
        assertEquals(JsonPrimitive("REJECTED"), payload["approvalConclusion"])
        assertEquals(JsonPrimitive("nope"), payload["decisionComment"])
    }

    @Test
    fun `无决策任务的正常结束仍给出通过结论`() {
        val harness =
            Harness(
                irOf(
                    nodes = listOf(nodeOf("start", NodeType.START), nodeOf("end", NodeType.END)),
                    edges = listOf(edgeOf("e1", "start", "end")),
                ),
            )
        harness.start()
        val payload = completedPayload(harness)
        assertEquals(JsonPrimitive("APPROVED"), payload["approvalConclusion"])
        assertNull(payload["decidedBy"])
    }

    @Test
    fun `正常结束只带瞬态节点的活动不携带决策人`() {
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
        assertEquals(JsonPrimitive("APPROVED"), payload["approvalConclusion"])
        assertNull(payload["decidedBy"])
    }

    private fun completedPayload(harness: Harness): kotlinx.serialization.json.JsonObject =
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
        assertEquals(JsonPrimitive(expected), event.payload?.get("approvalConclusion"))
    }
}
