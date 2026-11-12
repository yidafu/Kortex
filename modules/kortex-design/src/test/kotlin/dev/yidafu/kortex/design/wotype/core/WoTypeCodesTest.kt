package dev.yidafu.kortex.design.wotype.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** AABBCC 三级路径码规则（行为对齐原仓 WoTypeCodeRulesTest） */
class WoTypeCodesTest {
    @Test
    fun `层级判定`() {
        assertEquals(1, WoTypeCodes.levelOf("010000"))
        assertEquals(2, WoTypeCodes.levelOf("010200"))
        assertEquals(3, WoTypeCodes.levelOf("010203"))
        assertNull(WoTypeCodes.levelOf("010003"))
        assertNull(WoTypeCodes.levelOf("000000"))
        assertNull(WoTypeCodes.levelOf("01"))
    }

    @Test
    fun `父码前缀派生`() {
        assertEquals("", WoTypeCodes.parentOf("010000"))
        assertEquals("010000", WoTypeCodes.parentOf("010200"))
        assertEquals("010200", WoTypeCodes.parentOf("010203"))
        assertEquals("", WoTypeCodes.parentOf("非法码"))
    }

    @Test
    fun `六位数字形态`() {
        assertTrue(WoTypeCodes.isDigits6("010203"))
        assertFalse(WoTypeCodes.isDigits6("01020"))
        assertFalse(WoTypeCodes.isDigits6("01020a"))
    }
}
