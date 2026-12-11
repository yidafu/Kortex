package dev.yidafu.kortex.runtime.api

import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchOutcome
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/*
 * 运行态跨域端口族（端口清单——kortex-api 手写契约包，域间零依赖；
 * 实现一律装配层/消费域注入）。A4 落位：WorkOrderDispatchPort = stub 落池（切片 B 换真）、
 * SLA/审批/组织端口 = fake 可注入（C4/D 批换真）。
 */

/** 快照字段视图（运行态消费面投影——设计态 SnapshotField 的跨域载体） */
@Serializable
data class SnapshotFieldView(
    val fieldKey: String,
    val label: String,
    val dataType: String,
    val widget: String,
    val required: Boolean = false,
    val parentFieldKey: String? = null,
    // R15-6 块归属（渲染包裁剪——字段按 groupName 进块；缺省 null = 无归属旧形态零扰动）
    val groupName: String? = null,
    // 块内跨列数（1..块 columns；缺省 1 = 单列占位——渲染端按块列数收窄）
    val span: Int = 1,
    val dictKey: String? = null,
    val semanticRole: String? = null,
    val sensitivityLevel: String = "NONE",
    val extJson: JsonElement? = null,
)

/** 快照块视图（R15-6 渲染包结构段成员——kx_form_layout.blocks 平铺目录投影） */
@Serializable
data class SnapshotBlockView(
    val blockKey: String,
    val title: String,
    val sortNo: Int,
    // 块栏栅格列数（1/2/3；缺省 1 = 单列直排）
    val columns: Int = 1,
)

/** 字段↔列绑定视图（R6 快照成员投影） */
@Serializable
data class BindingView(
    val fieldKey: String,
    val tableName: String,
    val columnName: String,
)

/** 表单组级发布配置（接管/SLA/延期审批人规则键声明面——随发布锁定；缺省全空 = 默认通道） */
@Serializable
data class PublishConfigView(
    val dataWriteKey: String? = null,
    val dataWriteScript: String? = null,
    val dataReadKey: String? = null,
    // SLA 声明面并入（C4 S2 联动增补——同族后续并入兑现；声明键存在性校验随发布校验链，
    // 编辑器面随 C6 存储卡；escalationKey = SLA 域升级链绑定声明）
    val slaKey: String? = null,
    val escalationKey: String? = null,
    // R11-f 审批绑定声明（切片 D——：审批前置段引用面；值 = 流程定义键 defKey。
    // 设计面 approvalBound 判定单源 = 本键非空；建单分流 PENDING_APPROVAL + 引擎 START + 自动派单跳过。
    // spec 面（design.yaml publishConfig 字段）随契约批并行落，kotlinx ignoreUnknownKeys 容错先行）
    val approvalKey: String? = null,
    // 中后置审批闸声明（裁定⑤ 数组形——[{gate, approvalKey}]，扩闸位零 schema 改动；
    // 存在性校验 = 发布校验 #20 Check20GateKeys；PRE = approvalKey 特例保持原样向后兼容。
    // 缺省空 = 未声明，CLOSE/CANCEL/TRANSFER/REPORT 直通现行语义——存量类型零涟漪）
    val approvalGates: List<GateBindingView> = emptyList(),
)

/** 闸位绑定声明（发布快照冻结成员——gate 词值封闭集校验随 #20；approvalKey = 流程定义键引用） */
@Serializable
data class GateBindingView(
    val gate: String,
    val approvalKey: String,
)

/** 闸位词值封闭集字面量（kortex-api 单源；运行态域枚举 / 设计域校验同源消费）*/
object WoGateWords {
    const val PRE = "PRE"
    const val COMPLETION = "COMPLETION"
    const val TERMINATION = "TERMINATION"
    const val TRANSFER = "TRANSFER"
    const val RETURN_ORDER = "RETURN_ORDER"
    const val REPORT = "REPORT"

    val ALL = setOf(PRE, COMPLETION, TERMINATION, TRANSFER, RETURN_ORDER, REPORT)

    /** 流程定义状态字面量（发布校验「已发布」判定——kortex-flow ProcessDefRow.status 同源） */
    const val STATUS_PUBLISHED = "PUBLISHED"
}

