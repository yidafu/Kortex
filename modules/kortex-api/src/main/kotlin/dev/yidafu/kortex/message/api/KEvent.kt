package dev.yidafu.kortex.message.api

import dev.yidafu.kortex.common.actor.ActorSnapshot
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject

/*
 * 平台事件统一信封（消息通知域核心设计 §2.4.2——原仓 platform.event.KEvent 的 Kortex2 收窄形；
 * OutboxPublisher.publish 唯一入参，物理落 kortex-api message.api 手写契约包〔全仓共享契约模块，
 * 各域只依赖接口、实现由消息域供给、装配层绑定——模块解耦裁定「跨域协作走 kortex-api 契约接口」〕）。
 *
 * 与 common.outbox.KEvent（切片 A 暂承载版）的差异：occurredAt 收窄 kotlinx.datetime.Instant
 * （契约时间载体，AGENTS.md 落地实证）；scope 三键收窄载体（businessKey/formKey/taskId——原仓
 * processDefKey/processVersion/instanceId/nodeKey 四流程字段删，R1 去流程化）；payload 可空
 * （§2.4.2——键引用不冗余表单数据，无载荷即 null）；actor 收窄 ActorSnapshot 快照。
 */

/** 事件作用域（§2.4.2 scope 三键）：溯源主键 business_key / 规则匹配轴 form_key / 任务面 taskId */
data class KEventScope(
    val businessKey: String? = null,
    val formKey: String? = null,
    val taskId: String? = null,
)

data class KEvent(
    /** 幂等锚（kx_outbox_event.event_id UQ——同 eventId 重发布 insertIgnore 忽略零副作用）；确定性 event_id（如 SLA 扫描 sha256(业务键|口径|类型)）或发布方生成 UUID，语义归发布方 */
    val eventId: String,
    /** 事件类型（MessageEvents 注册表 wire 值——小写点分禁连字符，命名约定校验见 init） */
    val eventType: String,
    /** 发生时刻（UTC 口径） */
    val occurredAt: Instant,
    /** 操作人快照（username；机器主体 = sys:*，R5） */
    val actor: ActorSnapshot? = null,
    /** 全链路标识（审计三段串联键之一） */
    val traceId: String? = null,
    /** 作用域三键（§2.4.2） */
    val scope: KEventScope = KEventScope(),
    /** 事件载荷（键引用 + 扁平面投影，§2.4.2 载荷键字典；无载荷 null） */
    val payload: JsonObject? = null,
) {
    init {
        // 事件类型命名约定（原仓 MessageContracts.kt:33 注记承接）：注册表内统一小写点分（禁连字符）
        require(eventType.matches(EVENT_TYPE_PATTERN)) { "KEvent.eventType 须为小写点分格式（禁连字符）：$eventType" }
    }

    companion object {
        private val EVENT_TYPE_PATTERN = Regex("^[a-z0-9]+(\\.[a-z0-9]+)*$")
    }
}
