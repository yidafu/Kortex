package dev.yidafu.kortex.workforce.org.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.workforce.api.model.ProxyUpsert
import dev.yidafu.kortex.workforce.org.core.ProxyService
import dev.yidafu.kortex.workforce.org.domain.repository.PersonRepository
import dev.yidafu.kortex.workforce.org.domain.repository.ProxyRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.ints.shouldBeExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.string.shouldContain
import kotlinx.datetime.Instant

/*
 * 代理人旧面（`/api/proxy-configs` → `kx_proxy_config`）的让位闸门用例。
 *
 * 本包在 kover 排除内，用例是为语义而写、不是为分母而写：这条闸门的失败形态不在覆盖率里，
 * 而在生产上——开闸后仍然往 `kx_proxy_config` 写，界面显示「已配委托」，分派链读的却是
 * `uwoc_workforce_proxy_config`，于是「配了不生效」且没有任何一处报错。
 *
 * 两臂各钉一侧：
 * ① 开闸 = 三条操作在**触库之前** 501，且文案给出去处（只说「未实现」会让人去查自己是不是漏配了开关）；
 * ② 关闸（缺省）= 行为逐字不变，请求照旧下沉到服务（这里以「炸在服务之下的库连接、而不是闸门」为证）。
 */
class ProxyControllerLegacyGuardTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun controller(uwocWorkforceEnabled: Boolean) =
            ProxyController(ProxyService(ProxyRepository(), PersonRepository()), uwocWorkforceEnabled)

        fun upsert() = ProxyUpsert(9L, Instant.parse("2026-01-01T00:00:00Z"), null, null)

        test("开闸态三条操作触库前 501 并指向新面") {
            val gated = controller(uwocWorkforceEnabled = true)

            val error = shouldThrow<KortexException> { gated.listProxyConfigs(1L) }
            error.errorCode.code shouldBeExactly ErrorCodes.NOT_IMPLEMENTED.code
            error.message.shouldNotBeNull().shouldContain("/api/uwoc/workforce/proxy-configs")
            error.message.shouldNotBeNull().shouldContain("kx_proxy_config")

            shouldThrow<KortexException> { gated.createProxyConfig(1L, upsert(), null) }.errorCode.code shouldBeExactly
                ErrorCodes.NOT_IMPLEMENTED.code
            shouldThrow<KortexException> { gated.updateProxyConfig(1L, upsert()) }.errorCode.code shouldBeExactly
                ErrorCodes.NOT_IMPLEMENTED.code
        }

        test("关闸态不放 501：请求照旧下沉到服务（缺省态零扰动）") {
            val legacy = controller(uwocWorkforceEnabled = false)

            val thrown = runCatching { legacy.listProxyConfigs(1L) }.exceptionOrNull()
            // 无库连接的测试上下文里它照样炸，但炸的不是闸门——(KortexException, 50101) 这一组合不得出现
            val rejectedByGate = thrown is KortexException && thrown.errorCode.code == ErrorCodes.NOT_IMPLEMENTED.code
            rejectedByGate.shouldBeFalse()
        }
    })
