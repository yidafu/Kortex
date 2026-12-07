package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.engine.AdvanceEngine
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ParallelScopeIdentityTest {
    @Test
    fun `根作用域并行结束后原执行承接下游任务且只完成一次`() {
        val parallel = forkJoinIr()
        val ir =
            parallel.copy(
                nodes = parallel.nodes + nodeOf("after", NodeType.USER_TASK),
                edges = parallel.edges.dropLast(1) + listOf(edgeOf("e6", "join", "after"), edgeOf("e7", "after", "end")),
            )
        assertBothOrders(ir, "a")
    }

    @Test
    fun `嵌入子流程并行结束后原作用域锚回到外层待办`() {
        val scope = subprocessIr()
        val parallel = forkJoinIr()
        val innerNodes = parallel.nodes.filterNot { it.key in setOf("start", "end") }.map { it.copy(parentKey = "sp") }
        val ir =
            scope.copy(
                nodes = scope.nodes + innerNodes + nodeOf("after", NodeType.USER_TASK),
                edges =
                    listOf(
                        edgeOf("e1", "start", "sp"),
                        edgeOf("e2", "sp", "after"),
                        edgeOf("e3", "after", "end"),
                        edgeOf("se1", "spStart", "fork"),
                        edgeOf("se6", "join", "spEnd"),
                    ) + parallel.edges.subList(1, 5).map { it.copy(key = "s${it.key}") },
            )
        assertBothOrders(ir, "sp")
    }

    @Test
    fun `同一节点上的非同组抵达不能终结独立分支`() {
        val ir = forkJoinIr()
        val harness = Harness(ir)
        val aggregate = ExecutionAggregate(null, TestRowIds())
        val root = aggregate.newRootExecution("BK-1", Harness.ACTOR, "fork", TEST_NOW)
        val parent = aggregate.newChildExecution(root, ScopeType.PROCESS, "a", TEST_NOW)
        val first = aggregate.newChildExecution(parent, ScopeType.PROCESS, "join", TEST_NOW)
        val second = aggregate.newChildExecution(root, ScopeType.PROCESS, "join", TEST_NOW)
        assertNull(aggregate.joinAnchor(listOf(first), expected = 2))
        val ctx = CommandContext(FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null), ir, 1, aggregate, harness.deps)
        AdvanceEngine.advance(ctx, first)
        val error = assertFailsWith<KortexException> { AdvanceEngine.advance(ctx, second) }
        assertEquals(FlowErrorCodes.KERNEL_DEFENSIVE.code, error.errorCode.code)
        assertTrue(aggregate.executions.values.none { it.isTerminal })
    }

    private fun assertBothOrders(
        ir: ProcessIr,
        rootParkedAt: String,
    ) {
        for ((first, last) in listOf("a" to "b", "b" to "a")) {
            val harness = Harness(ir)
            harness.start("BK-1")
            val initial = assertNotNull(harness.store.loadInstance("BK-1"))
            val rootId = initial.root().id
            val forkAnchor = initial.executions.single { it.activityId == "a" }
            assertEquals(rootParkedAt, initial.root().activityId)

            complete(harness, first)
            assertEquals(ExecutionState.RUNNING, harness.store.root("BK-1").state)
            assertTrue(harness.store.tasksOf("BK-1").none { it.nodeKey == "after" })

            complete(harness, last)
            val joined = assertNotNull(harness.store.loadInstance("BK-1"))
            assertEquals(rootId, joined.root().id)
            assertEquals(ExecutionState.RUNNING, joined.root().state)
            assertEquals("after", joined.root().activityId)
            assertEquals(listOf(rootId), joined.executions.filterNot { it.isTerminal }.map { it.id })
            if (forkAnchor.id != rootId) {
                assertEquals(ExecutionState.COMPLETED, joined.executions.single { it.id == forkAnchor.id }.state)
            }

            complete(harness, "after")
            assertEquals(ExecutionState.COMPLETED, harness.store.root("BK-1").state)
            assertEquals(1, harness.publisher.types().count { it == FlowEventTypes.INSTANCE_COMPLETED })
        }
    }

    private fun complete(
        harness: Harness,
        nodeKey: String,
    ) {
        val task = harness.store.tasksOf("BK-1").single { it.nodeKey == nodeKey && !it.state.isFinal }
        harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, Harness.ACTOR))
    }
}
