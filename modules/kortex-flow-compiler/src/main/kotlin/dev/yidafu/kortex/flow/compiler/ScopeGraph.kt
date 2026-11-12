package dev.yidafu.kortex.flow.compiler

/**
 * 顺序流邻接图（V1 图合法性检查的遍历基座）：作用域过滤由调用方按节点成员集判定，
 * 本类只承载全局邻接与双向可达。
 *
 * 仅收两端引用俱全的流（悬空引用属 V1_REF_DANGLING 前置拦截——本类不做防御分支）。
 */
internal class ScopeGraph(
    flows: List<ParsedFlow>,
) {
    /** (source, target, flow) 三元——两端引用俱全才进邻接（悬空属 V1_REF_DANGLING 前置拦截） */
    private val valid: List<Triple<String, String, ParsedFlow>> = flows.mapNotNull(::link)

    private val outgoingIds: Map<String, List<String>> = valid.groupBy({ it.first }, { it.second })

    private val incomingIds: Map<String, List<String>> = valid.groupBy({ it.second }, { it.first })

    private val outgoingFlows: Map<String, List<ParsedFlow>> = valid.groupBy({ it.first }, { it.third })

    private fun link(flow: ParsedFlow): Triple<String, String, ParsedFlow>? {
        val source = flow.sourceRef ?: return null
        val target = flow.targetRef ?: return null
        return Triple(source, target, flow)
    }

    /** 出边全量（排他网关出线条件规则用——需读流 id / 条件） */
    fun outgoingOf(id: String): List<ParsedFlow> = outgoingFlows[id].orEmpty()

    fun outgoingCount(id: String): Int = outgoingIds[id].orEmpty().size

    fun incomingCount(id: String): Int = incomingIds[id].orEmpty().size

    /** 自种子前向 BFS 可达集（含种子自身；种子集不重——调用方以 Set 传入） */
    fun reachableForward(seeds: Set<String>): Set<String> {
        val seen = seeds.toMutableSet()
        val queue = ArrayDeque(seeds)
        while (queue.isNotEmpty()) {
            for (target in outgoingIds[queue.removeFirst()].orEmpty()) {
                if (seen.add(target)) queue += target
            }
        }
        return seen
    }

    /** 自种子反向 BFS 可达集（含种子自身——沿入边回溯，end 可达性判定用；种子空 = 空集） */
    fun reachableBackward(seeds: Set<String>): Set<String> {
        val seen = seeds.toMutableSet()
        val queue = ArrayDeque(seeds)
        while (queue.isNotEmpty()) {
            for (source in incomingIds[queue.removeFirst()].orEmpty()) {
                if (seen.add(source)) queue += source
            }
        }
        return seen
    }
}
