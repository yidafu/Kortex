package dev.yidafu.kortex.message.rule.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/*
 * 条件求值结果判别单测（§2.5.1 fail-closed 语义——null/异常形态缺省不匹配）。
 */
class ExpressionVerdictTest {
    @Test
    fun `Boolean 直读`() {
        assertTrue(ExpressionVerdict.normalize(true))
        assertFalse(ExpressionVerdict.normalize(false))
    }

    @Test
    fun `数字非零判真`() {
        assertTrue(ExpressionVerdict.normalize(1.0))
        assertTrue(ExpressionVerdict.normalize(-2.5))
        assertFalse(ExpressionVerdict.normalize(0.0))
    }

    @Test
    fun `字符串宽容 true 与 1`() {
        assertTrue(ExpressionVerdict.normalize("true"))
        assertTrue(ExpressionVerdict.normalize("TRUE"))
        assertTrue(ExpressionVerdict.normalize("1"))
        assertFalse(ExpressionVerdict.normalize("false"))
        assertFalse(ExpressionVerdict.normalize("yes"))
        assertFalse(ExpressionVerdict.normalize(""))
    }

    @Test
    fun `null 与未知形态缺省不匹配（fail-closed 缺省臂）`() {
        assertFalse(ExpressionVerdict.normalize(null))
        assertFalse(ExpressionVerdict.normalize(listOf("a")))
        assertFalse(ExpressionVerdict.normalize(Unit))
    }
}
