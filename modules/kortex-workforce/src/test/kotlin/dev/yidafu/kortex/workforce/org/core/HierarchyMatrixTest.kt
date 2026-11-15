package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.workforce.org.domain.table.OrgType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/*
 * HierarchyMatrix 纯函数单测（§5.1 W1 单测位：默认矩阵五类型 × 合法/非法父逐对 + parse 覆写形态）。
 */
class HierarchyMatrixTest {
    @Test
    fun `默认矩阵 roots 仅 GROUP 与 COMPANY 可作根`() {
        val m = HierarchyMatrix.parse(HierarchyMatrix.DEFAULT)
        assertTrue(m.isAllowed(OrgType.GROUP, null))
        assertTrue(m.isAllowed(OrgType.COMPANY, null))
        assertFalse(m.isAllowed(OrgType.DEPT, null))
        assertFalse(m.isAllowed(OrgType.CREW, null))
        assertFalse(m.isAllowed(OrgType.POSITION, null))
    }

    @Test
    fun `默认矩阵五类型合法父逐对`() {
        val m = HierarchyMatrix.parse(HierarchyMatrix.DEFAULT)
        // GROUP 只可挂 GROUP
        assertTrue(m.isAllowed(OrgType.GROUP, OrgType.GROUP))
        assertFalse(m.isAllowed(OrgType.GROUP, OrgType.COMPANY))
        // COMPANY 可挂 GROUP/COMPANY
        assertTrue(m.isAllowed(OrgType.COMPANY, OrgType.GROUP))
        assertTrue(m.isAllowed(OrgType.COMPANY, OrgType.COMPANY))
        assertFalse(m.isAllowed(OrgType.COMPANY, OrgType.DEPT))
        // DEPT 可挂 COMPANY/DEPT
        assertTrue(m.isAllowed(OrgType.DEPT, OrgType.COMPANY))
        assertTrue(m.isAllowed(OrgType.DEPT, OrgType.DEPT))
        assertFalse(m.isAllowed(OrgType.DEPT, OrgType.CREW))
        // CREW 可挂 COMPANY/DEPT
        assertTrue(m.isAllowed(OrgType.CREW, OrgType.COMPANY))
        assertTrue(m.isAllowed(OrgType.CREW, OrgType.DEPT))
        assertFalse(m.isAllowed(OrgType.CREW, OrgType.GROUP))
        assertFalse(m.isAllowed(OrgType.CREW, OrgType.CREW))
        // POSITION 可挂 DEPT/CREW
        assertTrue(m.isAllowed(OrgType.POSITION, OrgType.DEPT))
        assertTrue(m.isAllowed(OrgType.POSITION, OrgType.CREW))
        assertFalse(m.isAllowed(OrgType.POSITION, OrgType.COMPANY))
    }

    @Test
    fun `parse 覆写形态生效`() {
        val m = HierarchyMatrix.parse("roots=COMPANY;COMPANY=COMPANY;DEPT=COMPANY")
        assertTrue(m.isAllowed(OrgType.COMPANY, null))
        assertFalse(m.isAllowed(OrgType.GROUP, null))
        assertTrue(m.isAllowed(OrgType.COMPANY, OrgType.COMPANY))
        assertTrue(m.isAllowed(OrgType.DEPT, OrgType.COMPANY))
        // 覆写后未声明的父子对不放行（覆写整体替换语义）
        assertFalse(m.isAllowed(OrgType.DEPT, OrgType.DEPT))
    }

    @Test
    fun `parse 空白段与空 roots 值容忍`() {
        val m = HierarchyMatrix.parse("roots=GROUP,COMPANY;;GROUP=GROUP")
        assertTrue(m.isAllowed(OrgType.COMPANY, null))
        assertTrue(m.isAllowed(OrgType.GROUP, OrgType.GROUP))
    }

    @Test
    fun `parse 非法枚举段 fail-fast`() {
        val badRoot = assertFailsWith<IllegalArgumentException> { HierarchyMatrix.parse("roots=NOT_A_TYPE") }
        assertTrue(badRoot.message.orEmpty().contains("NOT_A_TYPE"), "实际：${badRoot.message}")
        val badParent = assertFailsWith<IllegalArgumentException> { HierarchyMatrix.parse("DEPT=COMPANY,BOGUS") }
        assertTrue(badParent.message.orEmpty().contains("BOGUS"), "实际：${badParent.message}")
    }

    @Test
    fun `parse 无等号段与空值分量容忍`() {
        // 无 '=' 段：key 非空但无值 → 声明空父集（不放行任何父）
        val bare = HierarchyMatrix.parse("GROUP;roots=GROUP")
        assertTrue(bare.isAllowed(OrgType.GROUP, null))
        assertFalse(bare.isAllowed(OrgType.GROUP, OrgType.GROUP))
        // 尾逗号空分量被滤除
        val trailing = HierarchyMatrix.parse("roots=GROUP,;DEPT=COMPANY,")
        assertTrue(trailing.isAllowed(OrgType.GROUP, null))
        assertTrue(trailing.isAllowed(OrgType.DEPT, OrgType.COMPANY))
        assertFalse(trailing.isAllowed(OrgType.DEPT, OrgType.DEPT))
    }

    @Test
    fun `isAllowed 未声明子类型父集为空集不放行`() {
        val m = HierarchyMatrix.parse("roots=GROUP;GROUP=GROUP")
        // CREW 无声明段 → allowedParents[CREW] = null → 安全调用链回落 false
        assertFalse(m.isAllowed(OrgType.CREW, OrgType.DEPT))
        // getter 覆盖：allowedParents 投影与构造一致
        assertEquals(setOf(OrgType.GROUP), m.allowedParents[OrgType.GROUP])
        assertEquals(emptySet<OrgType>(), m.allowedParents.keys - setOf(OrgType.GROUP))
    }

    @Test
    fun `WorkforceProperties 覆写键接入——空值回落默认矩阵`() {
        assertTrue(WorkforceProperties("", 0.5).hierarchyMatrix().isAllowed(OrgType.GROUP, null))
        val overridden = WorkforceProperties("roots=DEPT", 0.5).hierarchyMatrix()
        assertTrue(overridden.isAllowed(OrgType.DEPT, null))
        assertFalse(overridden.isAllowed(OrgType.GROUP, null))
        assertEquals(
            setOf(OrgType.DEPT),
            overridden.rootTypes,
        )
    }
}
