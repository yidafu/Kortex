package dev.yidafu.kortex.message.rule.core

import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject

/*
 * 路由决策值对象（消息通知域核心设计 §2.5.1 RouteKernel 两段分离——决策段纯函数零落库零计数，
 * 落库外壳〔幂等键 / 合并窗口 / 事件状态机〕恒 outbox 承载；Tier-2 message.routing 契约点 D13
 * 的 K2 结构承接：决策可整体替换、外壳不随替换实现变化）。
 */

/**
 * 决策内核入参快照投影（§2.5.7 OutboxModels 行——outbox 壳映射 [OutboxEventRow] 而来，
 * rule 子域零 outbox 依赖：壳 → 内核单向）。
 */
data class MessageRoutingEvent(
    val eventId: String,
    val eventType: String,
    val occurredAt: OffsetDateTime,
    /** 操作人快照（username——INITIATOR 兜底取值源，RuleMatcherService.kt:675-689 锚） */
    val actorUsername: String?,
    val traceId: String?,
    /** 溯源主键（payload 键引用不冗余表单数据——FormDataPort 惰性装载随 P6.4 面） */
    val businessKey: String?,
    /** 规则 scope_form_key 匹配轴取值源 */
    val formKey: String?,
    /** 任务面批（task_id 非空 → 站内信 TODO 深链推导随任务面批启用） */
    val taskId: String?,
    /** 事件载荷（自由 JSON——扁平面投影取数源，§2.4.2） */
    val payload: JsonObject,
)

/** 已渲染消息草稿（匹配产物渲染意图——落库行 kx_outbox_message 随 N3 投递管道接续；N2 止于意图） */
data class RoutedMessage(
    val eventId: String,
    val businessKey: String?,
    val traceId: String?,
    val occurredAt: OffsetDateTime,
    val ruleKey: String,
    val ruleVersion: Int,
    /** 实际渲染模板（回退链命中后落回退模板键/版，非规则锁定键——§2.3.1 kx_outbox_message 注记） */
    val templateKey: String,
    val templateVersion: Int,
    val channelKey: String,
    val recipientId: String,
    /** 姓名快照（落库时点固化防主数据漂移；契约缺位降级 null） */
    val recipientName: String?,
    /** TO / CC（抄送独立幂等域——unique_id 含 recipient_type 语义位） */
    val recipientType: String,
    val title: String,
    val body: String,
    val sendMode: String,
    val mergeWindowSec: Int?,
)

/**
 * 路由决策结果（§2.5.1 MessageRoutingOutcome）：
 * - messages：已渲染消息草稿（template_key/version = 回退链命中实际值）
 * - notes：诊断词表（§2.3.1 match_result）——`ruleKey:N`（N = 该规则落库消息行数）/ NO_RULE
 *   （壳补缺省）/ `ruleKey:EMPTY_RECIPIENTS` / `ruleKey:TEMPLATE_MISSING`
 */
data class MessageRoutingOutcome(
    val messages: List<RoutedMessage>,
    val notes: List<String>,
) {
    companion object {
        /** 诊断 note 词表（EMPTY_RECIPIENTS / TEMPLATE_MISSING 后缀） */
        const val NOTE_EMPTY_RECIPIENTS = "EMPTY_RECIPIENTS"
        const val NOTE_TEMPLATE_MISSING = "TEMPLATE_MISSING"
    }
}
