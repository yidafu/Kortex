package dev.yidafu.kortex.design.modeling.form.core.state

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 状态机全迁移表（行为锚点 = 原仓五处散落判定的集中语义） */
class FormStateMachineTest {
    /** 拒绝臂统一校验 40927 + 状态/事件回显，避免只断言异常类型 */
    private fun assertRejected(
        status: FormStatus,
        event: FormEvent,
    ) {
        val ex = assertFailsWith<KortexException> { FormStateMachine.assertCan(status, event) }
        assertEquals(FormErrorCodes.FORM_STATUS_INVALID.code, ex.errorCode.code)
        assertContains(ex.message.orEmpty(), "status=$status")
        assertContains(ex.message.orEmpty(), "event=$event")
    }

    @Test
    fun `DRAFT 发布放行`() {
        FormStateMachine.assertCan(FormStatus.DRAFT, FormEvent.PUBLISH)
    }

    @Test
    fun `PUBLISHED 再发布 guard 决断`() {
        FormStateMachine.assertCan(FormStatus.PUBLISHED, FormEvent.PUBLISH) { true }
        val ex = assertFailsWith<KortexException> { FormStateMachine.assertCan(FormStatus.PUBLISHED, FormEvent.PUBLISH) { false } }
        assertEquals(FormErrorCodes.FORM_STATUS_INVALID.code, ex.errorCode.code)
        // 默认 guard（= true）——PUBLISHED 有草稿变更放行
        FormStateMachine.assertCan(FormStatus.PUBLISHED, FormEvent.PUBLISH)
    }

    @Test
    fun `DISABLED 拒发布与拒写`() {
        assertRejected(FormStatus.DISABLED, FormEvent.PUBLISH)
        assertRejected(FormStatus.DISABLED, FormEvent.EDIT_DRAFT)
    }

    @Test
    fun `启停互逆仅限对应前置态`() {
        FormStateMachine.assertCan(FormStatus.PUBLISHED, FormEvent.DISABLE)
        FormStateMachine.assertCan(FormStatus.DISABLED, FormEvent.ENABLE)
        assertRejected(FormStatus.DRAFT, FormEvent.DISABLE)
        assertRejected(FormStatus.PUBLISHED, FormEvent.ENABLE)
    }

    @Test
    fun `废弃与解绑仅 DRAFT`() {
        FormStateMachine.assertCan(FormStatus.DRAFT, FormEvent.DISCARD)
        FormStateMachine.assertCan(FormStatus.DRAFT, FormEvent.UNBIND)
        assertRejected(FormStatus.PUBLISHED, FormEvent.DISCARD)
        assertRejected(FormStatus.PUBLISHED, FormEvent.UNBIND)
        assertRejected(FormStatus.DISABLED, FormEvent.DISCARD)
    }

    @Test
    fun `草稿编辑 DRAFT 与 PUBLISHED 放行`() {
        FormStateMachine.assertCan(FormStatus.DRAFT, FormEvent.EDIT_DRAFT)
        FormStateMachine.assertCan(FormStatus.PUBLISHED, FormEvent.EDIT_DRAFT)
    }
}
