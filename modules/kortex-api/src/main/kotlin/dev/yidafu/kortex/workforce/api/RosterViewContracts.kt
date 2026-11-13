package dev.yidafu.kortex.workforce.api

import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate

/*
 * 班表/负载供给契约（人员组织域核心设计 §2.4.4 端口表——签名逐方法照原仓 RosterViewContracts.kt:80-111，
 * 时间载体换轨 kotlinx.datetime；dateType/slotType 缺位供给期返回 null〔排班域接管前 SLA 域回落内置日历〕，
 * onDuty 缺位返回空集、dutySequence 恒 null）。物理落 kortex-api 手写契约包。
 */

/** 日期类型（节假日日历 > 星期判定；缺位供给 null → 消费方回落周一~五内置日历） */
enum class DateType { WORKDAY, REST, HOLIDAY, ADJUSTED_WORKDAY }

/** 时段类型（工作时间窗口内 = WORK_SLOT，补集 = DUTY_SLOT；缺位供给 null） */
enum class SlotType { WORK_SLOT, DUTY_SLOT }

/** 值班角色槽位类别（值班视图只取 LEADER/PRIMARY/BACKUP 三类） */
enum class DutySlotKind { LEADER, PRIMARY, BACKUP }

/** 有序角色槽位序列成员（D32：slotCode × kind × 被安排者 × 同槽位顺位） */
data class DutySlot(
    val slotCode: String,
    val kind: DutySlotKind,
    val personId: Long,
    val username: String,
    val name: String,
    val seq: Int,
)

/**
 * 值班视图结果（D32 重建形）：日期类型 + 时段类型 + **有序角色槽位序列**（kind 权重
 * LEADER → PRIMARY → BACKUP 与 seq 升序）；无安排（含班表停用、周期未发布）返回 null → 调用方走兜底。
 */
data class DutySequenceView(
    val rosterKey: String,
    val dateType: DateType,
    val slotType: SlotType,
    val slots: List<DutySlot>,
)

/**
 * 班表两视图契约（**缺位供给契约**——实现 = 本域 RosterViewStub：onDuty 恒空集 / dutySequence 恒 null /
 * dateType·slotType 恒 null；排班值班域 RS1/RS6 落地时装配层 bean 切换接管，接口签名不变——
 * 排班值班域核心设计 §2.1/§3.1，分派域 DUTY 兜底级与 SLA 域业务日历的缺位降级语义由本形承载）。
 */
interface RosterViewApi {
    /** 排班视图（当班判定）：返回 personIds 中在 moment 当班者集合（缺位供给 = 空集） */
    fun onDuty(
        moment: Instant,
        personIds: Collection<Long>,
        slotCodes: Set<String> = emptySet(),
    ): Set<Long>

    /** 值班视图：时刻 + 作用域三选一（rosterKey > orgKey > regionChain）→ 有序槽位序列（缺位供给 = null） */
    fun dutySequence(
        moment: Instant,
        rosterKey: String? = null,
        orgKey: String? = null,
        regionChain: List<String> = emptyList(),
    ): DutySequenceView?

    /** 日期类型（kx:dateType 表达式函数数据源；缺位供给 null → 回落周一~五） */
    fun dateType(date: LocalDate): DateType?

    /** 时段类型（kx:slotType 数据源；缺位供给 null） */
    fun slotType(moment: Instant): SlotType?
}

/**
 * 负载快照视图（D31 五口径）：inFlight = signed + candidate × 折算系数（派生列，写侧重算）；
 * delegated/subtask 为「含委派」「含会签子任务」两独立口径加项。
 */
data class WorkloadSnapshotView(
    val personId: Long,
    val inFlightCount: Int,
    val signedCount: Int,
    val candidateCount: Int,
    val delegatedCount: Int,
    val subtaskCount: Int,
    val lastUpdated: Instant,
)

/**
 * 负载查询契约（分派域 CAPACITY〔起步停用行〕+ 统计域 WorkloadPort 消费）：
 * 无快照者不出现于结果（不落假 0——「无快照 = 不参与容量比较」降级语义的读面承载）。
 */
interface WorkloadApi {
    fun snapshots(personIds: Collection<Long>): Map<Long, WorkloadSnapshotView>
}
