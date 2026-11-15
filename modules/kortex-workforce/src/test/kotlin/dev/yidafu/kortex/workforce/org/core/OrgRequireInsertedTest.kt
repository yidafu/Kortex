package dev.yidafu.kortex.workforce.org.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * 行为域：人员组织 requireInserted 提取算子双臂（行在库直返 / 缺行 error 显式可辨）。
 * 原文件名按「覆盖率补测第 N 轮」编号，无业务语义，已按被测面重命名。
 */
class OrgRequireInsertedTest {
    @Test
    fun `requireInserted 双臂（行在库直返·缺行 error 显式可辨）`() {
        assertEquals("row", requireInserted("row", 1L))
        val ex = assertFailsWith<IllegalStateException> { requireInserted<String>(null, 2L) }
        assertEquals("inserted org missing: 2", ex.message)
    }
}
