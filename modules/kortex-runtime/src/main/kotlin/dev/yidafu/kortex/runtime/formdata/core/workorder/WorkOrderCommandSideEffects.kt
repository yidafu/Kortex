package dev.yidafu.kortex.runtime.formdata.core.workorder

import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.formdata.core.event.RuntimeEvents
import dev.yidafu.kortex.runtime.formdata.domain.repository.HolderUpdate
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import kotlinx.datetime.Instant
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 工单命令迁移后 side effect 族（2026-12-07 行数预算拆分批自 WorkOrderCommandService 移出）：
 * 迁移明细 JSONB + outbox 事件 + 审计同事务写入。
 */
internal fun transitionDetailOf(
    updated: WorkOrderRow,
    holder: HolderUpdate?,
) = buildJsonObject {
    put("status", updated.status)
    put("versionNo", updated.versionNo)
    if (holder?.handlerActor != null) put("handlerActor", holder.handlerActor)
    if (holder?.poolKey != null) put("poolKey", holder.poolKey)
    if (updated.closeReason != null) put("closeReason", updated.closeReason)
}

@Suppress("LongParameterList") // 迁移后 side effect = outbox/audit 双写入 × 命令/结果/持有人/事件锚（单点编排面）
internal fun publishTransitionSideEffects(
    outbox: OutboxPublisher,
    audit: AuditRecorder,
    cmd: WorkOrderCommand,
    updated: WorkOrderRow,
    holder: HolderUpdate?,
    eventId: String,
) {
    outbox.publish(
        KEvent(
            eventId = eventId,
            eventType = RuntimeEvents.ofAction(cmd.action.name),
            occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
            actor = ActorSnapshot(username = cmd.actor.username),
            scope = KEventScope(businessKey = cmd.businessKey, formKey = updated.formKey),
            payload = transitionDetailOf(updated, holder),
        ),
    )
    audit.record(
        AuditEntry(
            action = "WO_${cmd.action.name}",
            businessKey = cmd.businessKey,
            actor = cmd.actor.username,
            detail = transitionDetailOf(updated, holder),
        ),
    )
}
