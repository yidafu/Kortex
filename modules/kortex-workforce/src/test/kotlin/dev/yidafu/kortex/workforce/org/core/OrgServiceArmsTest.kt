package dev.yidafu.kortex.workforce.org.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 提取算子直测（hoist 面同 runtime requireCas 先例——throw 臂单点覆盖，调用点零分支） */
class OrgServiceArmsTest {
    @Test
    fun `requireInserted 双臂（行在库直返·缺行 error 显式可辨）`() {
        assertEquals("row", requireInserted("row", 1L))
        val ex = assertFailsWith<IllegalStateException> { requireInserted<String>(null, 2L) }
        assertEquals("inserted org missing: 2", ex.message)
    }
}
