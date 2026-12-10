package dev.yidafu.kortex.common.actor

import dev.yidafu.kortex.common.json.KJson
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.nio.charset.StandardCharsets
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.springframework.beans.factory.ObjectProvider
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

/*
 * C3 演进档解析过滤器单元级用例化（2026-11-14 P3 收口批——行为矩阵六臂：
 * 匿名直通 / SYSTEM 豁免 / Resolved 回填 / NotFound 40102 / Resigned 40103 / 端口缺位裸透传）。
 * 全链身份矩阵仍由 kortex-app DevSeedBootIT 承载。
 */
class ActorResolutionFilterTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        afterTest { ActorContext.clear() }

        fun run(
            provider: ObjectProvider<ActorResolutionPort>,
            header: String?,
            inside: (MockHttpServletRequest, MockHttpServletResponse) -> Unit,
        ): MockHttpServletResponse {
            val request = MockHttpServletRequest()
            header?.let { request.addHeader(ActorSnapshot.ACTOR_HEADER, it) }
            val response = MockHttpServletResponse()
            ActorResolutionFilter(provider).doFilter(request, response) { sreq, sres ->
                inside(sreq as MockHttpServletRequest, sres as MockHttpServletResponse)
            }
            return response
        }

        fun assertReject(
            outcome: ActorResolutionOutcome,
            expectedCode: Int,
            actorId: String,
        ) {
            val response = run(FixedProvider(FixedPort(outcome)), actorId) { _, _ -> }
            (expectedCode / 100) shouldBe response.status
            requireNotNull(response.contentType).shouldStartWith("application/json") // 同构 JSON 信封 contentType
            val body = response.contentAsString.toByteArray(StandardCharsets.UTF_8).toString(StandardCharsets.UTF_8)
            val envelope = KJson.default.parseToJsonElement(body).jsonObject
            expectedCode shouldBe envelope["code"]!!.jsonPrimitive.content.toInt()
            envelope.containsKey("messageKey") shouldBe true
            ActorContext.get().shouldBeNull() // 拒绝路径不装配——由外层统一清理
        }

        test("匿名直通——头缺席不装配不拒绝（需要身份的端点经 require 显式 40101）") {
            run(NullProvider(), null) { _, _ -> ActorContext.get().shouldBeNull() }
            ActorContext.get().shouldBeNull()
        }

        test("SYSTEM 豁免——固定系统快照不经端口（系统触发口径）") {
            val port = FixedPort(ActorResolutionOutcome.NotFound)
            run(FixedProvider(port), "SYSTEM") { _, _ ->
                ActorContext.get()?.username shouldBe ActorContext.SYSTEM.username
            }
            // SYSTEM 键不经主数据解析
            port.calls shouldBe 0
        }

        test("Resolved 回填——规范快照入上下文（username 规范键出口）") {
            run(
                FixedProvider(FixedPort(ActorResolutionOutcome.Resolved(ActorSnapshot(username = "w-p01", orgId = "D1")))),
                "w-p01",
            ) { _, _ ->
                ActorContext.get()?.orgId shouldBe "D1"
            }
        }

        test("NotFound 40102——同构错误信封就地写线并终止链") {
            assertReject(ActorResolutionOutcome.NotFound, 40102, "ghost")
        }

        test("Resigned 40103——离职透传即时拒绝") {
            assertReject(ActorResolutionOutcome.Resigned, 40103, "w-resigned")
        }

        test("端口缺位裸透传——供给域未装配保持最小载体行为（不校验不拒绝）") {
            var passed = false
            run(NullProvider(), "anyone") { _, _ ->
                passed = true
                // 裸透传档仅外层最小载体装配（本测试单 filter 不含外层）
                ActorContext.get().shouldBeNull()
            }
            passed shouldBe true
        }
    })

private class FixedPort(
    private val outcome: ActorResolutionOutcome,
) : ActorResolutionPort {
    var calls = 0
        private set

    override fun resolve(actorId: String): ActorResolutionOutcome {
        calls += 1
        return outcome
    }
}

private class NullProvider : ObjectProvider<ActorResolutionPort> {
    override fun getIfAvailable(): ActorResolutionPort? = null
}

private class FixedProvider(
    private val port: ActorResolutionPort,
) : ObjectProvider<ActorResolutionPort> {
    override fun getIfAvailable(): ActorResolutionPort = port
}
