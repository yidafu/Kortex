package dev.yidafu.kortex.workforce.api

import kotlinx.datetime.Instant

/*
 * 人员查询供给契约（人员组织域核心设计 §2.4.4 端口表——签名逐方法照原仓 PeopleQueryContracts.kt:84-164，
 * 时间载体换轨 kotlinx.datetime.Instant〔K2 契约时间载体裁定〕）。物理落 kortex-api 手写契约包
 * dev.yidafu.kortex.workforce.api：消费方（分派/表单运行态/统计/SLA/消息/排班各域）只依赖接口，
 * 实现由本域 WorkforceApiImpl 单类供给（D13 同名同语义，模块整体可替换）。
 *
 * 本包枚举（OrgType/OrgStatus/PersonStatus/PersonOrgRelType）与生成模型包
 * dev.yidafu.kortex.workforce.api.model 同名同值集（契约双形态——REST wire 与端口视图各自成面，
 * 值域权威 = 域内 domain/table 就近 enum，§2.3.1）。
 */

/** 组织单元类型（层级矩阵入参，§2.4.1） */
enum class OrgType { GROUP, COMPANY, DEPT, CREW, POSITION }

/** 组织/班组树状态（停用 ⇄ 启用可逆） */
enum class OrgStatus { ENABLED, DISABLED }

/** 人员状态（离职不可逆——RESIGNED 在成员查询与角色圈人面恒排除） */
enum class PersonStatus { ACTIVE, LEAVE, RESIGNED }

/** 人员-组织关系类型（主属唯一 / 兼职可多个） */
enum class PersonOrgRelType { PRIMARY, CONCURRENT }

/** 组织单元视图（消费方快照语义自持；path = 行政树物化路径，班组树层级不入 path，D17） */
data class OrgUnitView(
    val orgId: Long,
    val orgKey: String,
    val name: String,
    val orgType: OrgType,
    val parentId: Long?,
    val path: String,
    val status: OrgStatus,
    /** 组织负责人（任意 org_type 可配；OrgSuperiorResolver 主管解析数据面） */
    val leaderId: Long? = null,
    /** 所属班组树（仅 CREW 非空，D17 单隶属唯一树） */
    val crewTreeKey: String? = null,
    /** 树内上级班组（仅 CREW，与行政挂靠双轨并存） */
    val crewParentId: Long? = null,
    val sortOrder: Int = 0,
    val versionNo: Long = 0,
    /** 调度中心账号（DISPATCH_CENTER 兜底终级数据源） */
    val dispatchCenterActor: String? = null,
)

/** 人员摘要视图（圈人/快照解析的轻量形态） */
data class PersonSummaryView(
    val personId: Long,
    val username: String,
    val name: String,
    val status: PersonStatus,
)

/** 人员技能视图（SKILL 分派器/技能维过滤消费） */
data class PersonSkillView(
    val skillKey: String,
    val level: Int,
)

/**
 * 组织查询契约（分派域 ORG/CREW 分派器 + TargetExpander、统计域子树展开、表单运行态 DeptResolver〔D19〕、
 * 排班域成员展开消费——§2.4.4）。缓存键族 org:{id} / orgKey:{key} / subtree:{all|enabled}:{orgKey} /
 * crewTree:{all|enabled}:{treeKey}（TTL 60s 兜底 + 事件主动失效双保险）。
 */
interface OrgQueryApi {
    fun getOrg(orgId: Long): OrgUnitView?

    fun getOrgByKey(orgKey: String): OrgUnitView?

    /** 直亲层懒加载；parentId=null 返回根层。默认仅启用 */
    fun listChildren(
        parentId: Long?,
        includeDisabled: Boolean = false,
    ): List<OrgUnitView>

    /** 子树查询（path 前缀扫描，含自身）；默认仅启用 */
    fun listSubtree(
        orgKey: String,
        includeDisabled: Boolean = false,
    ): List<OrgUnitView>

    /** 归属公司解析：沿 parent_id 上溯 ≤64 层最近 org_type=COMPANY（DISPATCH_CENTER 终级/D19 归属部门归约） */
    fun resolveCompany(orgId: Long): OrgUnitView?

    /** 班组当前兼职成员（rel_type=CONCURRENT，成员变更即时生效；RESIGNED 排除） */
    fun listCrewMembers(crewOrgId: Long): List<PersonSummaryView>