/** 发布快照视图（运行态消费面——发布校验后冻结形态） */
@Serializable
data class PublishedSnapshot(
    val formKey: String,
    val version: Int,
    val woTypeCode: String? = null,
    val bizPrefix: String? = null,
    val fields: List<SnapshotFieldView> = emptyList(),
    // R15-6 块目录（发布快照冻结投影——渲染包结构段裁剪源；缺省空 = 桥未回填旧形态零扰动）
    val blocks: List<SnapshotBlockView> = emptyList(),
    val bindings: List<BindingView> = emptyList(),
    val tableVersions: Map<String, Int> = emptyMap(),
    val publishConfig: PublishConfigView = PublishConfigView(),
)

/** 表单快照读端口（app 装配层桥 design 域；运行态不依赖 kortex-design——模块解耦裁定） */
interface FormSnapshotApi {
    /** 最新发布快照（未发布拒绝发起——42241 语义由实现侧抛出） */
    fun publishedSnapshot(formKey: String): PublishedSnapshot

    /** 单据钉版快照（rel 链接行锚定的创建时版本；businessKey 无单 → 40490 由实现侧抛出） */
    fun snapshotOf(businessKey: String): PublishedSnapshot

    /** 单据写入专用，历史版本缺少可信发布配置时拒绝。 */
    fun snapshotForWrite(businessKey: String): PublishedSnapshot = snapshotOf(businessKey)

    /**
     * 表名反查发布快照（WB4 数据查询列集权威源 = 发布快照绑定清单 ∩
     * 字段现态；表未登记 / 已归档 / 平台表未关联发布快照 = null，消费侧 resolveCtx 404 收口）。
     * 缺省 null = 桥接实现未覆写（数据查询列集在装配层适配前不可用——挂账 app 桥接批）。
     */
    fun snapshotForTable(tableName: String): PublishedSnapshot? = null

    /**
     * 批量钉版快照（工单工作台读面批量富化——slaKey 投影列供给源；查无/解析失败键 = 不入 map）。
     * 缺省回落逐单查询（桥接实现可批化覆写——rel 批查 + 版本行按 formKey 去重装载）。
     */
    fun snapshotsOf(businessKeys: Collection<String>): Map<String, PublishedSnapshot> {
        val result = mutableMapOf<String, PublishedSnapshot>()
        for (key in businessKeys) {
            val snapshot = runCatching { snapshotOf(key) }.getOrNull() ?: continue
            result[key] = snapshot
        }
        return result
    }
}

/** 单据 rel 链接（实例-表单-版本链接——businessKey 反查发布快照锚；运行态主表权威列投影）*/
data class DocumentRelRef(
    val formKey: String,
    val formVersion: Int,
)

/**
 * 单据版本链接读端口（runtime 实现——design 侧 FormSnapshotApi 桥接适配器反查锚：snapshotOf/snapshotsOf
 * 的 businessKey→(formKey, formVersion) 解析源，域间零编译依赖经本接口）。查无单据 = null（调用方按
 * 40490 语义收口）。
 */
interface DocumentRelApi {
    fun relOf(businessKey: String): DocumentRelRef?

    /** 批量 rel（页内批装 ≤50 同形；缺省回落逐单查询） */
    fun relsOf(businessKeys: Collection<String>): Map<String, DocumentRelRef> {
        val result = mutableMapOf<String, DocumentRelRef>()
        for (key in businessKeys) {
            result[key] = relOf(key) ?: continue
        }
        return result
    }
}

/** 工单元数据读端口（wotype 前缀解析——发号前置校验：未绑定前缀拒绝发起） */
interface WoTypeApi {
    fun getPrefixByForm(formKey: String): String?
}

/**
 * R11 工单派单端口（分派域实现，跑规则管道但不写任务候选，只返回结果；
 * A4 = stub 落池：无分派配置时返回池兜底结果）。触发类型 = 工单族四值。
 */
interface WorkOrderDispatchPort {
    /** 联合发布的工单分派快照，在创建工单时锁定。 */
    fun releaseIdAtCreation(snapshot: PublishedSnapshot): String? = null

