package dev.yidafu.kortex.common.outbox

import java.time.OffsetDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * 平台事件载体（发件箱入箱载荷；词表随域落码：form.data.created/updated、wo.lifecycle 八事件族等）。
 * 消费幂等锚 = eventId（业务事务内生成，与迁移日志 event_id 同源——表单域三层幂等之③）。
 */
@Serializable
data class KEvent(
    val eventId: String,
    /** 事件类型（点分词表：form.data.created / wo.accepted ...） */
    val eventType: String,
    val occurredAt: String,
    val businessKey: String? = null,
    val formKey: String? = null,
    val docVersion: Int? = null,
    /** 操作人快照（username；机器主体 = sys:*，R5） */
    val actor: String? = null,
    val traceId: String? = null,
    /** 事件载荷（自由 JSON 对象；词表字段随域落码） */
    val payload: JsonObject = JsonObject(emptyMap()),
) {
    companion object {
        /** 发件箱入箱便捷构造（occurredAt = 当前 UTC 时刻）；参数逐项镜像 KEvent 字段（透传语义，不宜合并） */
        @Suppress("LongParameterList")
        fun now(
            eventId: String,
            eventType: String,
            businessKey: String? = null,
            formKey: String? = null,
            docVersion: Int? = null,
            actor: String? = null,
            traceId: String? = null,
            payload: JsonObject = JsonObject(emptyMap()),
        ): KEvent =
            KEvent(
                eventId = eventId,
                eventType = eventType,
                occurredAt = OffsetDateTime.now().toString(),
                businessKey = businessKey,
                formKey = formKey,
                docVersion = docVersion,
                actor = actor,
                traceId = traceId,
                payload = payload,
            )
    }
}
