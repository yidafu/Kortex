package dev.yidafu.kortex.dispatch.api

import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate

/*
 * workforce 五端口（Tier-2 契约点同名保留，D13；分派域核心设计 §2.1 P1）：物理落 kortex-api 手写
 * 契约包，dispatch 域只依赖接口；供给 = 测试 fake + dev 最小供给适配器（装配层，§6-5），真实供给
 * 随人员组织域 W 批换装。K2 形态 = username/orgKey 键面（原仓 id 键面的简化——K2 无 workforce
 * 域，人员键全仓以 username 为口径，D23）；原仓降级语义内建不变（班表缺位跳过 / 无快照不比较 /
 * 画像缺失 ACTIVE 收窄）。
 */

/** 人员状态（离职不可逆；ACTIVE 在职 / LEAVE 长期请假 / RESIGNED 离职） */
enum class PersonStatus { ACTIVE, LEAVE, RESIGNED }

/** 组织单元类型（人员组织域 §2.1；COMPANY = 兜底链终级归属公司判定） */
enum class OrgType { GROUP, COMPANY, DEPT, CREW, POSITION }

/** 组织状态 */
enum class OrgStatus { ENABLED, DISABLED }

/** 人员摘要（圈人轻量形态） */
data class PersonSummaryView(
    val username: String,
    val name: String? = null,
    val status: PersonStatus,
)

/** 组织单元视图（键面形态；leaderUsername = 负责人〔任意 org_type 可配〕；dispatchCenterActor = 兜底终级数据源） */
data class OrgUnitView(
    val orgKey: String,
    val name: String,
    val orgType: OrgType,
    val parentKey: String?,
    val status: OrgStatus,
    val leaderUsername: String? = null,
    /** 所属班组树（仅 CREW 非空，D17 单隶属唯一树） */
    val crewTreeKey: String? = null,
    /** 调度中心账号（DISPATCH_CENTER 级数据源） */
    val dispatchCenterActor: String? = null,
)

/** 人员画像视图（安全网/技能维/可服务区域/负载/当班） */
data class PersonProfileView(
    val username: String,
    val name: String? = null,
    val status: PersonStatus,
    val primaryOrgKey: String? = null,
    val roleKeys: List<String> = emptyList(),
    val skills: List<String> = emptyList(),
    val serviceRegionKeys: List<String> = emptyList(),
    val onDuty: Boolean? = null,
    /** 在办负载快照（in-flight 计数；无快照 = null 不参与比较） */
    val inFlight: Int? = null,
)

/** 组织查询（TargetExpander / ORG / CREW / SKILL / SUPERIOR / DISPATCH_CENTER 消费） */
interface OrgQueryApi {
    fun getOrgByKey(orgKey: String): OrgUnitView?

    /** 组织挂靠成员（主属 ∪ 兼职，离职排除——目标展开处置人通道） */
    fun listOrgMembers(orgKey: String): List<PersonSummaryView>

    /** 启用子树 orgKey 集（含自身；ORG 收窄「主属/兼职组织在子树内」判定源） */
    fun listSubtreeOrgKeys(orgKey: String): List<String>

    /** 归属公司解析：沿 parentKey 上溯最近 org_type=COMPANY（DISPATCH_CENTER 终级） */
    fun resolveCompany(orgKey: String): OrgUnitView?

    /** 按班组树取班组集（D17：默认启用树 + 启用班组——停用树返回空集 = 整树退出候选） */
    fun listByCrewTree(treeKey: String): List<OrgUnitView>
}

/** 人员画像（ActiveSafetyNet / SKILL / REGION_MAPPING covers / PersonDispatcher 存在性消费） */
interface PersonProfileApi {
    fun byUsername(username: String): PersonProfileView?

    /** 批量画像（不存在者不出现于结果；安全网批量一次禁 N+1） */
    fun batchByUsername(usernames: Collection<String>): List<PersonProfileView>

    /** 角色键 → 人员摘要（ROLE 生成通道；离职排除） */
    fun listByRoleKey(roleKey: String): List<PersonSummaryView>
}

/** 班表槽位（D32 有序角色槽位：kind 权重 LEADER→PRIMARY→BACKUP + seq 定序） */
data class DutySlot(
    val kind: String,
    val seq: Int,
    val username: String,
)

/** 值班视图（有序槽位序列——RosterDutyDispatcher 产出序 = DUTY_SEQUENCE 消费优先序） */
data class DutySequenceView(
    val rosterKey: String,
    val slots: List<DutySlot>,
)

/** 日期类型（节假日日历 > 星期判定；kx:dateType 数据源，D2） */
enum class DateType { WORKDAY, WEEKEND, HOLIDAY }

/** 时段类型（工作时间窗口内 = WORK_SLOT，补集 = DUTY_SLOT；kx:slotType 数据源） */
enum class SlotType { WORK_SLOT, DUTY_SLOT }

/** 班表两视图契约（ROSTER_DUTY 分派器与 DUTY 级兜底消费；缺位 = 既有跳过语义 §11-7） */
interface RosterViewApi {
    /** 排班视图（当班判定）：返回 usernames 中在 moment 当班者集合 */
    fun onDuty(
        moment: Instant,
        usernames: Collection<String>,
        slotCodes: Set<String> = emptySet(),
    ): Set<String>

    /** 值班视图：时刻 + 作用域（rosterKey > orgKey > regionChain 三选一）→ 有序槽位序列 */
    fun dutySequence(
        moment: Instant,
        rosterKey: String? = null,
        orgKey: String? = null,
        regionChain: List<String> = emptyList(),
    ): DutySequenceView?

    /** 日期类型（kx:dateType 数据源） */
    fun dateType(date: LocalDate): DateType

    /** 时段类型（kx:slotType 数据源） */
    fun slotType(moment: Instant): SlotType
}

/** 负载快照（CAPACITY 消费——起步停用行 §7-9；无快照者不出现于结果） */
interface WorkloadApi {
    fun inFlightCounts(usernames: Collection<String>): Map<String, Int>
}

/** 请假代理策略（安全网 LEAVE 替换/过滤消费）：返回 at 时刻生效代理 username，无则 null */
interface ProxyApi {
    fun findActiveProxy(
        username: String,
        at: Instant,
    ): String?
}
