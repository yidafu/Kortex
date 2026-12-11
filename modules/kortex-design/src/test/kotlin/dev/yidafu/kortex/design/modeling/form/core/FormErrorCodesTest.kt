package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.wotype.core.WoTypeErrorCodes
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

/** CAS 收口助手双臂（内读版本草稿锁的失配分支单线程不可构造——此处直测） */
class FormErrorCodesTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("成功臂透传") {
            // 显式断言「不抛」——原实现只调用生产代码，靠不炸通过（零断言）
            withClue("updated=true 不得抛 40922 版本冲突") {
                runCatching { requireCas(true, FormErrorCodes.FORM_VERSION_CONFLICT, "不应抛出") }.exceptionOrNull().shouldBeNull()
            }
        }

        test("失配臂抛 40922") {
            val ex =
                shouldThrow<KortexException> {
                    requireCas(false, FormErrorCodes.FORM_VERSION_CONFLICT, "表单已被并发修改")
                }
            ex.errorCode.code shouldBe 40922
        }

        test("码值登记面") {
            FormErrorCodes.FORM_DEF_NOT_FOUND.code shouldBe 40425
            FormErrorCodes.FORM_VERSION_NOT_FOUND.code shouldBe 40426
            FormErrorCodes.FORM_WIDGET_NOT_FOUND.code shouldBe 40427
            WoTypeErrorCodes.WOTYPE_NOT_FOUND.code shouldBe 40428 // 子域归位：wotype 自有错误码对象（码值不变）
            FormErrorCodes.WOTYPE_BINDING_GUARD.code shouldBe 40422
            FormErrorCodes.FORM_STATUS_INVALID.code shouldBe 40927
            FormErrorCodes.FORM_FIELD_IMMUTABLE.code shouldBe 42242
            FormErrorCodes.FORM_DEADLINE_MARKER_INVALID.code shouldBe 42246
            FormErrorCodes.FORM_VERSION_CONFLICT.code shouldBe 40922
        }
    })
