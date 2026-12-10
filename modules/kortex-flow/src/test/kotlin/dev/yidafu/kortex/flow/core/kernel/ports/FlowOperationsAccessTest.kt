package dev.yidafu.kortex.flow.core.kernel.ports

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.DenyReason
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * 运维授权端口守卫。端口只有一个判定入参，牙全在拒绝臂：错误码、HTTP 态、文案与 denyReason
 * 明细逐项钉死——前端按 HTTP 态分流、审计按明细归类，不是「抛了异常就算过」。
 * 供给方在装配根（取服务端人员角色），此处以替身供给：端口行为与真身无关。
 */
class FlowOperationsAccessTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("管理员直通") {
            val access = FlowOperationsAccess { username -> username == "process-admin" }
            access.requireAdministrator("process-admin")
        }

        test("非管理员按 40965 拒并带 IDENTITY 明细") {
            var checked: String? = null
            val access =
                FlowOperationsAccess { username ->
                    checked = username
                    false
                }

            val e = shouldThrow<KortexException> { access.requireAdministrator("worker-1") }

            checked shouldBe "worker-1"
            e.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED
            e.httpStatus shouldBe 409
            e.message shouldBe "该操作仅限流程管理员"
            e.issues?.single()?.field shouldBe "denyReason"
            e.issues?.single()?.message shouldBe DenyReason.IDENTITY.name
        }
    })
