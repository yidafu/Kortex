package dev.yidafu.kortex.workforce.core

import dev.yidafu.kortex.workforce.api.DateType
import dev.yidafu.kortex.workforce.api.DutySequenceView
import dev.yidafu.kortex.workforce.api.RosterViewApi
import dev.yidafu.kortex.workforce.api.SlotType
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.springframework.stereotype.Component

/*
 * 班表两视图缺位供给（人员组织域核心设计 §2.1/§2.4.5 core/RosterViewStub.kt 行；排班值班域核心设计
 * §2.1/§3.1 装配口径）：onDuty 恒空集 / dutySequence 恒 null / dateType·slotType 恒 null——消费方
 * 降级语义由契约形承载（分派 DUTY 兜底级自动跳过；SLA 回落周一~五内置日历）。排班值班域 RS1/RS6
 * 落地时 app 装配层 bean 切换接管，接口签名不变（模块整体可替换——D13 契约点）。
 */
@Component
class RosterViewStub : RosterViewApi {
    /** 当班判定缺位 = 空集（空结果参与组合 → 兜底链语义） */
    override fun onDuty(
        moment: Instant,
        personIds: Collection<Long>,
        slotCodes: Set<String>,
    ): Set<Long> = emptySet()

    /** 值班视图缺位 = null（调用方走兜底） */
    override fun dutySequence(
        moment: Instant,
        rosterKey: String?,
        orgKey: String?,
        regionChain: List<String>,
    ): DutySequenceView? = null

    /** 日期类型缺位 = null → 消费方回落周一~五内置日历 */
    override fun dateType(date: LocalDate): DateType? = null

    /** 时段类型缺位 = null */
    override fun slotType(moment: Instant): SlotType? = null
}
