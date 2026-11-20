package dev.yidafu.kortex.runtime.formdata.core.event

/*
 * 运行态事件词表（§4.12.5 首批最小集——提案值落码；词表只增不改）：
 * wo.lifecycle 八值 / wo.interaction 两值 / wo.sla 一值 / extension 两值 / form.data 两值。
 * 原仓 workorder.* 词表不对齐（R11 新词表——原仓仅两值且止于审批结论，§4.8 R11 新增能力声明）。
 */
object RuntimeEvents {
    const val WO_CREATED = "wo.created"
    const val WO_APPROVED = "wo.approved"
    const val WO_DISPATCHED = "wo.dispatched"
    const val WO_ACCEPTED = "wo.accepted"
    const val WO_RETURNED = "wo.returned"
    const val WO_TRANSFERRED = "wo.transferred"
    const val WO_CLOSED = "wo.closed"
    const val WO_CANCELLED = "wo.cancelled"
    const val WO_REPLIED = "wo.replied"
    const val WO_PRIORITY_CHANGED = "wo.priority.changed"
    const val WO_SLA_OVERDUE = "wo.sla.overdue"
    const val EXTENSION_REQUEST = "extension.request"
    const val EXTENSION_RESULT = "extension.result"
    const val FORM_DATA_CREATED = "form.data.created"
    const val FORM_DATA_UPDATED = "form.data.updated"

    // 中后置审批闸事件族（§4.11.13-六——词表只增不改；载荷统一携 gate/gateId/approvalInstanceId）
    const val WO_GATE_OPENED = "wo.gate.opened"
    const val WO_GATE_CONCLUDED = "wo.gate.concluded"
    const val WO_GATE_ABANDONED = "wo.gate.abandoned"

    /** 迁移动作 → 事件类型（REJECT/WITHDRAW 归 wo.cancelled——close_reason 分辨，§4.12.5） */
    fun ofAction(action: String): String =
        when (action) {
            "APPROVE" -> WO_APPROVED
            "DISPATCH" -> WO_DISPATCHED
            "ACCEPT" -> WO_ACCEPTED
            "RETURN_TO_POOL" -> WO_RETURNED
            "TRANSFER" -> WO_TRANSFERRED
            "CLOSE" -> WO_CLOSED
            "REJECT", "WITHDRAW", "CANCEL" -> WO_CANCELLED
            else -> WO_CREATED
        }
}
