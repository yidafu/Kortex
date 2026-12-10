package dev.yidafu.kortex.common.actor

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs

/*
 * 登录态端口契约用例（2026-12-08 公司登录态接入批）。
 *
 * 端口在 kortex-common，故它的默认行为也在本模块自证——真实现（公司 SDK 路线）在 kortex-app，
 * 覆盖不到这里的默认方法臂；两条臂（有登录态透传 / 无登录态 40101）就是业务侧唯一依赖的语义面。
 */
class CurrentUserPortTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun user() =
            LoginUser(
                userId = 10086L,
                username = "zhangsan",
                name = "张三",
                jobNumber = "H0086",
            )

        test("require 取到登录用户时原样透传") {
            val login = user()
            val port = Fixed(login)
            port.current() shouldBeSameInstanceAs login
            port.require() shouldBeSameInstanceAs login
        }

        test("require 缺登录态时抛 40101 而不是 500") {
            val port = Fixed(null)
            port.current() shouldBe null
            val failure = shouldThrow<KortexException> { port.require() }
            failure.errorCode.code shouldBe ErrorCodes.UNAUTHORIZED.code
            failure.httpStatus shouldBe 401 // 缺登录态是客户端问题，不得冒 500
        }
    })

private class Fixed(
    private val user: LoginUser?,
) : CurrentUserPort {
    override fun current(): LoginUser? = user
}
