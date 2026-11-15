package dev.yidafu.kortex.assembly.dispatch

import dev.yidafu.kortex.dispatch.api.CompiledRuleRef
import dev.yidafu.kortex.dispatch.api.DispatchRuleCompilePort
import dev.yidafu.kortex.dispatch.api.DispatcherTypeRegistryPort
import dev.yidafu.kortex.dispatch.api.ExpressionEvaluator
import dev.yidafu.kortex.dispatch.api.NodeDispatchSpec
import dev.yidafu.kortex.dispatch.config.core.DispatchRuleCompilePortImpl
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatchRuleRepository
import dev.yidafu.kortex.dispatch.infra.DispatchRegistrar
import dev.yidafu.kortex.dispatch.infra.DispatcherTypeRegistryAdapter
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/*
 * R15-3 节点分派编译装配桥（app 组装层——域间零编译依赖经 kortex-api 契约接口，FlowWiring 桥形态）：
 * 消费方 = 流程域联合发布（R15-4：DispatchRuleCompilePort MANDATORY 单事务内直调——桥零事务注解
 * 原样透传调用方事务上下文）与 kortex-design Check19（DispatcherTypeRegistryPort 校验臂②）。
 * 域侧实现不挂 @Component、由本装配内联构造——桥为本端口类型唯一 bean，消费方
 * @Autowired(required=false) 单义解析（缺位降级语义由消费方空防承载）。
 */
@Configuration(proxyBeanMethods = false)
class DispatchCompileWiring {
    @Bean
    fun dispatchRuleCompileBridge(
        ruleRepository: DispatchRuleRepository,
        evaluator: ExpressionEvaluator,
    ): DispatchRuleCompilePort = DispatchRuleCompileBridge(DispatchRuleCompilePortImpl(ruleRepository, evaluator))

    @Bean
    fun dispatcherTypeRegistryBridge(registrar: DispatchRegistrar): DispatcherTypeRegistryPort =
        DispatcherTypeRegistryBridge(DispatcherTypeRegistryAdapter(registrar))
}

/** 节点分派编译桥（委托 dispatch 域实现——MANDATORY 事务语义透传，实现零自开事务零自提交） */
class DispatchRuleCompileBridge(
    private val impl: DispatchRuleCompilePortImpl,
) : DispatchRuleCompilePort {
    override fun compileForRelease(
        formKey: String,
        nodeSpecs: List<NodeDispatchSpec>,
    ): List<CompiledRuleRef> = impl.compileForRelease(formKey, nodeSpecs)
}

/** 分派器类型注册查询桥（委托 registrar 适配——注册且启用中 typeKey 归一形集合） */
class DispatcherTypeRegistryBridge(
    private val adapter: DispatcherTypeRegistryAdapter,
) : DispatcherTypeRegistryPort {
    override fun registered(): Set<String> = adapter.registered()
}
