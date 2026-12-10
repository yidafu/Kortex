package dev.yidafu.kortex.flow.compiler

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

/** 邻接图双向可达（V1 孤立 / 死环检查的遍历基座；含悬空引用过滤分支） */
class ScopeGraphTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun flow(
            id: String,
            source: String?,
            target: String?,
        ): ParsedFlow = ParsedFlow(id = id, sourceRef = source, targetRef = target)

        test("前向可达含菱形重访") {
            val graph =
                ScopeGraph(
                    listOf(
                        flow("e1", "s", "a"),
                        flow("e2", "s", "b"),
                        flow("e3", "a", "join"),
                        flow("e4", "b", "join"),
                        flow("e5", "join", "t"),
                    ),
                )
            graph.reachableForward(setOf("s")) shouldBe setOf("s", "a", "b", "join", "t")
        }

        test("反向可达与环回退") {
            val graph =
                ScopeGraph(
                    listOf(
                        flow("e1", "s", "a"),
                        flow("e2", "a", "b"),
                        flow("e3", "b", "a"),
                        flow("e4", "b", "t"),
                    ),
                )
            graph.reachableBackward(setOf("t")) shouldBe setOf("t", "b", "a", "s")
        }

        test("悬空引用流不进邻接") {
            val graph =
                ScopeGraph(
                    listOf(
                        flow("e1", "s", "t"),
                        flow("e2", null, "t"),
                        flow("e3", "s", null),
                    ),
                )
            graph.reachableForward(setOf("s")) shouldBe setOf("s", "t")
            graph.outgoingCount("s") shouldBe 1
            graph.incomingCount("t") shouldBe 1
            graph.outgoingCount("t") shouldBe 0
            graph.incomingCount("s") shouldBe 0
        }

        test("空种子与无出边节点") {
            val graph = ScopeGraph(listOf(flow("e1", "s", "t")))
            graph.reachableForward(emptySet()).shouldBeEmpty()
            graph.reachableBackward(emptySet()).shouldBeEmpty()
            graph.outgoingOf("t").shouldBeEmpty()
        }
    })
