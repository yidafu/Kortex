package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeResolver
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeType
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** 行为域：作用域解析防御族：幽灵父回退、锚过滤。原文件名按「覆盖率补测第 N 轮」编号，无业务语义，已按被测面重命名。 */
class KernelScopeResolverDefensiveTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun ctxOf(
            h: Harness,
            aggregate: ExecutionAggregate,
        ): CommandContext = CommandContext(FlowCommand.Start("BK-1", "proc", Harness.ACTOR, null), h.ir, 1, aggregate, h.deps)

        fun assertDefensive(block: () -> Unit) {
            val e = shouldThrow<KortexException> { block() }
            e.errorCode.code shouldBe FlowErrorCodes.KERNEL_DEFENSIVE.code
        }

        fun spTaskIr(): ProcessIr =
            irOf(
                nodes =
                    listOf(
                        nodeOf("start", NodeType.START),
                        nodeOf("sp", NodeType.SUBPROCESS),
                        nodeOf("spStart", NodeType.START, parentKey = "sp"),
                        nodeOf("spTask", NodeType.USER_TASK, parentKey = "sp"),
                        nodeOf("spEnd", NodeType.END, parentKey = "sp"),
                        nodeOf("end", NodeType.END),
                    ),
                edges =
                    listOf(
                        edgeOf("e1", "start", "sp"),
                        edgeOf("se1", "spStart", "spTask"),
                        edgeOf("se2", "spTask", "spEnd"),
                        edgeOf("e2", "sp", "end"),
                    ),
            )

        test("scopeOf 游走至幽灵父节点回退根") {
            // 构造父键指向不存在节点（腐化 IR——防御面）：t1 的 parentKey = phantom
            val corrupt =
                irOf(
                    nodes =
                        listOf(
                            nodeOf("start", NodeType.START),
                            nodeOf("t1", NodeType.USER_TASK) { copy(parentKey = "phantom") },
                            nodeOf("end", NodeType.END),
                        ),
                    edges = listOf(edgeOf("e1", "start", "t1"), edgeOf("e2", "t1", "end")),
                )
            val h = Harness(corrupt)
            seedInstance(
                h.store,
                corrupt,
                "BK-1",
                executions = listOf(seedExecution(1001, "BK-1", "t1")),
            )
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
            val ctx = ctxOf(h, aggregate)
            // 游走：phantom 节点缺失 → node(phantom) null → parentKey = null → 回退根
            ScopeResolver.scopeOf(ctx, "t1").id shouldBe aggregate.root().id
            // 原 `assertTrue(executionsInSubtree(root.id).isNotEmpty())` 与 scopeOf 无关且由 seed 直接保证
            // （唯一 seed 执行即根，executionsInSubtree 恒含自身——ExecutionAggregate.kt:361-371）→ 删。
        }

        test("finishSubprocess 锚过滤——挂接执行不匹配的实例不入") {
            val h = Harness(spTaskIr())
            seedInstance(
                h.store,
                spTaskIr(),
                "BK-1",
                executions =
                    listOf(seedExecution(1001, "BK-1", "sp")).let { execs ->
                        val child = seedExecution(1002, "BK-1", "sp", parentExecutionId = 1001)
                        child.scope = ScopeType.SUBPROCESS
                        execs + listOf(child)
                    },
                insts = listOf(seedInst(2001, "BK-1", 1002, "sp")),
            )
            val aggregate = ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds())
            val ctx = ctxOf(h, aggregate)
            val scopeExec = aggregate.executions.values.single { it.scope == ScopeType.SUBPROCESS }
            // 锚过滤：inst 挂接在 1002，而 parentExec = 1001 → cond1 F 臂
            val orphan = scopeExec.copy(parentExecutionId = 7777)
            val e = shouldThrow<KortexException> { ScopeResolver.finishSubprocess(ctx, orphan) }
            e.errorCode.code shouldBe FlowErrorCodes.KERNEL_DEFENSIVE.code
            // 同状态重试一次正常防御面（scopeExec parent 1001 但 inst 挂 1002 → cond1 F → 锚缺失防御）
            assertDefensive { ScopeResolver.finishSubprocess(ctx, scopeExec) }
        }
    })
