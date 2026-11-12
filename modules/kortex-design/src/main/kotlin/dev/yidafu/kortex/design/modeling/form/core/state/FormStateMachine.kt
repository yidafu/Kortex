package dev.yidafu.kortex.design.modeling.form.core.state

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus

/*
 * FormStatus 状态机（表单域 §2.4-4；行为锚点 = 原仓五处散落 if-else 的集中判定）：
 * 纯函数判定不持状态；状态持久化 = def 行 status 列 + 仓层 status+version_no 双条件 CAS。
 */

enum class FormEvent { PUBLISH, DISABLE, ENABLE, DISCARD, UNBIND, EDIT_DRAFT }

object FormStateMachine {
    /**
     * 迁移判定（违规抛 FORM_STATUS_INVALID 40927）：
     * - DRAFT + PUBLISH → PUBLISHED（首版）
     * - PUBLISHED + PUBLISH → PUBLISHED（guard = hasDraftChanges，防重复发布幂等防呆）
     * - PUBLISHED + DISABLE → DISABLED；DISABLED + ENABLE → PUBLISHED
     * - DRAFT + DISCARD / UNBIND → 终态/保持（非 DRAFT 拒）
     * - DRAFT|PUBLISHED + EDIT_DRAFT → 保持（DISABLED 拒写）
     */
    fun assertCan(
        status: FormStatus,
        event: FormEvent,
        guard: () -> Boolean = { true },
    ) {
        val allowed =
            when (event) {
                FormEvent.PUBLISH -> status != FormStatus.DISABLED && (status == FormStatus.DRAFT || guard())
                FormEvent.DISABLE -> status == FormStatus.PUBLISHED
                FormEvent.ENABLE -> status == FormStatus.DISABLED
                FormEvent.DISCARD, FormEvent.UNBIND -> status == FormStatus.DRAFT
                FormEvent.EDIT_DRAFT -> status != FormStatus.DISABLED
            }
        if (!allowed) {
            throw KortexException(FormErrorCodes.FORM_STATUS_INVALID, "表单状态机前置不符（status=$status, event=$event）")
        }
    }
}
