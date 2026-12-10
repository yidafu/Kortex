package dev.yidafu.kortex.design.modeling.form.core.state

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** 状态机全迁移表（行为锚点 = 原仓五处散落判定的集中语义） */

class FormStateMachineTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        /** 拒绝臂统一校验 40927 + 状态/事件回显，避免只断言异常类型 */

        fun assertRejected(
            status: FormStatus,
            event: FormEvent,
        ) {
            val ex = shouldThrow<KortexException> { FormStateMachine.assertCan(status, event) }
            ex.errorCode.code shouldBe FormErrorCodes.FORM_STATUS_INVALID.code
            ex.message.orEmpty() shouldContain "status=$status"
            ex.message.orEmpty() shouldContain "event=$event"
        }
        test("DRAFT 发布放行") {
            FormStateMachine.assertCan(FormStatus.DRAFT, FormEvent.PUBLISH)
        }
        // 默认 guard（= true）——PUBLISHED 有草稿变更放行
        test("PUBLISHED 再发布 guard 决断") {
            FormStateMachine.assertCan(FormStatus.PUBLISHED, FormEvent.PUBLISH) { true }
            val ex = shouldThrow<KortexException> { FormStateMachine.assertCan(FormStatus.PUBLISHED, FormEvent.PUBLISH) { false } }
            ex.errorCode.code shouldBe FormErrorCodes.FORM_STATUS_INVALID.code
            FormStateMachine.assertCan(FormStatus.PUBLISHED, FormEvent.PUBLISH)
        }
        test("DISABLED 拒发布与拒写") {
            assertRejected(FormStatus.DISABLED, FormEvent.PUBLISH)
            assertRejected(FormStatus.DISABLED, FormEvent.EDIT_DRAFT)
        }
        test("启停互逆仅限对应前置态") {
            FormStateMachine.assertCan(FormStatus.PUBLISHED, FormEvent.DISABLE)
            FormStateMachine.assertCan(FormStatus.DISABLED, FormEvent.ENABLE)
            assertRejected(FormStatus.DRAFT, FormEvent.DISABLE)
            assertRejected(FormStatus.PUBLISHED, FormEvent.ENABLE)
        }
        test("废弃与解绑仅 DRAFT") {
            FormStateMachine.assertCan(FormStatus.DRAFT, FormEvent.DISCARD)
            FormStateMachine.assertCan(FormStatus.DRAFT, FormEvent.UNBIND)
            assertRejected(FormStatus.PUBLISHED, FormEvent.DISCARD)
            assertRejected(FormStatus.PUBLISHED, FormEvent.UNBIND)
            assertRejected(FormStatus.DISABLED, FormEvent.DISCARD)
        }
        test("草稿编辑 DRAFT 与 PUBLISHED 放行") {
            FormStateMachine.assertCan(FormStatus.DRAFT, FormEvent.EDIT_DRAFT)
            FormStateMachine.assertCan(FormStatus.PUBLISHED, FormEvent.EDIT_DRAFT)
        }
    })
