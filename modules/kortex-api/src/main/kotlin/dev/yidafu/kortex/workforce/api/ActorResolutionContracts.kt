package dev.yidafu.kortex.workforce.api

import dev.yidafu.kortex.common.actor.ActorSnapshot

/*
 * 操作人主数据解析契约（D3 最小集，人员组织域核心设计 §2.4.4/§2.4.7）：X-Actor-Id 双标识解析
 * （username 优先 → person_id 回落，纯数字 username 防错人 U2-6）；NotFound → 40102 / Resigned → 40103
 * （码值在 kortex-common actor 横切面声明——common 不能反向依赖本模块，映射经 common 侧
 * ActorResolutionPort 承接，§2.6）。消费方 = kortex-common actor 过滤器 + app 装配层。
 */

/** resolve 出口三态（§2.4.7；NotFound/Resigned 为解析结果值入缓存防穿透，不是 null） */
sealed interface ActorResolution {
    /** 主数据查无此人 → 拦截器映射 40102（ACTOR_NOT_FOUND） */
    data object NotFound : ActorResolution

    /** 已离职（RESIGNED 终态）→ 拦截器映射 40103（ACTOR_RESIGNED，透传即时拒绝） */
    data object Resigned : ActorResolution

    /** 解析通过：snapshot.username = 规范键出口（D23）；orgId = 主属 org_key；roles 恒空集（D24 平台身份组装位） */
    data class ResolvedActor(
        val snapshot: ActorSnapshot,
    ) : ActorResolution
}

/** 操作人解析契约：actorId 兼容 username 或 person_id；出口恒 ActorSnapshot.username */
interface ActorResolutionService {
    fun resolve(actorId: String): ActorResolution
}