    /**
     * 组织挂靠成员（主属 ∪ 兼职任一命中，目标展开处置人通道）；RESIGNED 排除在仓储 SQL 侧收口。
     */
    fun listOrgMembers(orgId: Long): List<PersonSummaryView>

    /** 组织挂靠成员批量版（多组织一次 IN 取全，同人多重挂靠去重；RESIGNED 排除——无 N+1） */
    fun listOrgMembersByOrgIds(orgIds: Collection<Long>): List<PersonSummaryView>

    /**
     * 按班组树取班组集（D17）：默认仅启用树 + 启用班组——**停用树返回空集即「整树退出分派候选」**；
     * includeDisabled=true 含停用树与停用班组（管理面用）。
     */
    fun listByCrewTree(
        treeKey: String,
        includeDisabled: Boolean = false,
    ): List<OrgUnitView>
}

/**
 * 人员画像契约（分派域 ACTIVE/SKILL/ROLE 分派器 + OrgSuperiorResolver、消息域外发地址、
 * 统计域主属部门批查、SLA 域升级目标消费——§2.4.4）。批量聚合无 N+1；缓存键族 resolve:{actorId}。
 */
interface PersonProfileApi {
    fun byUsername(username: String): PersonProfileView?

    /**
     * 批量画像（组织/角色/技能/区域一次聚合）；携带 [moment] 时附当班 + 负载快照——
     * 排班/负载供给缺位期 onDuty=null、workload=null（不落假 0）；不存在者不出现于结果。
     */
    fun batchProfile(
        personIds: List<Long>,
        moment: Instant? = null,
    ): List<PersonProfileView>

    /** 角色键 → 人员摘要（ROLE 分派器圈人；角色停用即排除，RESIGNED 排除） */
    fun listByRoleKey(roleKey: String): List<PersonSummaryView>

    /** username 批量反查摘要（分派管道 username→id 批转前置；不存在用户名不出现于结果） */
    fun batchByUsername(usernames: Collection<String>): List<PersonSummaryView>
}

/**
 * 人员画像视图（§2.4.4：组织/角色/技能/区域一次聚合；moment 非空时附当班 + 负载——缺位供给期
 * onDuty=null、workload=null）。消息域外发地址消费 email/mobile 快照字段。
 */
data class PersonProfileView(
    val personId: Long,
    val username: String,
    val name: String,
    val status: PersonStatus,
    val employeeNo: String? = null,
    val primaryOrgId: Long? = null,
    val concurrentOrgIds: List<Long> = emptyList(),
    val roleIds: List<Long> = emptyList(),
    val roleKeys: List<String> = emptyList(),
    val skills: List<PersonSkillView> = emptyList(),
    val homeRegionKey: String? = null,
    val serviceRegionKeys: List<String> = emptyList(),
    /** 当班状态（排班视图缺位供给期恒 null） */
    val onDuty: Boolean? = null,
    /** 邮件渠道投递地址源（消息域外发地址，§3 消费面） */
    val email: String? = null,
    /** IM 渠道辅助地址源 */
    val mobile: String? = null,
    /** 负载快照（无快照 = null 不落假 0——D31 降级口径） */
    val workload: WorkloadSnapshotView? = null,
)

/**
 * 代理查询契约（分派域 ActiveSafetyNet LEAVE 档、排班域消费）：返回 [at] 时刻生效的唯一代理
 * （同时段仅一个有效代理由排他约束保证）；代理人 RESIGNED → null（不二次替换）。
 */
interface ProxyApi {
    fun findActiveProxy(
        personId: Long,
        at: Instant,
    ): PersonSummaryView?
}

/** 执行人候选搜索单行视图（username = 人员不透明业务键，D23） */
data class PersonSearchItemView(
    val username: String,
    val name: String,
    val status: PersonStatus,
)

/** 姓名搜索分页视图（total = 过滤前匹配总数；角色过滤由消费方在窗口内自行收口） */
data class PersonSearchPageView(
    val items: List<PersonSearchItemView>,
    val total: Long,
)

/**
 * 人员姓名搜索契约（表单运行态选人/执行人候选取数面）：RESIGNED 排除在仓储 SQL 侧收口；
 * keyword 空 = 全量候选；平台角色判定不属本契约（消费方自行收口）。
 */
interface PersonSearchApi {
    fun searchByName(
        keyword: String,
        page: Int,
        size: Int,
    ): PersonSearchPageView
}
