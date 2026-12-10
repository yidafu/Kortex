package dev.yidafu.kortex.common.web

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

/*
 *  身份上下文单元级用例化（2026-11-14 P3 收口批——actor 五例提案行）：
 * 头装配与请求后清理 / 匿名放行 + require 拒绝 / 头空白归一 / ActorSnapshot 缺省面 / set-clear 直配。
 * ThreadLocal 清理 = VT 每请求一线程复用下的硬边界（无泄漏锚）。
 */
class ActorContextFilterTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val filter = ActorContextFilter()

        afterTest { ActorContext.clear() }

        fun doFilter(
            request: MockHttpServletRequest,
            inside: () -> Unit = {},
        ) {
            filter.doFilter(request, MockHttpServletResponse()) { _, _ -> inside() }
        }

        test("头装配与请求后清理——链内可见链外必净（ThreadLocal 无泄漏）") {
            val request = MockHttpServletRequest()
            request.addHeader(ActorSnapshot.ACTOR_HEADER, "alice")
            var seen: ActorSnapshot? = null
            doFilter(request) { seen = ActorContext.get() }
            requireNotNull(seen).username shouldBe "alice"
            // 请求结束 finally clear——线程复用即泄漏的硬边界
            ActorContext.get().shouldBeNull()
        }

        test("匿名放行——头缺席不装配，require 显式拒 40101") {
            doFilter(MockHttpServletRequest())
            ActorContext.get().shouldBeNull()
            val ex = shouldThrow<KortexException> { ActorContext.require() }
            ex.errorCode.code shouldBe ErrorCodes.UNAUTHORIZED.code
        }

        test("头空白归一——trim 后空串视为缺席，非空白 trim 后装配") {
            filter.doFilter(
                MockHttpServletRequest().apply { addHeader(ActorSnapshot.ACTOR_HEADER, "   ") },
                MockHttpServletResponse(),
            ) { _, _ ->
                // 空白头 = 缺席（不装配）
                ActorContext.get().shouldBeNull()
            }
            filter.doFilter(
                MockHttpServletRequest().apply { addHeader(ActorSnapshot.ACTOR_HEADER, "  bob  ") },
                MockHttpServletResponse(),
            ) { _, _ ->
                ActorContext.get()?.username shouldBe "bob" // 非空白 trim 后装配 username
            }
        }

        test("ActorSnapshot 缺省面——personId-name 可空且 tenantId 缺省 DEFAULT（D4 预留位无隔离语义）") {
            val snapshot = ActorSnapshot(username = "carol")
            snapshot.personId.shouldBeNull()
            snapshot.name.shouldBeNull()
            snapshot.tenantId shouldBe "DEFAULT"
        }

        test("set-clear 直配——非请求线程显式装配机器主体用后清理，与 filter 路径同 ThreadLocal 语义") {
            ActorContext.set(ActorSnapshot(username = "sys:dispatch", source = "sys:dispatch"))
            ActorContext.require().username shouldBe "sys:dispatch"
            ActorContext.clear()
            ActorContext.get().shouldBeNull()
        }
    })
