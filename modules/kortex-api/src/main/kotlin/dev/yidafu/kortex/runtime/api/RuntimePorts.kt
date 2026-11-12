package dev.yidafu.kortex.runtime.api

import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchOutcome
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/*
 * 运行态跨域端口族（表单域核心设计 §4.11.9/§4.12 端口清单——kortex-api 手写契约包，域间零依赖；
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
    val dictKey: String? = null,
    val semanticRole: String? = null,
    val sensitivityLevel: String = "NONE",
    val extJson: JsonElement? = null,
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
)

/** 发布快照视图（运行态消费面——发布校验后冻结形态） */
@Serializable
data class PublishedSnapshot(
    val formKey: String,
    val version: Int,
    val woTypeCode: String? = null,
    val bizPrefix: String? = null,
    val fields: List<SnapshotFieldView> = emptyList(),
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
}

/** 工单元数据读端口（wotype 前缀解析——发号前置校验：未绑定前缀拒绝发起） */
interface WoTypeApi {
    fun getPrefixByForm(formKey: String): String?
}

/**
 * R11 工单派单端口（§4.11.6——分派域实现，跑规则管道但不写任务候选，只返回结果；
 * A4 = stub 落池：无分派配置时返回池兜底结果）。触发类型 = 工单族四值。
 */
interface WorkOrderDispatchPort {
    fun resolveForWorkOrder(trigger: WorkOrderDispatchTrigger): WorkOrderDispatchOutcome
}

/** 工单族派单触发（执行器组装——§4.12.1 dispatchHook / §4.12.3 dispatchHookOf） */
data class WorkOrderDispatchTrigger(
    val triggerType: DispatchTriggerType,
    val businessKey: String,
    val formKey: String,
    val woTypeCode: String?,
    /** 已知坐标直带（GCJ02 归一后；空 = 地理维静默跳过） */
    val coordinate: GeoPoint? = null,
    /** 规则入参投影（表单数据扁平投影 + 主表列；触发直带） */
    val ruleInputs: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
    val actor: String,
)

/** 审批前置段端口（流程域实现——工单不建流程实例；A4/D = fake：建单即视同审批通过或缺席） */
interface WorkOrderApprovalPort {
    /** 启动审批（绑定审批的建单路径）；流程实例由流程域建 */
    fun start(
        businessKey: String,
        formKey: String,
        formVersion: Int,
    )

    /** 撤回（申请人） */
    fun withdraw(businessKey: String)
}

/** SLA 时钟端口（SLA 域实现——执行器是武装者与消费者，不算策略；A4 = fake no-op 可注入） */
interface SlaDocumentClockPort {
    fun onCreated(
        businessKey: String,
        deadlineAt: String?,
    )

    fun onApproved(businessKey: String)

    fun onProcessingStarted(businessKey: String)

    fun onTransferred(businessKey: String)

    fun onClosed(businessKey: String)

    fun onDeadlineExtended(
        businessKey: String,
        newDeadlineAt: String,
    )

    /** 申请人可见的预计响应时间（无 TTO 策略 = null 不造值） */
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
