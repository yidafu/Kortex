package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.api.KortexException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** CAS 收口助手双臂（内读版本草稿锁的失配分支单线程不可构造——此处直测） */
class FormErrorCodesTest {
    @Test
    fun `成功臂透传`() {
        // 显式断言「不抛」——原实现只调用生产代码，靠不炸通过（零断言）
        assertNull(
            runCatching { requireCas(true, FormErrorCodes.FORM_VERSION_CONFLICT, "不应抛出") }.exceptionOrNull(),
            "updated=true 不得抛 40922 版本冲突",
        )
    }

    @Test
    fun `失配臂抛 40922`() {
        val ex =
            assertFailsWith<KortexException> {
                requireCas(false, FormErrorCodes.FORM_VERSION_CONFLICT, "表单已被并发修改")
            }
        assertEquals(40922, ex.errorCode.code)
    }

    @Test
    fun `码值登记面`() {
        assertEquals(40425, FormErrorCodes.FORM_DEF_NOT_FOUND.code)
        assertEquals(40426, FormErrorCodes.FORM_VERSION_NOT_FOUND.code)
        assertEquals(40427, FormErrorCodes.FORM_WIDGET_NOT_FOUND.code)
        assertEquals(40428, FormErrorCodes.WOTYPE_NOT_FOUND.code)
        assertEquals(40422, FormErrorCodes.WOTYPE_BINDING_GUARD.code)
        assertEquals(40927, FormErrorCodes.FORM_STATUS_INVALID.code)
        assertEquals(42242, FormErrorCodes.FORM_FIELD_IMMUTABLE.code)
        assertEquals(42246, FormErrorCodes.FORM_DEADLINE_MARKER_INVALID.code)
        assertTrue(FormErrorCodes.FORM_VERSION_CONFLICT.code == 40922)
    }
}
