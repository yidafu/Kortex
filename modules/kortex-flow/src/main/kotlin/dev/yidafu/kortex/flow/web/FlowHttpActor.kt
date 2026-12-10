package dev.yidafu.kortex.flow.web

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException

/**
 * HTTP 面身份提取单源：解析成 username 交给守卫（管理员闸见内核授权端口
 * `core.kernel.ports.FlowOperationsAccess`——本层只回答「这条命令是谁发的」）。
 * Web 请求不得借用保留给调度、回调等内部调用的系统主体。
 */
internal fun requireHumanFlowActor(): String {
    val actor = ActorContext.require()
    if (actor.username == ActorContext.SYSTEM_ACTOR_KEY ||
        actor.username.startsWith("sys:") ||
        actor.source == ActorContext.SOURCE_SYSTEM
    ) {
        throw KortexException(ErrorCodes.UNAUTHORIZED, "流程操作需要人工主体")
    }
    return actor.username
}
