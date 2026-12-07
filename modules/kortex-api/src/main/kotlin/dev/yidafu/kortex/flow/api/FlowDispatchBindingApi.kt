package dev.yidafu.kortex.flow.api

/**
 * 节点分派绑定 ref（release dispatch_refs 单条投影）：编译期 (ruleKey, ruleVersion) 精确对 +
 * 发布期作者声明面（条目级多人策略 / 兜底链——运行期按声明执行，不再走缺省推断）。
 */
data class NodeRuleRef(
    val ruleKey: String,
    val ruleVersion: Int,
    val multiPersonStrategy: String? = null,
    val fallbackChain: List<String> = emptyList(),
)

/**
 * 节点分派绑定查询（flow 持有方实现——`kx_flow_form_release.dispatch_refs` 运行期消费单点，
 * 候选直取接线 S1；分派域不依赖 flow 仓，域间零编译依赖经本端口）。
 *
 * [releaseId] = 实例钉版（kx_flow_execution.release_id，R15 §9.2 发起时钉定）；null = 存量
 * 实例（R15-6 之前）显式回落 [formKey]×[defKey] 组合最新台账行（复用发起入口同款解析——
 * 不静默当成最新，DEGRADED_NO_RELEASE_PIN 注记由调用方携带）；两者皆不可得 = null。
 */
interface FlowDispatchBindingPort {
    fun ref(
        defKey: String,
        releaseId: String?,
        formKey: String?,
        nodeKey: String,
    ): NodeRuleRef?
}
