package dev.yidafu.kortex.common.actor

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException

/**
 * 当前登录用户（外部身份提供方登录态的语义投影，2026-12-08 公司登录态接入批）。
 *
 * 与 [ActorSnapshot] 的分工：本类型是**身份提供方口径的完整人**（工号/手机/超管/应用编码……），
 * [ActorSnapshot] 是**平台口径的最小操作人载体**（审计与写接管只需 username/personId/name/orgId/tenantId）。
 * 登录态装配时两者同源回填，业务侧按需选择读面——落审计/写接管列用 `ActorContext`，
 * 需要身份提供方字段（如工号、超管判定）走 [CurrentUserPort]。
 *
 * 边界纪律：字段集是**语义投影**而非上游镜像——上游多余字段不进端口（按需在此扩列），
 * 且恒不含任何凭据（上游用户对象带 `password` 字段，本类型刻意不声明；日志只允许打 username）。
 */
data class LoginUser(
    /** 身份提供方的用户主键（回填 [ActorSnapshot.personId] 的字符串形态） */
    val userId: Long,
    /** 登录名（回填 [ActorSnapshot.username]，审计 create_by/update_by 的唯一来源） */
    val username: String,
    /** 姓名（展示面，回填 [ActorSnapshot.name]） */
    val name: String? = null,
    /** 工号（业务侧经办人工号列的取数面） */
    val jobNumber: String? = null,
    val phoneNumber: String? = null,
    val email: String? = null,
    val avatarUrl: String? = null,
    /**
     * 租户标识（D4 口径：仅透传存列，不做按租户过滤；回填 [ActorSnapshot.tenantId] 的字符串形态）。
     * 身份提供方口径下登录用户恒有租户，但端口不猜值——缺位即 null，由回填侧回落
     * [ActorSnapshot.DEFAULT_TENANT_ID]。
     */
    val tenantId: Long? = null,
    /** 租户类型（身份提供方口径，平台不解释语义） */
    val tenantType: Int? = null,
    /** 当前应用编码（多应用面隔离的取数面，本批只透传不判定） */
    val clientCode: String? = null,
    /** 是否超级管理员（本批只透传，权限判定未立项） */
    val superAdmin: Boolean = false,
    /** 账号类型（身份提供方词表：个人账号 / openapi 账号……平台不解释语义） */
    val accountType: Int? = null,
)

/**
 * 当前登录用户读端口（2026-12-08 公司登录态接入批；关键裁定 · 内网接入面）。
 *
 * 落点与边界：契约在 `kortex-common.actor`（与 [ActorContext] / [ActorSnapshot] / [ActorResolutionPort]
 * 同处平台身份横切面），实现只装 UWOC 接入面模块 `uwoc-intranet`（`intranet.auth.CurrentUserAdapter`，
 * 2026-12-08 落点修订：公司接入代码不入装配根）。
 * 域模块与 `uwoc-*` 只依赖本端口——身份提供方的用户类型（公司 `UserLoginVO` 等）止步于适配器，
 * 不外溢进端口签名，否则业务模块被迫依赖公司 jar，替换边界即破。
 *
 * 线程边界（硬口径）：**只在请求线程可用**（实现经请求上下文取数）。非请求线程（调度 / 出箱消费 /
 * 异步分派）拿不到登录态，[current] 恒 null——异步链路取操作人请用 [ActorContext]
 * （[dev.yidafu.kortex.common.actor.ActorContext] 由 `DispatchExecutor` 一类的上下文装饰器透传，
 * 机器线程按 R5 显式装配 `sys:*` 主体）。
 *
 * 失败语义（与 `kortex-api` 的 `intake.api.ExternalDictPort` 同纪律，链接不在此处挂——common 不依赖 api）：
 * **「取不到」不得冒充「未登录」**。无登录态（缺头 / 缺令牌）正常返回 null；身份提供方不可达 / 超时 /
 * 业务码非成功抛 [dev.yidafu.kortex.common.api.KortexException]` UPSTREAM_UNAVAILABLE`（50301 → HTTP 503）。
 * 端口不藏缓存、不做主数据存在性校验（主数据校验档仍是 [ActorResolutionPort] 的职责）。
 */
interface CurrentUserPort {
    /** 当前登录用户；无登录态 / 非请求线程 = null（匿名，由调用方或 [require] 决定拒绝口径） */
    fun current(): LoginUser?

    /** 当前登录用户；无登录态即 40101（与 [ActorContext.require] 同码同义——端点侧缺失拒绝） */
    fun require(): LoginUser = current() ?: throw KortexException(ErrorCodes.UNAUTHORIZED, "缺少登录态")
}
