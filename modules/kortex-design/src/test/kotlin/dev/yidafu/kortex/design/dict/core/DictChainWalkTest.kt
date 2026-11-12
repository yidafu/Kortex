package dev.yidafu.kortex.design.dict.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/*
 * 字典父链算子单测（悬空码缺省止链防御位——直驱双臂；IT 承载业务面）。
 */
class DictChainWalkTest {
    private val chain =
        mapOf(
            "c" to "b",
            "b" to "a",
            "a" to "",
        )

    @Test
    fun `父链深算与悬空止链`() {
        assertEquals(3, DictAdminService.parentChainDepth(chain, "c"))
        assertEquals(0, DictAdminService.parentChainDepth(chain, ""))
        assertEquals(1, DictAdminService.parentChainDepth(chain, "dangling")) // 悬空码缺省空串止链
    }

    @Test
    fun `父链包含判定与悬空止链`() {
        assertTrue(DictAdminService.parentChainContains(chain, "c", "a"))
        assertTrue(DictAdminService.parentChainContains(chain, "b", "b"))
        assertFalse(DictAdminService.parentChainContains(chain, "c", "x"))
        assertFalse(DictAdminService.parentChainContains(chain, "dangling", "a")) // 悬空码止链不误报
    }
}
