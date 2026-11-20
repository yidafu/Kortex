package dev.yidafu.kortex.message.rule.core

/*
 * 路由决策契约点（Tier-2 message.routing，D13——消息通知域核心设计 §2.5.1 两段分离 / §2.5.9
 * RouteKernel 契约落码形）：route(event) 纯决策零落库零计数（范围过滤 → 条件 → 接收人 → 模板 →
 * 渲染）；接口域内公开（分派域 §6-8 同口径——替换实现经装配层注入），落库外壳恒平台承载
 * （outbox/core/OutboxMatcher：幂等键 / 合并窗口 / 事件状态机）。
 *
 * 异常语义分层（§2.5.1/§2.5.7）：
 * - 逐规则 runCatching 异常隔离（决策段内部——单规则异常跳过该规则 + WARN，不塌整事件）；
 * - 决策段自身异常（缓存装载等）原样上抛——outbox 壳捕获转事件 FAILED + 退避补偿（§2.5.1）。
 */
interface RouteKernel {
    fun route(event: MessageRoutingEvent): MessageRoutingOutcome
}
