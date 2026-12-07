package dev.yidafu.kortex.flow.core.definition

import dev.yidafu.kortex.flow.api.FlowDispatchBindingPort
import dev.yidafu.kortex.flow.api.NodeRuleRef
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/*
 * 节点分派绑定查询实现（S1 候选直取接线——dispatch_refs 运行期消费单点，三域交互 G1 缺口收口）：
 * releaseId 直查（实例钉版臂，R15 §9.2）∥ (formKey × defKey) 组合最新台账行回落（存量实例——
 * 复用发起入口同款解析，不静默）。发布台账 INSERT-only 不可变 → 按 release_id 进程内缓存
 * （refs 解析一次）。只读消费——无写面；注册于 FlowWiring（域核心类零 Spring 注解口径）。
 */
class FlowDispatchBindingService(
    private val releaseRepository: FlowFormReleaseRepository,
    /** refs 缓存条目上限（默认 256；超限整体清空后重建——台账可回源，非正确性依赖） */
    private val maxEntries: Int = CACHE_MAX_ENTRIES,
) : FlowDispatchBindingPort {
    /** refs 缓存（行不可变；key = release_id，值 = nodeKey → ref） */
    private val cache = ConcurrentHashMap<String, Map<String, NodeRuleRef>>()

    override fun ref(
        defKey: String,
        releaseId: String?,
        formKey: String?,
        nodeKey: String,
    ): NodeRuleRef? {
        // 钉版臂命中失败绝不回落最新（钉版语义 = 精确快照；回落会静默改在途行为）
        val row =
            if (releaseId != null) {
                releaseRepository.findByReleaseId(releaseId)
            } else {
                formKey?.let { releaseRepository.findLatestByFormAndProcess(it, defKey) }
            } ?: return null
        val refs = cache.getOrPut(bounded(row.releaseId)) { parseRefs(row.dispatchRefs) }
        return refs[nodeKey]
    }

    override fun workOrderReleaseId(
        formKey: String,
        processDefKey: String,
        formVersion: Int,
    ): String? = releaseRepository.findWorkOrderReleaseId(formKey, processDefKey, formVersion)

    override fun workOrderRef(releaseId: String): NodeRuleRef? = releaseRepository.findWorkOrderRef(releaseId)

    /** 缓存键（台账 INSERT-only 不可变——超限整体清空后重建，避免无界增长） */
    private fun bounded(releaseId: String): String {
        if (cache.size >= maxEntries) cache.clear()
        return releaseId
    }

    /** dispatch_refs jsonb 解析（§7.3 CompiledRuleRef 投影数组——逐条目兜：单条脏数据只废该条不废整面） */
    private fun parseRefs(json: JsonElement): Map<String, NodeRuleRef> =
        runCatching {
            json.jsonArray
                .mapNotNull { entry ->
                    // 逐条目兜（as? 真分支：值非标量/键缺位/非对象/版本非整数只废该条——不炸整张分派绑定面）
                    runCatching {
                        val obj = entry.jsonObject
                        val nodeKey = (obj["nodeKey"] as? JsonPrimitive)?.content ?: return@runCatching null
                        val ruleKey = (obj["ruleKey"] as? JsonPrimitive)?.content ?: return@runCatching null
                        val ruleVersion =
                            (obj["ruleVersion"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return@runCatching null
                        nodeKey to
                            NodeRuleRef(
                                ruleKey = ruleKey,
                                ruleVersion = ruleVersion,
                                multiPersonStrategy = (obj["multiPersonStrategy"] as? JsonPrimitive)?.content,
                                fallbackChain = chainOf(obj["fallbackChain"]),
                            )
                    }.getOrNull()
                }.toMap()
        }.getOrElse {
            emptyMap() // 顶层数组形态损坏 = 该 release 无可解析绑定（候选直取回落空集锚点面）
        }

    /** 兜底链声明解析（异形条目整链丢弃——宁走内置固定序，不半截执行作者声明） */
    private fun chainOf(element: JsonElement?): List<String> =
        when (element) {
            is JsonArray ->
                element
                    .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                    .takeIf { it.size == element.size }
                    .orEmpty()
            else -> emptyList()
        }

    private companion object {
        /** refs 缓存条目上限（发布台账行数上限量级——超限清空重建，读面可回源） */
        const val CACHE_MAX_ENTRIES = 256
    }
}
