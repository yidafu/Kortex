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
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

class ParallelScopeIdentityTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("根作用域并行结束后原执行承接下游任务且只完成一次") {
            val parallel = forkJoinIr()
            val ir =
                parallel.copy(
                    nodes = parallel.nodes + nodeOf("after", NodeType.USER_TASK),
                    edges = parallel.edges.dropLast(1) + listOf(edgeOf("e6", "join", "after"), edgeOf("e7", "after", "end")),
                )
            assertBothOrders(ir, "a")
        }

        test("嵌入子流程并行结束后原作用域锚回到外层待办") {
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

        test("同一节点上的非同组抵达不能终结独立分支") {
            val ir = forkJoinIr()
            val harness = Harness(ir)
            val aggregate = ExecutionAggregate(null, TestRowIds())
            val root = aggregate.newRootExecution("BK-1", Harness.ACTOR, "fork", TEST_NOW)
            val parent = aggregate.newChildExecution(root, ScopeType.PROCESS, "a", TEST_NOW)
            val first = aggregate.newChildExecution(parent, ScopeType.PROCESS, "join", TEST_NOW)
            val second = aggregate.newChildExecution(root, ScopeType.PROCESS, "join", TEST_NOW)
            aggregate.joinAnchor(listOf(first), expected = 2).shouldBeNull()
            val ctx = CommandContext(FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null), ir, 1, aggregate, harness.deps)
            AdvanceEngine.advance(ctx, first)
            val error = shouldThrow<KortexException> { AdvanceEngine.advance(ctx, second) }
            error.errorCode.code shouldBe FlowErrorCodes.KERNEL_DEFENSIVE.code
            (aggregate.executions.values.none { it.isTerminal }).shouldBeTrue()
        }
    })

private fun assertBothOrders(
    ir: ProcessIr,
    rootParkedAt: String,
) {
    for ((first, last) in listOf("a" to "b", "b" to "a")) {
        val harness = Harness(ir)
        harness.start("BK-1")
        val initial = harness.store.loadInstance("BK-1").shouldNotBeNull()
        val rootId = initial.root().id
        val forkAnchor = initial.executions.single { it.activityId == "a" }
        initial.root().activityId shouldBe rootParkedAt

        complete(harness, first)
        harness.store.root("BK-1").state shouldBe ExecutionState.RUNNING
        (harness.store.tasksOf("BK-1").none { it.nodeKey == "after" }).shouldBeTrue()

        complete(harness, last)
        val joined = harness.store.loadInstance("BK-1").shouldNotBeNull()
        joined.root().id shouldBe rootId
        joined.root().state shouldBe ExecutionState.RUNNING
        joined.root().activityId shouldBe "after"
        (joined.executions.filterNot { it.isTerminal }.map { it.id }) shouldBe listOf(rootId)
        if (forkAnchor.id != rootId) {
            (joined.executions.single { it.id == forkAnchor.id }.state) shouldBe ExecutionState.COMPLETED
        }

        complete(harness, "after")
        harness.store.root("BK-1").state shouldBe ExecutionState.COMPLETED
        (harness.publisher.types().count { it == FlowEventTypes.INSTANCE_COMPLETED }) shouldBe 1
    }
}

private fun complete(
    harness: Harness,
    nodeKey: String,
) {
    val task = harness.store.tasksOf("BK-1").single { it.nodeKey == nodeKey && !it.state.isFinal }
    harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, Harness.ACTOR))
}
