package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.workforce.org.domain.table.PersonStatus
import kotlin.test.Test
import kotlin.test.assertEquals

/*
 * W1/W2 纯函数单测：子树路径前缀重写矩阵（§2.4.8①）+ 人员状态机九格迁移表（§2.4.2）。
 */
class WorkforcePureFunctionsTest {
    @Test
    fun `remapSubtreePath 嵌套子树前缀重写矩阵`() {
        // 三级树 /g/c/d 移至新父 /n/ 下：自身与各层子孙逐行重写
        assertEquals("/n/c/", remapSubtreePath("/c/", "/n/c/", "/c/"))
        assertEquals("/n/c/d1/", remapSubtreePath("/c/", "/n/c/", "/c/d1/"))
        assertEquals("/n/c/d1/x/", remapSubtreePath("/c/", "/n/c/", "/c/d1/x/"))
        assertEquals("/n/c/d2/", remapSubtreePath("/c/", "/n/c/", "/c/d2/"))
        // 移至根层：新前缀 = /c/
        assertEquals("/c/d1/", remapSubtreePath("/g/c/", "/c/", "/g/c/d1/"))
        // 前缀相似但不匹配的段不被误剥（org_key 段稳定——/crew-x 不被 /crew 前缀污染）
        assertEquals("/n/c/crew-x/", remapSubtreePath("/c/", "/n/c/", "/c/crew-x/"))
    }

    @Test
    fun `状态机迁移表九格逐格`() {
        val checks =
            listOf(
                // (from, to, expected)
                Triple(PersonStatus.ACTIVE, PersonStatus.ACTIVE, StatusTransitionCheck.SAME_STATE),
                Triple(PersonStatus.ACTIVE, PersonStatus.LEAVE, StatusTransitionCheck.OK),
                Triple(PersonStatus.ACTIVE, PersonStatus.RESIGNED, StatusTransitionCheck.OK),
                Triple(PersonStatus.LEAVE, PersonStatus.ACTIVE, StatusTransitionCheck.OK),
                Triple(PersonStatus.LEAVE, PersonStatus.LEAVE, StatusTransitionCheck.SAME_STATE),
                Triple(PersonStatus.LEAVE, PersonStatus.RESIGNED, StatusTransitionCheck.OK),
                Triple(PersonStatus.RESIGNED, PersonStatus.ACTIVE, StatusTransitionCheck.TERMINAL_SOURCE),
                Triple(PersonStatus.RESIGNED, PersonStatus.LEAVE, StatusTransitionCheck.TERMINAL_SOURCE),
                Triple(PersonStatus.RESIGNED, PersonStatus.RESIGNED, StatusTransitionCheck.SAME_STATE),
            )
        checks.forEach { (from, to, expected) ->
            assertEquals(expected, checkStatusTransition(from, to), "from=$from to=$to")
        }
    }
}
