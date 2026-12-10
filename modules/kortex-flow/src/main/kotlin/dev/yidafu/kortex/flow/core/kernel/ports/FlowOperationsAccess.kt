package dev.yidafu.kortex.flow.core.kernel.ports

import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.DenyReason
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes

/*
 * 运维授权端口（内核守卫端口族成员——与 KernelPorts 同族，供给方 = 装配根取服务端人员角色）。
 * 落点裁定：端口此前住 web 包，而运维操作（跳步 / 强终 / 挂起恢复 / 死信管理）的守卫要随命令面
 * 收口进内核——内核反向依赖 web 是方向倒置，故端口下沉到本包。身份提取（谁在发这条命令）仍是
 * 协议面职责，由调用侧解析成 username 后传入，本端口只答「这个人是不是流程管理员」。
 */

/** 流程运维资格判定（HTTP 与内核命令共用同一供给方，避免两套管理员口径） */
fun interface FlowOperationsAccess {
    fun isAdministrator(username: String): Boolean
}

/** 管理员闸：非管理员的操作一律 IDENTITY 拒（40965 同码——不区分「不存在」与「无权限」以外的情形） */
internal fun FlowOperationsAccess.requireAdministrator(actor: String) {
    if (!isAdministrator(actor)) {
        throw KortexException(
            FlowErrorCodes.OPERATION_NOT_ALLOWED,
            "该操作仅限流程管理员",
            listOf(FieldIssue("denyReason", DenyReason.IDENTITY.name)),
        )
    }
}
