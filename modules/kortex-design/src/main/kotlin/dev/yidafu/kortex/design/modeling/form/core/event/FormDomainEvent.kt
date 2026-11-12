package dev.yidafu.kortex.design.modeling.form.core.event

import dev.yidafu.kortex.common.outbox.KEvent
import java.util.UUID
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * form 域事件词表首批最小集（表单域 §2.7.5）：词表只增不改，事件值与原仓 DesignEvents 逐字对齐。
 * A2 落 = design.form.published（Outbox 持久化档 MANDATORY）+ design.form.field.finalized（同档）；
 * 变更族（disable/enable/copy/import）与组件族走 afterCommit 尽力而为档——KEventBus 随消息域批，
 * 未装配前不发射（不降级、不静默入箱）。
 */

sealed interface FormDomainEvent {
    fun toKEvent(): KEvent

    /** 发布成功（publish 内唯一构造点；bizPrefix 为快照携带的唯一「值」，§5.5） */
    data class FormPublished(
        val formKey: String,
        val version: Int,
        val woTypeCode: String?,
        val bizPrefix: String?,
        val actor: String,
    ) : FormDomainEvent {
        override fun toKEvent(): KEvent =
            KEvent.now(
                eventId = UUID.randomUUID().toString(),
                eventType = "design.form.published",
                businessKey = formKey,
                formKey = formKey,
                docVersion = version,
                actor = actor,
                payload =
                    buildJsonObject {
                        put("formKey", formKey)
                        put("version", version)
                        woTypeCode?.let { put("woTypeCode", it) }
                        bizPrefix?.let { put("bizPrefix", it) }
                    },
            )
    }

    /** 字段定稿（finalizeFields 构造点） */
    data class FormFieldFinalized(
        val formKey: String,
        val fieldCount: Int,
        val actor: String,
    ) : FormDomainEvent {
        override fun toKEvent(): KEvent =
            KEvent.now(
                eventId = UUID.randomUUID().toString(),
                eventType = "design.form.field.finalized",
                businessKey = formKey,
                formKey = formKey,
                actor = actor,
                payload =
                    buildJsonObject {
                        put("formKey", formKey)
                        put("fieldCount", fieldCount)
                    },
            )
    }
}
