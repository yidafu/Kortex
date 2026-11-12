package dev.yidafu.kortex.flow.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 邻接图双向可达（V1 孤立 / 死环检查的遍历基座；含悬空引用过滤分支） */
class ScopeGraphTest {
    private fun flow(
        id: String,
        source: String?,
        target: String?,
    ): ParsedFlow = ParsedFlow(id = id, sourceRef = source, targetRef = target)

    @Test
    fun `前向可达含菱形重访`() {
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
        assertEquals(setOf("s", "a", "b", "join", "t"), graph.reachableForward(setOf("s")))
    }

    @Test
    fun `反向可达与环回退`() {
        val graph =
            ScopeGraph(
                listOf(
                    flow("e1", "s", "a"),
                    flow("e2", "a", "b"),
                    flow("e3", "b", "a"),
                    flow("e4", "b", "t"),
                ),
            )
        assertEquals(setOf("t", "b", "a", "s"), graph.reachableBackward(setOf("t")))
    }

    @Test
    fun `悬空引用流不进邻接`() {
        val graph =
            ScopeGraph(
                listOf(
                    flow("e1", "s", "t"),
                    flow("e2", null, "t"),
                    flow("e3", "s", null),
                ),
            )
        assertEquals(setOf("s", "t"), graph.reachableForward(setOf("s")))
        assertEquals(1, graph.outgoingCount("s"))
        assertEquals(1, graph.incomingCount("t"))
        assertEquals(0, graph.outgoingCount("t"))
        assertEquals(0, graph.incomingCount("s"))
    }

    @Test
    fun `空种子与无出边节点`() {
        val graph = ScopeGraph(listOf(flow("e1", "s", "t")))
        assertTrue(graph.reachableForward(emptySet()).isEmpty())
        assertTrue(graph.reachableBackward(emptySet()).isEmpty())
        assertTrue(graph.outgoingOf("t").isEmpty())
    }
}
