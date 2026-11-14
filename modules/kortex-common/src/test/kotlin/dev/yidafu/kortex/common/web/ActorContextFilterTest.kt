package dev.yidafu.kortex.common.web

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import org.junit.jupiter.api.AfterEach
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

/*
 * §3.4 身份上下文单元级用例化（2026-11-14 P3 收口批——测试用例-平台底座.md actor 五例提案行）：
 * 头装配与请求后清理 / 匿名放行 + require 拒绝 / 头空白归一 / ActorSnapshot 缺省面 / set-clear 直配。
 * ThreadLocal 清理 = VT 每请求一线程复用下的硬边界（无泄漏锚）。
 */
class ActorContextFilterTest {
    private val filter = ActorContextFilter()

    @AfterEach
    fun cleanup() {
        ActorContext.clear()
    }

    private fun doFilter(
        request: MockHttpServletRequest,
        inside: () -> Unit = {},
    ) {
        filter.doFilter(request, MockHttpServletResponse()) { _, _ -> inside() }
    }

    @Test
    fun `头装配与请求后清理——链内可见链外必净（ThreadLocal 无泄漏）`() {
        val request = MockHttpServletRequest()
        request.addHeader(ActorSnapshot.ACTOR_HEADER, "alice")
        var seen: ActorSnapshot? = null
        doFilter(request) { seen = ActorContext.get() }
        assertEquals("alice", requireNotNull(seen).username)
        assertNull(ActorContext.get(), "请求结束 finally clear——线程复用即泄漏的硬边界")
    }

    @Test
    fun `匿名放行——头缺席不装配，require 显式拒 40101`() {
        doFilter(MockHttpServletRequest())
        assertNull(ActorContext.get())
        val ex = assertFailsWith<KortexException> { ActorContext.require() }
        assertEquals(ErrorCodes.UNAUTHORIZED.code, ex.errorCode.code)
    }

    @Test
    fun `头空白归一——trim 后空串视为缺席，非空白 trim 后装配`() {
        filter.doFilter(
            MockHttpServletRequest().apply { addHeader(ActorSnapshot.ACTOR_HEADER, "   ") },
            MockHttpServletResponse(),
        ) { _, _ ->
            assertNull(ActorContext.get(), "空白头 = 缺席（不装配）")
        }
        filter.doFilter(
            MockHttpServletRequest().apply { addHeader(ActorSnapshot.ACTOR_HEADER, "  bob  ") },
            MockHttpServletResponse(),
        ) { _, _ ->
            assertEquals("bob", ActorContext.get()?.username, "非空白 trim 后装配 username")
        }
    }

    @Test
    fun `ActorSnapshot 缺省面——personId-name 可空且 tenantId 缺省 DEFAULT（D4 预留位无隔离语义）`() {
        val snapshot = ActorSnapshot(username = "carol")
        assertNull(snapshot.personId)
        assertNull(snapshot.name)
        assertEquals("DEFAULT", snapshot.tenantId)
    }

    @Test
    fun `set-clear 直配——非请求线程显式装配机器主体用后清理，与 filter 路径同 ThreadLocal 语义`() {
        ActorContext.set(ActorSnapshot(username = "sys:dispatch", source = "sys:dispatch"))
        assertEquals("sys:dispatch", ActorContext.require().username)
        ActorContext.clear()
        assertNull(ActorContext.get())
    }
}
