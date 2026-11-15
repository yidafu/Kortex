package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.common.api.KortexException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/*
 * 角色分页 DSL 解析单测（filter 白名单 name/status；sort 白名单 name/status/createTime——§2.5.1 #31）。
 */
class RolePageQueryTest {
    /** 拒绝臂统一校验 42201 + 字段级明细，避免只断言异常类型 */
    private fun assertRejected(
        vararg fragments: String,
        block: () -> Unit,
    ) {
        val ex = assertFailsWith<KortexException> { block() }
        assertEquals(42201, ex.errorCode.code)
        val text = ex.issues.orEmpty().joinToString { it.message }
        fragments.forEach { assertTrue(text.contains(it), "实际：$text") }
    }

    @Test
    fun `合法 filter 与 sort 解析`() {
        val q = RolePageQuery.parse(2, 50, "name,asc;createTime,desc", "status:eq:ENABLED;name:contains:调度")
        assertEquals(2, q.page)
        assertEquals(50, q.size)
        assertEquals(listOf("name" to true, "createTime" to false), q.sorts)
        assertEquals(2, q.filters.size)
        assertEquals("status", q.filters[0].field)
        assertEquals("name", q.filters[1].field)
    }

    @Test
    fun `缺省序——无 sort 无 filter`() {
        val q = RolePageQuery.parse(0, 500, null, null)
        assertEquals(1, q.page)
        assertEquals(200, q.size)
        assertEquals(0, q.sorts.size)
        assertEquals(0, q.filters.size)
    }

    @Test
    fun `白名单外字段拒绝`() {
        assertRejected("不可排序字段：roleKey") {
            RolePageQuery.parse(1, 20, "roleKey,asc", null)
        }
        assertRejected("不可过滤字段：description") {
            RolePageQuery.parse(1, 20, null, "description:contains:x")
        }
    }

    @Test
    fun `非法排序方向与缺失过滤值拒绝`() {
        assertRejected("排序方向仅支持 asc/desc：up") {
            RolePageQuery.parse(1, 20, "name,up", null)
        }
        assertRejected("过滤值不可为空：status") {
            RolePageQuery.parse(1, 20, null, "status:eq:")
        }
    }

    @Test
    fun `不支持算子拒绝（仅 eq 与 contains）`() {
        assertRejected("过滤操作符仅支持 eq/contains") {
            RolePageQuery.parse(1, 20, null, "status:in:A,B")
        }
    }
}
