package dev.yidafu.kortex.message.api

import dev.yidafu.kortex.dispatch.api.DispatchEvents

/*
 * 消息域事件常量注册表（消息通知域核心设计 §2.4.1 起步集登记表——MessageEvents 常量对象唯一
 * 登记源；§2.7 位形沿原仓 MessageContracts.kt：物理落 kortex-api message.api）。
 *
 * 登记纪律：只增不改；「注册表 ↔ 实发事件」对账断言随 N2 IT（§6-3）。批次列表示发布方接线时序
 * （常量可先行登记——发布方缺位期事件自然缺发，非注册表缺口）。dispatch.completed/cc/reassigned
 * 起步即登记（原仓 §11-10 实态缺口绿地清偿），值经 DispatchEvents 同源引用防字符串漂移。
 *
 * 不迁移行（§2.4.1 尾行，显式留痕防复活漏判——Kortex2 事件集无这些值，ALL 不含）：
 * process.terminated / instance.suspended / instance.resumed / process.rejected / process.recalled
 * （无实例域 / 无驳回撤回面——单据状态机事件族 N6+ 占位）；dispatch.changed（分派域 §2.6——
 * completed/cc/reassigned 语义分件承接）；shift.request.status.changed（调班族先裁，排班域 §2.4-2）。
 * 另：flow.* 四族词表登记随 §7-14 提案态（流程域 §7-12 联裁归一平台 outbox——本表暂不登记）。
 */
object MessageEvents {
    // ---- 表单运行态 DocumentEvents 投影（原 process.started/completed 语义位；定名随 §7-4 对账，P6.4 接线） ----
    const val DOCUMENT_CREATED = "document.created"

    /** 办结（完成时刻管控列沉淀处，表单域 §4.9） */
    const val DOCUMENT_CONCLUDED = "document.concluded"

    // ---- 分派域（D2 后即发，N2 消费；值经 DispatchEvents 同源引用——原仓 §11-10 缺口起步即闭合） ----
    const val DISPATCH_COMPLETED = DispatchEvents.COMPLETED

    /** 分派抄送（OutcomeWriter ④——CC 角色触达） */
    const val DISPATCH_CC = DispatchEvents.CC

    /** 转单 / 交接重派 / AI 改派（§2.4 用户触发点「转派」承接） */
    const val DISPATCH_REASSIGNED = DispatchEvents.REASSIGNED

    // ---- SLA 域 SlaEvents（S2/S3/S4 后即发，N2 消费） ----
    const val WO_DEADLINE_URGE = "workorder.deadline.urge"

    /** 超期落标（DeadlineScanScheduler） */
    const val WO_OVERDUE = "workorder.overdue"

    /** TTO 签收越限（双钟 D26/D27） */
    const val SLA_TTO_BREACH = "sla.tto.breach"

    /** TTR 解决越限 */
    const val SLA_TTR_BREACH = "sla.ttr.breach"

    /** 首响越限（R11——DeadlineScanScheduler ⑤ 段 markResponseBreached 命中；SLA 8b 批挂账随本批清偿，SlaEvents.RESPONSE_BREACH 同值登记） */
    const val SLA_RESPONSE_BREACH = "sla.response.breach"

    /** 升级链档位触发（payload 携档位序号/动作/目标） */
    const val ESCALATION_TIER_FIRED = "escalation.tier.fired"

    /** 人工催办（单据面催办 op，SLA §2.4；S3 后即发） */
    const val TASK_URGED = "task.urged"

    // ---- 表单运行态 ExtensionService（P6.4 接线；载荷 = resolvedApprovers / 原·新截止时间 / 审批结论） ----
    const val EXTENSION_REQUEST_PENDING = "extension.request.pending"
    const val EXTENSION_REQUEST_RESULT = "extension.request.result"

    // ---- 排班值班域 RosterEvents（排班批 RS 供给；交接重派触发时点 = 生成时点，排班域 §7-9 联裁） ----
    const val DUTY_HANDOVER_CREATED = "duty.handover.created"

    /** 以下三值仅供本域消费面（重派挂 duty.handover.created 生成时点） */
    const val DUTY_HANDOVER_SIGNED = "duty.handover.signed"
    const val DUTY_HANDOVER_REFUSED = "duty.handover.refused"
    const val DUTY_HANDOVER_OVERDUE = "duty.handover.overdue"

    /** 班表可见性（分派域消费）/ 确认拒绝提醒 */
    const val ROSTER_PERIOD_PUBLISHED = "roster.period.published"
    const val ROSTER_PERIOD_UNPUBLISHED = "roster.period.unpublished"
    const val ROSTER_ENTRY_DECLINED = "roster.entry.declined"

    // ---- 表单域 FormEvents / modeling.table（N6+ 占位 / N0 对账——登记面随批次对账启用） ----
    const val FORM_PUBLISHED = "form.published"
    const val FORM_DISABLED = "form.disabled"
    const val FORM_ENABLED = "form.enabled"
    const val FORM_WIDGET_CHANGED = "form.widget.changed"
    const val DDL_CHANGED = "ddl.changed"

    // ---- 任务生命周期族（TaskLifecycleEventPort——任务面批；节点生命周期 8 事件，§2.4.1 尾行） ----
    const val TASK_CREATED = "task.created"
    const val TASK_CLAIMED = "task.claimed"
    const val TASK_COMPLETED = "task.completed"
    const val TASK_REASSIGNED = "task.reassigned"
    const val TASK_DELEGATED = "task.delegated"

    /** 加签协作子任务创建（语义名 TASK_ADD_SIGNED 归一小写点分） */
    const val TASK_ADD_SIGNED = "task.add.signed"

    /** 任务抄送（无引擎交互，任务面入箱） */
    const val TASK_CC = "task.cc"
    const val TASK_TIMEOUT = "task.timeout"

    /** 注册表全集（N2「注册表 ↔ 实发事件」对账断言取数面，§6-3） */
    val ALL: Set<String> =
        setOf(
            DOCUMENT_CREATED,
            DOCUMENT_CONCLUDED,
            DISPATCH_COMPLETED,
            DISPATCH_CC,
            DISPATCH_REASSIGNED,
            WO_DEADLINE_URGE,
            WO_OVERDUE,
            SLA_TTO_BREACH,
            SLA_TTR_BREACH,
            SLA_RESPONSE_BREACH,
            ESCALATION_TIER_FIRED,
            TASK_URGED,
            EXTENSION_REQUEST_PENDING,
            EXTENSION_REQUEST_RESULT,
            DUTY_HANDOVER_CREATED,
            DUTY_HANDOVER_SIGNED,
            DUTY_HANDOVER_REFUSED,
            DUTY_HANDOVER_OVERDUE,
            ROSTER_PERIOD_PUBLISHED,
            ROSTER_PERIOD_UNPUBLISHED,
            ROSTER_ENTRY_DECLINED,
            FORM_PUBLISHED,
            FORM_DISABLED,
            FORM_ENABLED,
            FORM_WIDGET_CHANGED,
            DDL_CHANGED,
            TASK_CREATED,
            TASK_CLAIMED,
            TASK_COMPLETED,
            TASK_REASSIGNED,
            TASK_DELEGATED,
            TASK_ADD_SIGNED,
            TASK_CC,
            TASK_TIMEOUT,
        )
}