    fun resolveForWorkOrder(trigger: WorkOrderDispatchTrigger): WorkOrderDispatchOutcome
}

/** 工单族派单触发（执行器组装——dispatchHook / dispatchHookOf）*/
data class WorkOrderDispatchTrigger(
    val triggerType: DispatchTriggerType,
    val businessKey: String,
    val formKey: String,
    val woTypeCode: String?,
    /** 已知坐标直带（GCJ02 归一后；空 = 地理维静默跳过） */
    val coordinate: GeoPoint? = null,
    /** 规则入参投影（表单数据扁平投影 + 主表列；触发直带） */
    val ruleInputs: JsonObject = JsonObject(emptyMap()),
    val actor: String,
    val dispatchReleaseId: String? = null,
)

/**
 * 闸位审批启动载体（端口泛化 + 九-3 定式——kortex-runtime GateService 为唯一调用方，
 * defKey 解析职责上收调用方，流程域适配器退纯转发）。[engineKey] = 引擎键（= 引擎 businessKey /
 * 实例 id / 事件 scope.businessKey 三同值）：PRE 档 = 工单 businessKey（既有形态零回归）；
 * 中后置档 = `G::{gateId}` 合成键（uk_flow_business_key
 * 「同键一实例」语义保持且多闸位并存合法）。[businessKey] = **工单轴业务号**（与 engineKey 区分：
 * 中后置档的引擎键是合成键，回指工单只靠本字段——联合发布钉版按单取锚的唯一路径，多闸位不 skew）。
 * [gate] = 闸位词值（封闭集校验归调用方）；[defKey] = 声明键解析产物（发起时固化）；[requestPayload] =
 * 发起命令原参（CANCEL reason / TRANSFER 目标——通过后驱动命令实参源；null = 无参闸）。
 */
data class GateStartApproval(
    val engineKey: String,
    val businessKey: String,
    val gate: String,
    val defKey: String,
    val initiator: String,
    val formKey: String,
    val formVersion: Int,
    val submitDocVersion: Int,
    val requestPayload: JsonElement? = null,
)

/** 闸位审批端口（流程域实现——工单不建流程实例，闸位 = 流程域「又一个审批实例」；缺席 = fake 不建不判） */
interface WorkOrderApprovalPort {
    /** 启动闸位审批（闸位绑定命令改道 / 建单前置段——流程实例由流程域建） */
    fun start(request: GateStartApproval)

    /**
     * 建单期联合发布钉版解析（一单一定案：后续所有闸位与节点视图都读这一版，发布新版本不影响在途单）。
     * 缺省 null = 无联合发布基线（独立表单 / 纯审批流程 / 存量定义），消费侧回落「最新发布」语义。
     */
    fun releaseIdForNewOrder(
        formKey: String,
        defKey: String?,
    ): String? = null

    /** 闸位撤回（发起人守卫在流程命令侧；[approvalInstanceId] = 引擎键——PRE 行 = businessKey 同值） */
    fun withdrawGate(
        approvalInstanceId: String,
        actor: String,
    )
}

/**
 * SLA 时钟端口（SLA 域实现——执行器是武装者与消费者，不算策略；A4 = fake no-op，C4 起域真实现
 * 经 @ConditionalOnMissingBean 让位替换）。时间载体 = ISO-8601 字符串（OffsetDateTime.toString 形，
 * 域侧 parse 还原）。方法面 = 端口表 + 裁定（onCreated 增 startedAt 形参）。
 */
interface SlaDocumentClockPort {
    /**
     * 按绑定 SLA 策略计算主表截止时刻（R4 权威上移／60100 等级时限 18h 等类型时限入口）。
     * [startedAt] = 建单发起时刻（DURATION 起算锚）；返回 ISO-8601 字符串，无策略/不可计算 = null。
     * 缺省 null = 未装配真 SLA 域的降级面（不造值——调用方保持显式截止或空）。
     */
    fun deadlineFor(
        slaKey: String?,
        startedAt: String,
    ): String? = null

