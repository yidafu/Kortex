package dev.yidafu.kortex.dispatch.api

/*
 * 节点分派编译端口（R15-3——流程表单设计核心设计 §7.3/§8.2/§14.1：发布期把每个用户任务节点的
 * kortex:dispatch DSL 编译为分派规则版本；rule_key = "ff:" + sha256(formKey:nodeKey).take(32) 约定；
 * 多人策略/兜底链不进 rule 表——经 [CompiledRuleRef] 携带进 release manifest dispatchRefs）。
 * 实现落 kortex-dispatch（规则资产仓 + 沙箱面），消费方 = 流程域联合发布（R15-4 接线）经 app 装配桥；
 * 域间零编译依赖经本包（模块解耦裁定——flow→dispatch 方向亦须走 kortex-api 接口）。
 */

/** 节点分派编译入参（kortex:dispatch DSL 原文随 [specJson] 贯穿——解析与校验单源 [NodeDispatchDsl]） */
data class NodeDispatchSpec(
    val nodeKey: String,
    val nodeName: String?,
    /** kortex:dispatch DSL JSON 原文（流程草稿扩展元素载体） */
    val specJson: String,
)

/** 节点分派编译产物（release dispatchRefs 成员——§7.3；multiPersonStrategy/fallbackChain = DSL 原词表值） */
data class CompiledRuleRef(
    val nodeKey: String,
    val ruleKey: String,
    val ruleVersion: Int,
    val multiPersonStrategy: String?,
    val fallbackChain: List<String>,
)

/**
 * 节点分派规则编译端口（R15 §8.2 事务语义——MANDATORY 同事务：联合发布单事务内直调，实现零自开
 * 事务零自提交；任一 spec 校验失败即抛异常全回滚〔编译失败不落任何行——无半套版本无孤儿 rule 版本〕）。
 * 版本推进：spec 摘要与该 rule_key 当前最新版本比对——同 = 复用当前版本号（同版本重发幂等），
 * 异 = max+1 新版本行（kx_dispatch_rule 一行一版本，D14/D47）。
 */
interface DispatchRuleCompilePort {
    fun compileForRelease(
        formKey: String,
        nodeSpecs: List<NodeDispatchSpec>,
    ): List<CompiledRuleRef>

    /** 工单规则独立于流程任务命名空间；禁用配置仍校验，但不写规则版本。 */
    fun compileWorkOrderForRelease(
        formKey: String,
        spec: DispatchDslSpec,
    ): CompiledRuleRef?
}

/**
 * 分派器类型注册查询端口（R15 §7.4 #19 校验臂②——「分派器类型未注册/停用」判定源）：
 * 返回 = 注册且启用中的 typeKey 归一形集合（小写连字符）；消费方 = kortex-design Check19 经 app 装配桥。
 * 实现落 kortex-dispatch（DispatchRegistrar 适配），dispatch 模块缺位场景由消费方
 * @Autowired(required=false) 空防降级跳过该臂（诚实降级注记——Check19 头注）。
 */
interface DispatcherTypeRegistryPort {
    fun registered(): Set<String>
}
