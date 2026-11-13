package dev.yidafu.kortex.common.actor

import dev.yidafu.kortex.common.api.ErrorCode

/*
 * 操作人主数据解析挂点（D3，人员组织域核心设计 §2.6——原仓 ActorValidator 同位形态）：
 * kortex-common 不能反向依赖 kortex-api（模块解耦裁定），actor 横切面经本 common 侧端口消费
 * 主数据解析；实现 bean 由 workforce 域供给（ActorResolutionServiceImpl 同时实现 kortex-api 侧
 * ActorResolutionService 契约——双面单实现，解析逻辑零重复）。
 */

/** actor 段平台共享错误码（§2.5.2 W4 行——4014x common 段；声明位随 W4 actor 横切面落 actor/ 包） */
object ActorErrorCodes {
    /** 操作人不存在（解析 NotFound） */
    val ACTOR_NOT_FOUND = ErrorCode(40102, "ACTOR_NOT_FOUND")

    /** 操作人已离职（RESIGNED 终态——透传即时拒绝，§2.4.2-①） */
    val ACTOR_RESIGNED = ErrorCode(40103, "ACTOR_RESIGNED")
}

/** 解析结果三态（与 kortex-api workforce.api.ActorResolution 同语义的 common 侧投影） */
sealed interface ActorResolutionOutcome {
    /** 解析通过：回填规范快照（username 规范键出口 + 主属 org_key） */
    data class Resolved(
        val snapshot: ActorSnapshot,
    ) : ActorResolutionOutcome

    /** 主数据查无此人 → 40102 */
    data object NotFound : ActorResolutionOutcome

    /** 已离职 → 40103（离职透传即时拒绝） */
    data object Resigned : ActorResolutionOutcome
}

/**
 * 操作人主数据解析端口：actorId 兼容 username 或 person_id（双标识，username 优先——D23/U2-6）；
 * SYSTEM 键豁免在过滤器侧（不经本端口）。解析结果缓存（resolve:{actorId}，TTL 60s）由实现方承载。
 */
interface ActorResolutionPort {
    fun resolve(actorId: String): ActorResolutionOutcome
}
