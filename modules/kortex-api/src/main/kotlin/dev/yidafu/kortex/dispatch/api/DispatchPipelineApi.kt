package dev.yidafu.kortex.dispatch.api

import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject

/*
 * 分派管道进程内唯一入口与触发/产出契约（分派域核心设计 §2.1/§2.4.6；承原仓
 * DispatchPipelineApi 同名同语义——触发收口 v0.22：调用方编排层组装直调，本域不订阅引擎事件）。
 * 失败语义：管道全程 try/catch 兜底收口——不向命令事务传播、不回滚任务创建（PRD 硬约束 3）。
 */

/** 触发类型有效集（K2 收窄集：去废止值 PROCESS_STARTED/BEFORE_TASK_COMPLETE 与 AI 面三值，§1.2-8） */
enum class DispatchTriggerType {
    TASK_CREATED,
    MANUAL_REDISPATCH,
    DUTY_HANDOVER,
    ORG_CHANGED,
    FIELD_CHANGED,
    ESCALATION,

    /** R11 工单族四值（第 9 步不走任务写回，§2.4.1 R11 段） */
    WO_CREATED,
    WO_MANUAL_DISPATCH,
    WO_TRANSFER,
    WO_ESCALATION,
}

/** 是否工单族触发（⑥a 任务写回不发生——结果经 WorkOrderDispatchPort 交工单执行器落主表） */
fun DispatchTriggerType.isWorkOrderFamily(): Boolean =
    this in
        setOf(
            DispatchTriggerType.WO_CREATED,
            DispatchTriggerType.WO_MANUAL_DISPATCH,
            DispatchTriggerType.WO_TRANSFER,
            DispatchTriggerType.WO_ESCALATION,
        )

/** 降级框架标记（F-M06-25：超时/异常/低置信度/不可用四场景，DispatchGuard 拦截产物） */
enum class AbnormalKind { TIMEOUT, ERROR, LOW_CONFIDENCE, UNAVAILABLE }

data class AbnormalMark(
    val kind: AbnormalKind,
    val note: String? = null,
)

/** 管道唯一入口（DispatchFacade 实现面：总预算 Future.get + cancel 守卫，§2.4.5） */
interface DispatchPipelineApi {
    fun resolve(trigger: DispatchTrigger): DispatchOutcome
}

/**
 * 分派触发（调用方编排层组装）：K2 起步 = 直连规则键调用形态（无 BindingSourcePort 绑定投影，
 * §2.1 N3）——ruleKeys 限定绑定集、ruleInputs = assembleInputs 后投影扁平面（v0.23 formSnapshot
 * 直带语义：表单投影一律触发直带——FormDataPort 已随 S1 批退役）。role = 本次解析的分派角色（D14 执行入参）。
 */
data class DispatchTrigger(
    val triggerType: DispatchTriggerType,
    /** 调用方上下文键（流程域批接入后 = 发布快照键） */
    val defKey: String,
    val processVersion: Int = 0,
    val instanceId: String,
    /** MANUAL_REDISPATCH 等任务面触发必填；实例级重解析触发为空 */
    val taskId: String? = null,
    val nodeKey: String,
    val businessKey: String? = null,
    /** 本次解析的分派角色（原按绑定条目逐角色——K2 直连形态单角色执行） */
    val role: DispatchRole = DispatchRole.HANDLER,
    val initiator: ActorSnapshot,
    val actor: ActorSnapshot = ActorSnapshot(username = "SYSTEM"),
    /** 上节点处理人快照（PREV_HANDLER_SUPERIOR 消费，随流程批供给） */
    val prevHandler: ActorSnapshot? = null,
    /** 直连规则键（缺省 = 空 → 直落 AssigneeResolver 分支） */
    val ruleKeys: List<String> = emptyList(),
    /** 规则入参投影（assembleInputs 后形态；触发直带） */
    val ruleInputs: JsonObject = JsonObject(emptyMap()),
    /** 流程变量白名单集 */
    val variables: JsonObject = JsonObject(emptyMap()),
    /** 已知坐标直带（GCJ02 归一后；空 = 地理维静默跳过） */
    val coordinate: GeoPoint? = null,
    /** 分派时刻（缺省当前时刻；沙箱虚拟时刻覆盖） */
    val dispatchTime: Instant? = null,
    /** 沙箱隔离（跳写回/落库/入箱，§2.4.1 步 9 三断言） */
    val dryRun: Boolean = false,
    /** 多人策略覆写（> 条目级 > 类型缺省推断，D14） */
    val multiPersonStrategyOverride: String? = null,
    /**
     * 触发级规则版本钉（发布快照 dispatch_refs 编译产物——精确 (ruleKey, version) 解析；
     * 钉版 DISABLED / 出生效窗 = 该 key 空缺，不回落其它版本——重发布不改在途行为）。
     * 空 = 每 key 取可解析集内最新 PUBLISHED 版本。
     */
    val ruleVersionPins: Map<String, Int> = emptyMap(),
    /**
     * 触发级兜底链（发布快照 dispatch_refs 编译产物——级别执行序，闭集 REGION/SUPERIOR/DISPATCH_CENTER）；
     * 空 = 内置固定序（NODE→REGION→DUTY→SUPERIOR→DISPATCH_CENTER，工单族与存量调用方零回归）。
     */
    val fallbackChain: List<String> = emptyList(),
    /**
     * 候选直取（任务族内核 AssignmentPort 路径）：跳 ⑥a 任务写回——候选由调用方落
     * kx_flow_task；决策行照写。预算走候选直取独立档（见 DispatchConfigSource.candidateBudgetMs）。
     */
    val candidateOnly: Boolean = false,
)

/** 分派产出（「人 + 理由 + abnormal」，§2.4.7 产出契约；决策行落库失败时 decisionId 空） */
data class DispatchOutcome(
    val decisionId: Long?,
    val candidates: List<ScoredTarget>,
    val strategyType: String = "RULE",
    val fallbackLevel: String? = null,
    val fallbackReason: String? = null,
    val abnormal: AbnormalMark? = null,
    /** dryRun = 预案；执行后 = 快照（通道组合 + failures + claimedSkip） */
    val writeBack: WriteBackSnapshot? = null,
    val durationMs: Long = 0,
    /** 地理命中区域键（GRID 记录——poolKey 派生锚；非 geo 规则/未命中为空） */
    val matchedRegionKey: String? = null,
    /** 命中 GRID 步骤 mode（GRID_MEMBER / DISTRICT_CREW；进程内携带不落决策列） */
    val gridMode: String? = null,
)

/** 写回快照（OutcomeWriter 通道组合与结果；§2.3.7 WriteBackCarrier 同构） */
data class WriteBackSnapshot(
    val plan: List<String>,
    val failures: List<String> = emptyList(),
    val claimedSkip: Boolean = false,
)

/** R11 工单族出口（⑥a 任务写回不发生——工单执行器落 kx_work_order 主表，§2.4.7） */
data class WorkOrderDispatchOutcome(
    val decisionId: Long?,
    /** 指派形态填充位（§2.4-4 指派列）；管道主通道产物恒候选集 */
    val assigneeKey: String?,
    /** §2.4.8⑦ 派生；缺位置空 → 执行器落兜底池 + 注记 */
    val poolKey: String?,
    val candidates: List<ScoredTarget>,
    val degraded: Boolean,
    val fallbackLevel: String?,
)
