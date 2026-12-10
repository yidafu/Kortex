package dev.yidafu.kortex.runtime.formdata.core.workorder

import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGate
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGateStatus
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import java.util.UUID
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 闸位面载体支撑（2026-12-06 行数预算拆分批自 GateService 出——开闸面/结论面两 bean 共用的
 * 事件/审计/键生成单源；同包直呼零涟漪）。
 */

/** 闸位行 id（UUID-hex 32——随机全库唯一；开闸前生成） */
internal fun newGateId(): String = UUID.randomUUID().toString().replace("-", "")

/** 闸位事件 id（UUID-hex——闸位面事件与 gateId 天然锚定，非迁移行不参与工单幂等层③） */
internal fun newGateEventId(): String = UUID.randomUUID().toString().replace("-", "")

/**
 * 中后置闸位引擎键：`G::{gateId}`——引擎 businessKey / 实例 id / 事件
 * scope.businessKey 三同值；恒 35 字符，短于 kx_flow_execution / kx_flow_task.business_key
 * varchar(64) 零长度分支；与 PRE 档（引擎键 = businessKey 原文）恒互异。
 */
internal fun engineKey(gateId: String): String = "G::$gateId"

/** JsonPrimitive 文本提取（payload 值读——非字符串/缺键 = null 不造值） */
internal fun JsonObject.textContentOf(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

/** 可空键写（kotlinx 1.12 builder 无 putOrNull——单点） */
internal fun JsonObjectBuilder.putNullable(
    key: String,
    value: String?,
) {
    if (value != null) put(key, value)
}

/** 审计 detail 四键（gate/status/gateId/defKey——开闸与结论两侧同构） */
internal fun gateDetail(
    gate: WoGate,
    status: WoGateStatus,
    gateId: String,
    defKey: String,
): JsonObject =
    buildJsonObject {
        put("gate", gate.name)
        put("status", status.name)
        put("gateId", gateId)
        put("defKey", defKey)
    }

@Suppress("LongParameterList") // 事件载体八参 = KEvent + 闸位锚四键 + 扩展 payload lambda（wire 直映面）
internal fun publishGateEvent(
    outbox: OutboxPublisher,
    order: WorkOrderRow,
    gate: WoGate,
    eventId: String,
    eventType: String,
    gateId: String,
    approvalInstanceId: String,
    defKey: String,
    extra: JsonObjectBuilder.() -> Unit = {},
) {
    outbox.publish(
        KEvent(
            eventId = eventId,
            eventType = eventType,
            occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
            actor = null,
            scope = KEventScope(businessKey = order.businessKey, formKey = order.formKey),
            payload =
                buildJsonObject {
                    put("gate", gate.name)
                    put("gateId", gateId)
                    put("approvalInstanceId", approvalInstanceId)
                    put("defKey", defKey)
                    extra()
                },
        ),
    )
}
