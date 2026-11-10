package dev.yidafu.kortex.common.actor

/**
 * 操作人快照（事件信封/审计/写接管上下文共用的快照载体，语义照搬原仓 common.actor.ActorSnapshot；
 * Kortex2 最小面 = 身份投影，平台访问角色集随人员组织域 W 批补齐）。
 *
 * [tenantId] 租户透传值（D4）：仅表结构预留 + 透传存列，不做任何按租户过滤（无隔离查询语义）。
 */
data class ActorSnapshot(
    val username: String,
    val personId: String? = null,
    val name: String? = null,
    val tenantId: String = DEFAULT_TENANT_ID,
) {
    companion object {
        const val DEFAULT_TENANT_ID = "DEFAULT"

        /** 平台统一身份头（runtime.yaml ActorId 参数；auth 面落码前的最小身份载体） */
        const val ACTOR_HEADER = "X-Actor-Id"
    }
}
