package dev.yidafu.kortex.audit.api

/*
 * 审计员判定端口（审计域核心设计 §2-7 / §2-10 端口表——kortex-api 手写契约包，域间零依赖）。
 *
 * 数据视角 AUDITOR_FULL 的主体判定单点：实现由装配层绑定人员组织域角色面（D24 auditor 平台角色；
 * ADMIN 隐含全量，判定本体在绑定侧）；缺位 bean → 审计域域内缺省实现恒 false = PARTICIPANT
 * （安全缺省窄面，§2-1-5）。ActorContext 缺失（异步路径）按非审计员收敛——绑定侧实现自理。
 * 消费方 = 审计域查询面（page/get/trace/时间线/导出取数）与导出任务可见性（创建人 ∪ 审计员）。
 */
interface AuditRolePort {
    /** 当前主体是否审计员（true → AUDITOR_FULL 全量视角） */
    fun isAuditor(): Boolean
}
