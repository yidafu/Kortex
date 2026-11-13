package dev.yidafu.kortex.message.outbox.core

import dev.yidafu.kortex.message.outbox.domain.table.OutboxEventRow
import org.springframework.stereotype.Component

/*
 * outbox 域内端口缝（N1 骨架两件——消息通知域核心设计 §2.5.7 / §2.5.1 两段分离的 N1 期最小面）。
 */

/**
 * 匹配决策缝（§2.5.1 两段分离——决策段可整体替换、落库外壳恒平台承载）：matchOne 认领后经本缝
 * 取路由决策（范围过滤 → 条件 → 接收人 → 模板 → 渲染）。N1 期无 kx_msg_rule 表——空规则集骨架
 * （活跃规则集空 → MATCHED + note NO_RULE，零消息行）；N2 随 rule/ 子域供给真实现
 * （RouteKernel 契约点 D13——RuleMatcher 决策内核接管，本缝语义升档为 route(event) → outcome）。
 * 决策抛异常 = 事件 FAILED + 退避补偿（匹配器异常注入面——IT FAILED 路径经 throwing 实现注入）。
 */
interface OutboxRouter {
    fun route(event: OutboxEventRow): OutboxRouteOutcome
}

/** 路由决策结果（N1 最小面 = 诊断 note；N2 扩展 routedMessages 草稿集——§2.5.1 MessageRoutingOutcome 降位形） */
data class OutboxRouteOutcome(
    val notes: List<String> = emptyList(),
)

/** N1 空规则集缺省实现（N2 随 kx_msg_rule 落码替换——本 bean 即消失，勿在外部依赖） */
@Component
class EmptyRuleSetRouter : OutboxRouter {
    override fun route(event: OutboxEventRow): OutboxRouteOutcome = OutboxRouteOutcome()
}

/** 扫描唤醒缝（入箱 afterCommit 即唤醒——信号丢失无损失，周期 tick 为延迟地板，§2.5-①）；实现 = infra 调度器 */
fun interface OutboxScanWaker {
    fun wakeUp()
}
