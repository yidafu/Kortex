package dev.yidafu.kortex.intake.api

import dev.yidafu.kortex.common.api.ErrorCode

/*
 * 公司人力体系外部读端口（hzwaterit 人力管理批，2026-12-08 裁定「实时代理 base-service，不建本地表」）。
 *
 * 为什么是端口而不是 Feign：出站依赖（Spring Cloud / OpenFeign / 公司 jar）按分层裁定只允许出现在
 * `kortex-app` 装配根，业务模块（含 `uwoc-workforce`）编译面白名单 = kortex-api / kortex-common，
 * 故部门·人员·角色的取数能力以本手写端口供给，实现（`UserClient` + 自写部门 / 角色 Feign 接口 +
 * 公司 `Result` 解信封）落装配根，形态与外部字典读端口同族同目录。
 *
 * 语义纪律（实现方必须遵守，消费方据此定契约）：
 * ① 上游不可达 / 超时 / 业务码非成功 ⇒ 抛 `KortexException(WorkforceUpstreamErrorCodes.UPSTREAM_UNAVAILABLE)`
 *    ——**不得**返回空集合冒充「查无数据」（空集是权威答案「该部门无人」，与「查不到」语义相反）；
 * ② 「查无此人」是权威答案 ⇒ 返回 null / 空集，不抛；上游以业务码 404 回答的「查无此人」同归本档；
 * ②b 本服务没带身份 / 没配租户（上游以 401 拒绝）⇒ 抛 [WorkforceUpstreamErrorCodes.UPSTREAM_IDENTITY_MISSING]
 *    ——这是**我方部署缺项**，与「这次取不到上游」不是同一件事，运维处置动作完全不同（配租户 vs 查网络）；
 * ③ 上游人员状态字典的归一三分（2026-12-11 业务裁定）：**缺值（上游根本没投状态列）⇒ `ACTIVE`**，
 *    显式离职 / 禁用 ⇒ `DISABLED`，**给了词表外的非空原值 ⇒ `UNKNOWN` + 实现方 WARN**。「没给」与
 *    「给了一个不认识的明确值」不是同一件事：前者按默认可派处理，后者是上游改了字典、必须让人看见；
 * ④ 本端口不承诺一致性快照：多次调用可跨上游变更窗口（消费方缓存 TTL 60s 兜底）。
 */

/** 上游部门状态闭集（ENABLED ⇄ DISABLED 可逆；上游词表未识别时由实现方按 DISABLED 归一并 WARN） */
enum class ExternalDeptStatus { ENABLED, DISABLED }

/** 上游人员状态归一闭集（DISABLED = 停用/离职终态；UNKNOWN = 上游给了词表外的明确值——消费方不得当在职放行） */
enum class ExternalUserStatus { ACTIVE, DISABLED, UNKNOWN }

/**
 * 上游部门节点种类（公司 / 部门 / 班组）。
 *
 * 上游 `department.type` 是 1.3.0 起有的显式列（1 公司 / 2 部门 / 3 班组，另有同名数据字典项），
 * 部门树 VO 直接带这个整型 ⇒ 班组（CREW）层级自此可判，不再靠「根 = 公司、其余 = 部门」的猜测。
 * 可空是刻意的：上游老数据或词表外取值时实现方给 null，由消费侧回落启发式，**不得**硬判成某一种。
 */
enum class ExternalDeptKind { COMPANY, DEPT, CREW }

/** 部门节点投影（上游部门树拍平后的单节点；parentId=null = 根节点） */
data class ExternalDept(
    val id: Long,
    val name: String,
    val parentId: Long?,
    val sortOrder: Int = 0,
    val status: ExternalDeptStatus = ExternalDeptStatus.ENABLED,
    /** 部门负责人（上游有则填——OrgSuperiorResolver / DEPT 可见域数据源；上游无该面 = null） */
    val leaderUserId: Long? = null,
    /** 节点种类（上游 `type` 归一；上游缺列或词表外 = null ⇒ 消费侧回落层级启发式） */
    val nodeType: ExternalDeptKind? = null,
)