    /**
     * 创建步序「截止时间提取」后同事务直调：建投影行 / INVALID 复活 + bindSlaKey；
     * [deadlineAt] = 主表权威值（R4 副本同事务同步；过去时刻 42264 同事务拒——回滚提交）；
     * [startedAt] = 主表发起时刻（DURATION 反解锚，不可变可固化）；[slaKey] = 表单组级发布配置声明
     * （空 = 无 SLA 退化）；[docStatus] = 创建态（R11 六态封闭集）。
     */
    fun onCreated(
        businessKey: String,
        deadlineAt: String?,
        startedAt: String,
        slaKey: String?,
        docStatus: String,
    )

    /** 审批通过（doc_status 投影同步；首响 arm 由执行器随本钩点直调 [arm]——R11-e）*/
    fun onApproved(businessKey: String)

    /** 接单（doc_status 投影同步；首响停表由执行器随本钩点直调 [disarm]——首响时点 = processing_started_at） */
    fun onProcessingStarted(businessKey: String)

    /** 转派 / 退回池（默认不重置已发生首响——防「转派洗时效」；幂等 no-op） */
    fun onTransferred(businessKey: String)

    /** 终态止表（CLOSED/CANCELLED/REJECT/WITHDRAW——conclusion 判定权威在 SLA 域，[docStatus] = 终态投影；
     *  CANCELLED → conclusion 恒 NONE 不进统计分母，CLOSED → writeConclusionAuto CASE 判定） */
    fun onClosed(
        businessKey: String,
        docStatus: String,
    )

    /** 延期批准（deadline 副本同步 + 催办标记随新值自然重新武装 + DURATION next_due_at 重算） */
    fun onDeadlineExtended(
        businessKey: String,
        newDeadlineAt: String,
    )

    /**
     * 首响钟武装（R11-e，——单据进待受理面两时点同事务直调：创建（无审批）/ 审批通过）。
     * [expectedResponseAt] = 预期响应时刻（ISO-8601 OffsetDateTime.toString 形）——执行器是武装者
     * 非策略计算者，调用方无策略口径传 null 由 SLA 域按绑定策略 TTO 自算
     * （DURATION 沿业务日历前推 / AT 当日 HH:mm 自然时刻；无 SLA / 无 TTO / ABSOLUTE 防御位 =
     * 不落值不造值）；幂等重 arm 覆盖前值。
     */
    fun arm(
        businessKey: String,
        expectedResponseAt: String?,
    )

    /** 首响钟解除（接单 ACCEPT——首响实际时点 = 主表 processing_started_at；投影清位，幂等 no-op 容缺行） */
    fun disarm(businessKey: String)

    /** 申请人可见的预计响应时间（读投影列；无行 / 未 arm / 已解除 = null 不造值） */
    fun expectedResponseAt(businessKey: String): String?
}

/** 组织成员解析端口（人员组织域实现——池成员/组织子树/直属上级；A4 = fake 可注入） */
interface OrgMembershipPort {
    /** actor 是否 pool 成员（ORG 走组织子树 / ROLE 走角色成员 / SKILL 走技能画像——派生不建成员表） */
    fun isPoolMember(
        poolKey: String,
        actor: String,
    ): Boolean

    /** actor 的工单池键集（POOL 可见域） */
    fun poolsOf(actor: String): List<String>

    /** actor 的部门子树（DEPT 可见域；非主管空集） */
    fun deptSubtreeOf(actor: String): List<String>

    /** actor 是否在职（目标在职 guard 的解析源；缺省实现 = true 绿地语义） */
    fun isActive(actor: String): Boolean

    /** actor 的直属上级（延期审批人缺省解析链 DEFAULT_SUPERIOR） */
    fun superiorOf(actor: String): String?

    /** actor 的归属部门（创建时解析固化 D19；缺省实现 = null——解析失败不阻塞建单） */
    fun deptOf(actor: String): DeptRef?
}

/** 部门引用（双列固化载体 D19） */
data class DeptRef(
    val code: String,
    val name: String,
)

/** 延期审批人解析端口（分派域 ExtensionApproverApi 桥；缺省 = 处理人直属上级） */
interface ExtensionApproverApi {
    fun resolveApprovers(
        businessKey: String,
        dispatchRuleKey: String?,
    ): List<String>
}
