package dev.yidafu.kortex.flow.web

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.DenyReason
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes

/** HTTP 运维口只从服务端人员角色供给方判断管理员资格。 */
fun interface FlowOperationsAccess {
    fun isAdministrator(username: String): Boolean
}

/** Web 请求不得借用保留给调度、回调等内部调用的系统主体。 */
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

internal fun FlowOperationsAccess.requireAdministrator(actor: String) {
    if (!isAdministrator(actor)) {
        throw KortexException(
            FlowErrorCodes.OPERATION_NOT_ALLOWED,
            "该操作仅限流程管理员",
            listOf(FieldIssue("denyReason", DenyReason.IDENTITY.name)),
        )
    }
}
