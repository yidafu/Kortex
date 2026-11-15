package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.common.api.KortexException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/*
 * 人员分页 DSL 解析单测（filter 白名单 name/status/employeeNo/username/orgId eq + contains；
 * sort 白名单 name/status/employeeNo/createTime——白名单外字段/算子 42201 载体）。
 */
class PersonPageQueryTest {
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
        val q = PersonPageQuery.parse(1, 20, "name,asc;createTime,desc", "status:eq:ACTIVE;name:contains:张")
        assertEquals(1, q.page)
        assertEquals(20, q.size)
        assertEquals(listOf("name" to true, "createTime" to false), q.sorts)
        assertEquals(2, q.filters.size)
        assertEquals("status", q.filters[0].field)
        assertEquals("name", q.filters[1].field)
    }

    @Test
    fun `orgId 仅支持 eq`() {
        val ok = PersonPageQuery.parse(1, 20, null, "orgId:eq:42")
        assertEquals("orgId", ok.filters[0].field)
        assertRejected("orgId 仅支持 eq") {
            PersonPageQuery.parse(1, 20, null, "orgId:contains:4")
        }
    }

    @Test
    fun `白名单外字段拒绝`() {
        assertRejected("不可排序字段：password") {
            PersonPageQuery.parse(1, 20, "password,asc", null)
        }
        assertRejected("不可过滤字段：mobile") {
            PersonPageQuery.parse(1, 20, null, "mobile:eq:138")
        }
    }

    @Test
    fun `非法排序方向与缺失过滤值拒绝`() {
        assertRejected("排序方向仅支持 asc/desc：up") {
            PersonPageQuery.parse(1, 20, "name,up", null)
        }
        assertRejected("过滤值缺失：status") {
            PersonPageQuery.parse(1, 20, null, "status:eq:")
        }
    }

    @Test
    fun `不支持算子拒绝（仅 eq 与 contains）`() {
        assertRejected("人员列表不支持该过滤算子：in") {
            PersonPageQuery.parse(1, 20, null, "status:in:A,B")
        }
        assertRejected("人员列表不支持该过滤算子：between") {
            PersonPageQuery.parse(1, 20, null, "status:between:A,B")
        }
    }

    @Test
    fun `空入参回落缺省并钳制页参`() {
        val q = PersonPageQuery.parse(0, 999, null, null)
        assertEquals(1, q.page)
        assertTrue(q.size <= PersonPageQuery.MAX_PAGE_SIZE)
        assertEquals(PersonPageQuery.MAX_PAGE_SIZE, q.size)
        assertTrue(q.sorts.isEmpty())
        assertTrue(q.filters.isEmpty())
    }

    @Test
    fun `空白字符串入参等同未携带`() {
        val q = PersonPageQuery.parse(1, 20, "  ", " ")
        assertTrue(q.sorts.isEmpty())
        assertTrue(q.filters.isEmpty())
    }

    @Test
    fun `sort 单字段缺方向回落 asc，空字段拒绝`() {
        val bare = PersonPageQuery.parse(1, 20, "name", null)
        assertEquals(listOf("name" to true), bare.sorts)
        assertRejected("不可排序字段：") {
            PersonPageQuery.parse(1, 20, ",asc", null)
        }
    }

    @Test
    fun `filter 空字段与缺值段拒绝`() {
        assertRejected("不可过滤字段：") {
            PersonPageQuery.parse(1, 20, null, ":eq:v")
        }
        assertRejected("过滤值缺失：status") {
            PersonPageQuery.parse(1, 20, null, "status:eq")
        }
        // 裸字段（无冒号单段——op/value 双缺）同走缺值拒绝臂
        assertRejected("过滤值缺失：status") {
            PersonPageQuery.parse(1, 20, null, "status")
        }
    }
}
