package dev.yidafu.kortex.sla.api

import java.time.Instant

/*
 * SLA 域手写跨域契约包（kortex-api——表单域 FormDataWriteHandler 先例：跨域端口接口落 api，
 * 实现一律消费域/装配层注入，域间零编译依赖）。时间载体 = ISO-8601 字符串（与 runtime.api
 * SlaDocumentClockPort 同口径——OffsetDateTime.toString 形，消费侧 parse 还原）。
 */

/**
 * 单据维度读端口（表单运行态实现——§7-15 裁定②：页内批装 live 现值语义保真，对齐原仓 D40
 * listByBusinessKeys 批查形）。权威列均在 kx_work_order 主表（R4），SLA 域禁直读。
 * 缺位（kortex-sla 独立运行期）= ③B DURATION 分支降级跳过（预滤上界仍在，权威判定随接线批生效）。
 */
interface SlaDocumentReadPort {
    /** 批量单据维度值（按 businessKey；查无 = 不入 map——调用方缺值降级跳过该行） */
    fun byBusinessKeys(businessKeys: Collection<String>): Map<String, DocumentDimensions>
}

/** 单据维度值投影（startedAt = DURATION 起算锚〔主表 started_at〕；startedBy/handler = 升级目标相对人锚随 S4；title = 催办载荷随 S3） */
data class DocumentDimensions(
    val startedAt: String? = null,
    val startedBy: String? = null,
    val handlerActor: String? = null,
    val title: String? = null,
)

/**
 * SLA 策略资产存在性端口（发布期存在性闸——表单域发布校验 #15 消费端，kortex-sla 生产端；
 * 域间零编译依赖，承本文件同款手写契约口径）。声明源 = kx_form_def.publish_config 的
 * slaKey / escalationKey（PublishConfigView C4 并入面）；资产权威 = kx_sla_policy /
 * kx_escalation_policy 注册表。存在性闸非可用性闸——停用行在注册表即在场（停用缺位退化由
 * 运行期 resolveEnabled 承接）。消费侧端口 bean 缺位 = 声明键 fail-closed（发布面不静默放行）。
 */
interface SlaPolicyExistencePort {
    /** 声明键集内不在策略注册表的键（全部在场 = 空集；只读短事务自持，可并入调用方事务） */
    fun missingSlaKeys(keys: Collection<String>): Set<String>

    /** 声明键集内不在升级链注册表的键（全部在场 = 空集；只读短事务自持，可并入调用方事务） */
    fun missingEscalationKeys(keys: Collection<String>): Set<String>
}

/**
 * 催办接收人解析端口（S3 人工催办——§2.5.4 端口表；缺省实现 = 分派决策行 final_assignee_keys
 * 回查适配器〔app 装配层〕∪ 内置回退语义：解析空回退工单 handler_actor）。
 * 异常/空回退由适配器自持（催办触达不空）；返回键集 = 接收人 actor 键并集（去重）。
 */
interface UrgeRecipientPort {
    fun resolve(businessKey: String): List<String>
}

/** 升级链档位单据动作执行结果（S4 DOC 轮动作面——§2.5.3 动作表 TierOutcome 收口形） */
sealed interface SlaActionOutcome {
    /** 动作已执行（targets = 生效目标；detail = 注记） */
    data class Success(
        val targets: List<String>,
        val detail: String? = null,
    ) : SlaActionOutcome

    /** 前置不满足（已签收不自动改派 / 目标缺位——SKIPPED 落执行记录，消耗幂等） */
    data class Skipped(
        val reason: String,
    ) : SlaActionOutcome
}

/**
 * 升级链档位单据动作端口（S4 DOC 轮——工单族 WO_ESCALATION 执行器命令面收敛单端口；
 * §2.5.4 端口表 DocumentPriorityPort 行〔CHANGE_PRIORITY 写回，R18 整改端口化〕并入本接口）。
 * 实现 = 表单运行态（app 装配桥直调工单执行器命令——分派域设计「SLA 域直调工单执行器命令 /
 * 端口」行）；端口缺位 = 档位 SKIPPED 降级注记（域独立运行降级谱）。
 * [actor] = 动作署名（sys:sla-escalation）。
 */
interface SlaDocumentActionPort {
    /**
     * AUTO_ASSIGN：派单应用（触发 = WO_ESCALATION 管道解析 → 工单执行器落 handler/pool）。
     * 已签收（有 handler / 已过待派态）= Skipped 不自动改派；管道空结果 = Success「未分配进池」
     * 不落 assignee（§2.5.3 动作表）。
     */
    fun autoAssign(
        businessKey: String,
        actor: String,
    ): SlaActionOutcome

    /** RECALL_REDISPATCH：重走分派管道刷新候选（决策行留痕），不落 assignee */
    fun recallRedispatch(
        businessKey: String,
        actor: String,
    ): SlaActionOutcome

    /** CHANGE_PRIORITY：优先级写回（actionParams.priority 由执行器校验缺省 URGENT / ≤16） */
    fun changePriority(
        businessKey: String,
        priority: String,
        actor: String,
    ): SlaActionOutcome
}

/** 任务生命周期事件域契约（S6 TTO——§2.5.6 sealed interface；供给 = 流程域任务命令经平台 outbox
 *  发布〔§7-12 联裁〕，app 装配桥转换后直调本端口；缺位 = TTO 时钟缺位降级，仅 TTR 主时钟不受影响） */
sealed interface TaskLifecycleEvent {
    /**
     * 任务创建进入待签收（起算候选——[claimed] = 创建即指派复核：true 不起算〔从未进入待签收〕；
     * 加签协作子任务不起算由供给面过滤）。[slaKey] = 单据绑定策略键（供给面自带——SLA 域禁直读
     * 单据面）；null = 无 SLA 不起算。
     */
    data class Created(
        val taskId: String,
        val businessKey: String,
        val instanceId: String,
        val nodeKey: String?,
        val claimed: Boolean,
        val startedAt: Instant,
        val slaKey: String?,
    ) : TaskLifecycleEvent

    /** 签收（signed_at 置位锚） */
    data class Claimed(
        val taskId: String,
        val signedAt: Instant,
    ) : TaskLifecycleEvent

    /** 任务完成（止表） */
    data class Completed(
        val taskId: String,
    ) : TaskLifecycleEvent

    /** 任务取消族（驳回作用域取消 / 终止 / 迁移取消——RUNNING 行止表） */
    data class Cancelled(
        val taskId: String,
    ) : TaskLifecycleEvent
}

/** 任务生命周期事件入口（S6 TTO 起算/止表/暂停折算消费缝——供给面〔流程域 outbox 事件桥〕直调） */
interface TaskLifecycleEventPort {
    fun onEvent(event: TaskLifecycleEvent)
}

/** 任务面查询端口（S6 ④ 段止表兜底——RUNNING 行 ∖ 活动任务集差集 + 活体复查；缺位 = 兜底跳过） */
interface TaskQueryPort {
    /** 活动任务集分页（供止表兜底差集比对；批 200×50 上限由调用方钳制） */
    fun activeTasks(
        page: Int,
        size: Int,
    ): List<String>

    /** 单任务复核（活体复查付费一次——防快照窗口竞态误止表）；任务消亡 = null */
    fun getTask(taskId: String): TaskRef?
}

/** 任务引用（TaskSnapshot 同构窄投影——活体复查在场判定锚） */
data class TaskRef(
    val taskId: String,
    val assignee: String?,
)