/** 人员投影（上游 UserBasicsVO 的必要子集——上游 VO 类型止步于实现方，不外溢进端口签名） */
data class ExternalUser(
    val userId: Long,
    val username: String,
    val name: String,
    val status: ExternalUserStatus,
    /** 工号（上游 jobNumber——人员档案展示面） */
    val employeeNo: String? = null,
    val email: String? = null,
    val mobile: String? = null,
    /** 归属部门集（首个 = 主属，其余 = 兼职；上游无主/兼职标记，按上游返回序） */
    val deptIds: List<Long> = emptyList(),
    val roleIds: List<Long> = emptyList(),
)

/** 角色投影（roleKey = 上游 roleKey/编码；上游无键面时实现方以 roleId 字符串兜底并 WARN） */
data class ExternalRole(
    val roleId: Long,
    val roleKey: String,
    val name: String,
    val status: ExternalDeptStatus = ExternalDeptStatus.ENABLED,
)

/** 人员分页投影（totalCount = 过滤后总数，非本页条数） */
data class ExternalUserPage(
    val items: List<ExternalUser>,
    val totalCount: Long,
)

/**
 * 公司人力体系只读面（组织树 / 部门人员 / 人员单查 / 角色圈人 / 关键字搜索）。
 *
 * 实现方注意：上游**没有**「按 username 批量取人」端点，批量面由消费方逐条解析并限并发，
 * 本端口不伪造批量方法（不提供 = 最诚实的降级面，避免实现方偷偷 N+1 打死用户中心）。
 */
interface ExternalWorkforcePort {
    /** 全量部门（拍平，含停用——调用侧按 status 过滤；单次调用得到整棵树，无分页） */
    fun listDepartments(): List<ExternalDept>

    /** 部门下人员分页（含兼职挂靠？以上游口径为准——实现方在适配器注释固化实测口径） */
    fun pageUsersByDepartment(
        deptId: Long,
        page: Int,
        size: Int,
    ): ExternalUserPage

    /** 账号精确取人（登录账号而非姓名——「查无此人」返回 null 是权威答案） */
    fun userByUsername(username: String): ExternalUser?

    /** 主键取人（personId = 上游 userId） */
    fun userById(userId: Long): ExternalUser?

    /** 工号取人（上游 jobNumber；无则 null） */
    fun userByEmployeeNo(employeeNo: String): ExternalUser?

    /** 全量角色（上游无分页面时一次取全；空集 = 权威「无角色」） */
    fun listRoles(): List<ExternalRole>

    /**
     * 角色圈人（ROLE 分派器数据源）。
     *
     * 实现方注意：上游这一面在 **SQL 侧就强制「在职 ∧ 启用」**，调用方无法关闭——
     * 所以「离职者原样返回、过滤在消费侧」的口径在本面不成立（消费侧拿到的已经是筛过的人）。
     */
    fun usersByRole(roleId: Long): List<ExternalUser>

    /** 关键字搜索（姓名 / 账号模糊——上游无该端点时实现方抛 50101 占位，不返回空集冒充「搜不到」） */
    fun searchUsers(
        keyword: String,
        page: Int,
        size: Int,
    ): ExternalUserPage
}

/** 人资上游错误码（五位 = 三位 HTTP 状态 + 段内序号；503xx 段号位已登记）*/
object WorkforceUpstreamErrorCodes {
    /** 上游人力服务不可达 / 超时 / 业务码非成功（区别于「查无此人」的 null/空集权威答案） */
    val UPSTREAM_UNAVAILABLE = ErrorCode(50301, "UPSTREAM_UNAVAILABLE")

    /**
     * 本服务没带身份或没配租户 ⇒ 上游按其租户口径拒绝（业务码 401 / 404）。
     *
     * 为什么不复用 50301：那条文案让运维去查网络与对方实例，而本码的成因在**我方部署**
     * （缺租户配置 / 非请求线程无登录态可透传），查上游实例永远查不出来。
     * HTTP 状态仍取 503——这是服务端缺陷态，不是调用方的 401（调用方压根没要求这个租户）。
     */
    val UPSTREAM_IDENTITY_MISSING = ErrorCode(50302, "UPSTREAM_IDENTITY_MISSING")
}
