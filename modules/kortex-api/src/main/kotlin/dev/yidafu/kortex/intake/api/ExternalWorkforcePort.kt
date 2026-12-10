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
 * ② 「查无此人」是权威答案 ⇒ 返回 null / 空集，不抛；
 * ③ 上游字典原值（accountStatus / status 的多值词表）在本端口边界归一为 [ExternalUserStatus]，
 *    未识别值落 UNKNOWN 并由实现方 WARN——不得静默折算成在职或离职；
 * ④ 本端口不承诺一致性快照：多次调用可跨上游变更窗口（消费方缓存 TTL 60s 兜底）。
 */

/** 上游部门状态闭集（ENABLED ⇄ DISABLED 可逆；上游词表未识别时由实现方按 DISABLED 归一并 WARN） */
enum class ExternalDeptStatus { ENABLED, DISABLED }

/** 上游人员状态归一闭集（DISABLED = 停用/离职终态；UNKNOWN = 上游词表外新值——消费方不得当在职放行） */
enum class ExternalUserStatus { ACTIVE, DISABLED, UNKNOWN }

/** 部门节点投影（上游部门树拍平后的单节点；parentId=null = 根节点） */
data class ExternalDept(
    val id: Long,
    val name: String,
    val parentId: Long?,
    val sortOrder: Int = 0,
    val status: ExternalDeptStatus = ExternalDeptStatus.ENABLED,
    /** 部门负责人（上游有则填——OrgSuperiorResolver / DEPT 可见域数据源；上游无该面 = null） */
    val leaderUserId: Long? = null,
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

    /** 角色圈人（ROLE 分派器数据源；离职者由实现方原样返回，状态过滤在消费侧） */
    fun usersByRole(roleId: Long): List<ExternalUser>

    /** 关键字搜索（姓名 / 账号模糊——上游无该端点时实现方抛 50101 占位，不返回空集冒充「搜不到」） */
    fun searchUsers(
        keyword: String,
        page: Int,
        size: Int,
    ): ExternalUserPage
}

/** 人资上游不可达错误码（五位 = 三位 HTTP 状态 + 段内序号；503xx 段号位已登记）*/
object WorkforceUpstreamErrorCodes {
    /** 上游人力服务不可达 / 超时 / 业务码非成功（区别于「查无此人」的 null/空集权威答案） */
    val UPSTREAM_UNAVAILABLE = ErrorCode(50301, "UPSTREAM_UNAVAILABLE")
}
