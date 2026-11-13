package dev.yidafu.kortex.common.actor

/**
 * 操作人快照（事件信封/审计/写接管上下文共用的快照载体，语义照搬原仓 common.actor.ActorSnapshot；
 * 身份校验/主数据回填随人员组织域 W4 批补齐——orgId = 主属 org_key、source = 触发来源）。
 *
 * [tenantId] 租户透传值（D4）：仅表结构预留 + 透传存列，不做任何按租户过滤（无隔离查询语义）。
 */
data class ActorSnapshot(
    val username: String,
    val personId: String? = null,
    val name: String? = null,
    /** 主属组织 org_key（W4 双标识解析回填位，§2.6——快照展示/审计溯源用） */
    val orgId: String? = null,
    /** 触发来源（机器主体 sys:* / 系统内部触发场景标记，R5；人工请求缺省 null） */
    val source: String? = null,
    val tenantId: String = DEFAULT_TENANT_ID,
) {
    companion object {
        const val DEFAULT_TENANT_ID = "DEFAULT"

        /** 平台统一身份头（runtime.yaml ActorId 参数；auth 面落码前的最小身份载体） */
        const val ACTOR_HEADER = "X-Actor-Id"
    }
}
