package dev.yidafu.kortex.sla.infra

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/*
 * SLA 域配置单点（§2.8 全键——缺省值内置常量对齐原仓：60min 提前量 / 09:00-18:00 窗口 /
 * 200 扫描批 / 每分钟 cron；低频配置重启生效——分派域 §2.8 同款先例）。
 * @Value 挂点 = @ConfigurationProperties 动态档的最小面（WorkforceProperties 先例——
 * §6-11 收口单点 = 本类集中，键名 kortex.sla.* 前缀为 Kortex2 收口差异、参数值与缺省逐条不变）。
 * M12 平台配置表不建（§2.8 注记④）。
 */
@Suppress("LongParameterList") // 配置键单点（§2.8 全键）——键面即参数面，@Value 挂点逐键显式（WorkforceProperties 先例）
@Component
class SlaProperties(
    /** 截止催办提前量（分钟）——① 段扫描窗口 [now, now+lead) */
    @Value("\${kortex.sla.urge.lead-minutes:60}") val urgeLeadMinutes: Int,
    /** 人工催办频控窗口（分钟，同单据同接收人——§2.8；原仓 runtime.urge.min-interval-minutes 缺省 240） */
    @Value("\${kortex.sla.urge.min-interval-minutes:240}") val urgeMinIntervalMinutes: Int,
    /** 工作窗口（HH:mm-HH:mm 多段逗号分隔；任一段非法整体回退缺省——BusinessCalendar.parseWindows） */
    @Value("\${kortex.sla.calendar:09:00-18:00}") val calendarSpec: String,
    /** 扫描批大小（游标页大小；页上限 50 页 = 常量非配置键——§2.5.7-④） */
    @Value("\${kortex.sla.scan.batch-size:200}") val scanBatchSize: Int,
    /** 扫描总开关（false = Job 空转——测试直调 scanOnce 断言口径） */
    @Value("\${kortex.sla.scan.enabled:true}") val scanEnabled: Boolean,
    /** 升级链档位间隔下界（分钟）——链级 min_gap_minutes 覆盖（§2.8；原仓 escalation.min-gap 缺省 15） */
    @Value("\${kortex.sla.escalation.min-gap-minutes:15}") val escalationMinGapMinutes: Int,
    /** 重复提醒间隔缺省（分钟）——提醒/通知类三级缺省末级（§2.8；原仓 escalation.repeat-interval 缺省 240） */
    @Value("\${kortex.sla.escalation.repeat-interval-minutes:240}") val escalationRepeatIntervalMinutes: Int,
    /** 升级链单轮动作预算（超出停止本轮下轮继续——§2.8；原仓 escalation.batch-budget 缺省 200） */
    @Value("\${kortex.sla.escalation.batch-budget:200}") val escalationBatchBudget: Int,
    /** TTO 缺省时长（策略 DURATION 缺 duration 时回落——§2.8；原仓 sla.tto.default PT2H） */
    @Value("\${kortex.sla.tto.default:PT2H}") val ttoDefaultDuration: String,
)
