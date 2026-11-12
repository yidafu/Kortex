package dev.yidafu.kortex.dispatch.api

import kotlinx.serialization.json.JsonObject

/*
 * 分派域邻域端口族（§2.1 端口表）：消费端口接口物理落 kortex-api，dispatch 域只依赖接口，
 * 实现一律装配层/消费域注入（模块解耦裁定——域零邻域实现可独立运行/测试/整体替换）。
 */

/** 表单运行态读面（app 装配；触发直带投影/ruleInputs 时零调用——v0.23 语义，早期主通道） */
interface FormDataPort {
    /** formRef → {main, subtables} 原值树（FORM_FIELD 映射取值回退通道） */
    fun readTree(
        formKey: String,
        formVersion: Int,
        businessKey: String,
    ): JsonObject?

    /** 坐标回退读取（D45 归一 GCJ02——触发未带坐标时管道回源） */
    fun readCoordinate(businessKey: String): GeoPoint?
}

/** 绑定集条目（未来流程域节点绑定行投影；K2 起步无供给 = 直连规则键调用形态） */
data class DispatchBindingEntry(
    val ruleKey: String,
    val role: DispatchRole,
    /** 绑定集组合方式（CASCADE / UNION / INTERSECT；combine 算法 §2.4.2） */
    val combineMode: String? = null,
    val multiPersonStrategy: String? = null,
)

/** 绑定集投影端口（原 M02 NodeRuntimeConfigApi 消费面；早期 = ObjectProvider 缺位直连规则键） */
interface BindingSourcePort {
    fun boundEntries(
        defKey: String,
        processVersion: Int,
        nodeKey: String,
        triggerType: DispatchTriggerType,
    ): List<DispatchBindingEntry>
}

/** QuickJS 沙箱求值门面（D2 单栈——condition_script / EXPRESSION 分派器共用；kortex-script 供给） */
interface ExpressionEvaluator {
    /** 求值：Boolean 结果 / 逗号分隔 username 串 / null（异常由调用面收口为空结果） */
    fun evaluate(
        script: String,
        entryFunction: String,
        variables: Map<String, Any?>,
    ): Any?

    /** 保存/发布期编译校验：通过返回 null；失败返回错误文案（进 42253 problem 列表） */
    fun compile(
        script: String,
        entryFunction: String,
    ): String?
}

/** 任务面快照（TaskAssignmentPort.getTask 复核产物；已签收守卫判定源） */
data class TaskSnapshot(
    val taskId: String,
    val instanceId: String,
    val nodeKey: String? = null,
    val assignee: String? = null,
    val candidateUsers: List<String> = emptyList(),
    val candidateGroups: List<String> = emptyList(),
) {
    /** 已签收（CLAIM 后 assignee 非空——写回守卫 addCandidatesIfUnclaimed=false 同源判定） */
    val claimed: Boolean get() = assignee != null
}

/**
 * 任务写回端口（四通道语义 1:1 映射，七方法——原 ProcessEngineFacade 消费面的引擎无关化，
 * §2.1 N5）：实现绑定 kx_flow_task（流程域用户任务表，§7-8 裁定），真实适配器随流程域任务面
 * 落码批接入。**起步 = 降级注入缺位形态**（NoOpTaskAssignmentPort：写回仅留痕、getTask 恒 null
 * ——决策日志兜底可见，可解释率口径不含）。
 */
interface TaskAssignmentPort {
    fun setVariables(
        instanceId: String,
        variables: Map<String, Any?>,
    )

    /** 原子「未签收校验 + 候选人/候选组写回」（管道唯一任务写回命令，认领模型原语）——已签收返回 false */
    fun addCandidatesIfUnclaimed(
        taskId: String,
        users: List<String>,
        groupKey: String?,
    ): Boolean

    fun addCandidateUser(
        taskId: String,
        username: String,
    )

    fun addCandidateGroup(
        taskId: String,
        groupKey: String,
    )

    /** 收口旧候选（转单/交接/离职重派）；幂等静默 */
    fun removeCandidateUser(
        taskId: String,
        username: String,
    )

    /** 指派模型原语（转单/交接班重派/AI 建议改派例外通道，§2.4-4） */
    fun setAssignee(
        taskId: String,
        username: String,
    )

    fun getTask(taskId: String): TaskSnapshot?
}

/** 分派域事件载荷（DispatchEventPublisher 传输载体；词表 [DispatchEvents]） */
data class DispatchEvent(
    val type: String,
    /** 幂等锚键集（event_id + 业务键；消费侧去重键，§2.4.5 词表列） */
    val anchors: Map<String, String> = emptyMap(),
)

/** dispatch.\* 事件词表（只增不改；发射点与幂等锚见分派域核心设计 §2.4.5 词表） */
object DispatchEvents {
    const val COMPLETED = "dispatch.completed"
    const val CC = "dispatch.cc"
    const val REASSIGNED = "dispatch.reassigned"
    const val DEGRADED = "dispatch.degraded"
    const val DECISION_CREATED = "dispatch.decision.created"
    const val GEO_REGION_CHANGED = "dispatch.geo.region.changed"
}

/**
 * 事件端口（默认 Spring 事件 afterCommit 尽力而为档；outbox 持久化档随消息域 N1 升档，
 * 端口不变）。事件丢失 = 决策表聚合权威自愈（§2.6）。
 */
interface DispatchEventPublisher {
    /** afterCommit 发布（无事务上下文即时发布） */
    fun publishAfterCommit(event: DispatchEvent)
}

/** 策略与预算配置（@ConfigurationProperties kortex.dispatch.\* 供给，§2.8；三级解析键面） */
interface DispatchConfigSource {
    /** 策略三级解析（override > 流程级 > 全局默认；K2 起步值域仅 rule） */
    fun resolveStrategy(defKey: String?): String

    /** 规则分派预算（ms；管道总预算 = 策略预算 + 解析余量 500ms，钳 ≤3s） */
    fun ruleBudgetMs(): Long

    /** 容量维总开关（false = CAPACITY 收窄步无显式 capacityLimit 时 candidates 原样） */
    fun capacityEnabled(): Boolean

    fun capacityMetric(): String

    fun capacityMaxInFlight(): Int

    fun capacityExempt(): Boolean

    /** 决策输入快照剥除键清单（命中整键连值剥除，R6 写入侧脱敏） */
    fun maskKeys(): List<String>
}

/** R11 工单族触发专用出口（本域 WorkOrderDispatchAdapter 实现，wave 2 接线；表单域 §4.11.6 契约） */
interface WorkOrderDispatchPort {
    fun resolveForWorkOrder(trigger: DispatchTrigger): WorkOrderDispatchOutcome
}
