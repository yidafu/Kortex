package dev.yidafu.kortex.flow.api

import dev.yidafu.kortex.common.api.ErrorCode
import java.time.OffsetDateTime
import kotlinx.serialization.Serializable

/*
 * 流程域内部契约包（手写非生成——对外稳定面 = kortex-api 内部契约包三 Api，切片 D 落位子集）：
 * 域间零编译依赖经本包，实现一律装配层/供给域注入（app 装配桥双向——WorkOrderApprovalPort 同款形态）。
 * 切片 D 落位：FlowFormDirectoryPort（V2 绑定引用校验 + formVersion 发布回填的表单目录源）/
 * ApprovalDecisionPort（R11-f 反向接线——审批终态回传工单执行器）/ FlowViewResolutionApi
 * （R12-a 节点视图解析默认实现对外面——E8 槽位委托源）。
 * R15-3 增：FlowFormAssetReadPort 草稿轴四面（draftVersionNo / listUserTasks / mergeNodeExtensions /
 * ensureDefinition）——流程表单工作台绑定/分派写缝；
 * 同批追加读面 listNodeExtensions（kortex:formBinding/kortex:dispatch 扩展
 * 解析归 flow 装配桥，design 零 XML 依赖；本文件由 R15-3 design 段代理按例外条款增改一处）。
 */

/** 流程域跨域共享错误码（design 侧端口消费同码同义声明；权威 = kortex-flow FlowErrorCodes 同值行） */
object FlowApiErrorCodes {
    /** 流程定义不存在（40412——流程域段 PROC_DEF_OR_VERSION_NOT_FOUND）*/
    val PROCESS_DEF_NOT_FOUND = ErrorCode(40412, "PROC_DEF_OR_VERSION_NOT_FOUND")

    /** 发布快照不存在（40440——R15 登记；GET /flow-forms/{formKey}/releases/{v} 查无）*/
    val RELEASE_NOT_FOUND = ErrorCode(40440, "FLOW_FORM_RELEASE_NOT_FOUND")
}

/** 表单目录引用（V2 三态判定载体——存在性 / 发布态 / 停用态 + 块目录 + 表结构版本集） */
data class FormDirectoryRef(
    val formKey: String,
    /** 最新已发布版本号（未发布 / 无版本 = null） */
    val publishedVersion: Int?,
    /** 停用态（DISABLED——V2 停用表单拒引用） */
    val disabled: Boolean,
    /** 最新已发布版本的块目录（R13——块随 form_version 快照冻结；无块目录 = 空集） */
    val blocks: List<String>,
    /** 表结构版本集（R6 三元快照成员——绑定表 → 版本号） */
    val tableVersions: Map<String, Int> = emptyMap(),
)

/** 表单版本结构（R12-a 视图解析输入——块目录 + 块→字段归属投影，随 form_version 快照冻结） */
data class FormVersionStructure(
    val blocks: List<String>,
    /** blockKey → 字段键序（快照 fields 的 group_name 归属投影；无块表单 = 空 map） */
    val fieldsByBlock: Map<String, List<String>>,
)

/**
 * 表单目录读端口（app 装配桥 design 域——kortex-flow 发布管线 V2 校验与 formVersion 回填唯一源；
 * kortex-flow 不依赖 kortex-design，模块解耦裁定）。事务语义：发布管线命令事务内直调。
 */
interface FlowFormDirectoryPort {
    /** formKey → 目录引用（def 行不存在 = null） */
    fun resolve(formKey: String): FormDirectoryRef?

    /**
     * 指定版本的块目录（FIXED 版本锚定校验面；版本行不存在 / 解析失败 = null，
     * 空集 = 该版本无块目录（合法——无块表单可整表单绑定））。
     */
    fun blocksOf(
        formKey: String,
        version: Int,
    ): List<String>?

    /** 指定版本结构（R12-a 视图解析——块目录 + 块→字段归属；查无 = null） */
    fun structureOf(
        formKey: String,
        version: Int,
    ): FormVersionStructure? = null
}

/**
 * 审批决议端口（R11-f 反向接线，由工单执行器幂等消费并转一次 APPROVE/REJECT
 * 迁移的同事务承载：审批实例终态事件（flow.instance.completed / terminated / recalled）在命令事务内
 * 拦截直调本端口；实现 = app 装配桥（闸位化后 = GateDecisionRouter 路由——按 approvalInstanceId 反查
 * 闸位行得 gate，再按结论映射总表路由；查无闸位行 = 既有直连路径零回归）。
 * 幂等锚 = approvalInstanceId（实例 id 唯一稳锚——同 businessKey 多闸位下 businessKey
 * 反查有歧义）+ 工单状态 CAS（终态重入由状态机迁移表外拒绝自然收敛）。
 */
interface ApprovalDecisionPort {
    /** 审批通过（实例完成且无驳回票）→ 闸位行结论映射（PRE → 工单 APPROVE + 自动派单；中后置按映射总表） */
    fun onApproved(
        approvalInstanceId: String,
        businessKey: String,
        actor: String,
    )

    /** 审批驳回（实例完成/终止且含驳回票）→ 闸位行结论映射（PRE → 工单 REJECT；中后置 = 打回非迁移） */
    fun onRejected(
        approvalInstanceId: String,
        businessKey: String,
        actor: String,
        comment: String?,
    )

    /** 审批撤回（RECALL——发起人守卫）→ 闸位行 WITHDRAWN 闭环（PRE → 工单 WITHDRAW） */
    fun onWithdrawn(
        approvalInstanceId: String,
        businessKey: String,
        actor: String,
    )
}

/**
 * 流程表单设计态读端口（R15-1——模块落位：聚合读归 kortex-design，
 * flow 侧数据经本窄端口取；实现 bean 在 kortex-flow 供给域（app 装配桥注册），消费方 design 注入
 * 接口——compile 期依赖只允许 flow→design 方向经 kortex-api 接口，design 不反向依赖 flow 模块本体；
 * 流程域模块缺位场景由消费方 @Autowired(required=false) 空防降级，不设 stub 缺省 bean）。
 */
interface FlowFormAssetReadPort {
    /**
     * 同 form_key 的最新联合发布版本号（kx_flow_form_release max(release_version)——INSERT-only
     * 台账 latest 语义；无发布 = null）。
     */
    fun latestReleaseVersion(formKey: String): Int?

    /**
     * 绑定流程定义的流程图 XML（R15-3 草稿优先：draft_xml 非空取草稿，否则回落最新已发布版本
     * bpmn_xml——既有行为基线；定义 / 两者皆无 = null）。
     */
    fun processDraftXml(processDefKey: String): String?

    /**
     * 草稿乐观锁版本号（R15-3——kx_process_def.draft_version_no；节点绑定/分派 PUT 的 CAS 期望值源；
     * 定义不存在 = null）。
     */
    fun processDraftVersionNo(processDefKey: String): Long?

    /**
     * 草稿（草稿优先，回落最新已发布版本）userTask 节点序（R15 读面锚——nodeKey 按画布
     * 文档序稳定；解析失败 / 定义无 XML = 空集）。
     */
    fun listUserTasks(processDefKey: String): List<ProcessNodeRef>

    /**
     * 节点扩展合并写入草稿（kortex:formBinding〔块集合 × 模式〕与 kortex:dispatch
     * moddle 扩展的唯一草稿源；全量替换语义 = 每族按 [bindingsJson]/[dispatchSpecsJson]
     * 在场节点整族重写（未提及节点族零扰动，另一族原文保留）。CAS：[expectedDraftVersion] ≠ 当前
     * draft_version_no 时抛 40980（PROC_DRAFT_CONFLICT——KortexException 即可）；保存成功返回新
     * draft_version_no。XML 不可解析 / userTask 键不在草稿集 = 调用侧形态校验前置（42201），本端口
     * 防御臂抛 42304 语义异常。
     */
    @Suppress("LongParameterList") // 草稿合并八元组 = 跨族 CAS 写最小完备形参（键/版本/绑定上下文/双族载荷/审计戳——打包躲 detekt 已废止，协议端口面直注）
    fun mergeNodeExtensions(
        processDefKey: String,
        expectedDraftVersion: Long,
        formKey: String,
        formVersion: Int,
        bindingsJson: String,
        dispatchSpecsJson: String,
        actor: String,
        now: OffsetDateTime,
    ): Long

    /**
     * 流程定义就位（createIfAbsent 通道：定义在 = 原样返回引用不创建；查无且请求创建
     * kx_process_def 插行 status=EDITING 后返回；查无且未请求创建 = null，消费侧 40412 收口）。
     */
    fun ensureDefinition(
        processDefKey: String,
        name: String?,
        createIfAbsent: Boolean,
        actor: String,
        now: OffsetDateTime,
    ): ProcessDefRef?

    /**
     * 草稿节点扩展读投影（R15-3——读侧：kortex:formBinding〔块 × 模式〕与 kortex:dispatch
     * 〔DSL JSON 原文〕扩展经 flow 装配侧解析（design 零 XML 依赖——域边界纪律）；草稿优先回落已发布
     * 版本与 [processDraftXml] 同源。定义不存在 / XML 不可解析 = null（消费侧诚实降级空数组投影，
     * 不抛）；无扩展 = 空集字段非 null 快照）。
     */
    fun listNodeExtensions(processDefKey: String): NodeExtensionSnapshot?
}

/** 草稿节点块绑定投影（kortex:formBinding 展开形——blocks CSV ∪ editableBlocks CSV 按模式归位） */
data class ProcessNodeBindingRef(
    val nodeKey: String,
    /** 扩展元素属性原文（绑定声明的表单锚——formKey/formVersion） */
    val formKey: String,
    val formVersion: Int,
    /** 块 × 模式对（mode = VIEW/EDIT 词表原值——editableBlocks CSV 命中 = EDIT，其余 = VIEW） */
    val blocks: List<ProcessBlockModeRef>,
)

/** 块 × 模式引用（NodeBindingView.blocks 投影同构——kortex-api 载体零 wire 依赖） */
data class ProcessBlockModeRef(
    val blockKey: String,
    val mode: String,
)

/** 草稿节点分派投影（kortex:dispatch 元素文本 = DSL JSON 原文透传——解析单源 DispatchDslSpec）*/
data class ProcessNodeDispatchRef(
    val nodeKey: String,
    val specJson: String,
)

/** 草稿节点扩展快照（[FlowFormAssetReadPort.listNodeExtensions] 产物——两族按 nodeKey 分族承载） */
data class NodeExtensionSnapshot(
    val bindings: List<ProcessNodeBindingRef> = emptyList(),
    val dispatchSpecs: List<ProcessNodeDispatchRef> = emptyList(),
)

/** 草稿 userTask 节点引用（R15 读面——nodeKey = BPMN element id；name 可空）*/
data class ProcessNodeRef(
    val nodeKey: String,
    val nodeName: String?,
)

/** 流程定义引用（#5 ProcessLinkView 投影源——status = EDITING/PUBLISHED/SUSPENDED 词表原值） */
data class ProcessDefRef(
    val processDefKey: String,
    val name: String,
    val status: String,
    /** 最新已发布版本号（从未发布 = null） */
    val latestVersion: Int?,
)

/** 可编辑行操作旗标（块展开产物——R12-a SubmitView 成员；值域 = 前端 rowOperation 词表） */
@Serializable
data class RowOperationFlag(
    val fieldKey: String,
    val operations: List<String> = emptyList(),
)

/**
 * 节点视图解析产物（R12-a——绑定行块集合 + 任务上下文 → 提交视图；editablePaths 由可编辑块内字段展开，
 * rowOperationFlags 由块内子表行操作展开；API 面与表单域 SubmitView 契约不动）。
 */
@Serializable
data class SubmitView(
    val formKey: String,
    val formVersion: Int,
    val displayFieldKeys: List<String> = emptyList(),
    val editableFieldKeys: List<String> = emptyList(),
    val rowOperationFlags: List<RowOperationFlag> = emptyList(),
    // R15-6 块级投影（渲染包裁剪第一层——字段集已含；缺省空 = 未换轨实现旧形态，消费侧回落全量）
    val displayBlocks: List<String> = emptyList(),
    val editableBlocks: List<String> = emptyList(),
    /** 绑定基线档位（缺省 BOUND = 命中绑定的常态；消费侧据此区分「按绑定裁剪」与「退化呈现」）*/
    val baseline: ViewBaseline = ViewBaseline.BOUND,
)

/**
 * 节点视图的绑定基线档位——把「解析到了什么」从「返回了什么形状」里显式分离。
 *
 * 之前消费侧只能看 `editableFieldKeys` 是否为空，空集既可能是「该节点确实零可编辑块」（BOUND），
 * 也可能是「压根没有绑定基线」（存量实例 / 独立表单），还可能是「结构版本行查无」（数据异常）——
 * 三者对写入面的含义完全不同（照常收窄 / 兼容回落 / 必须收紧），静默同形即 fail-open 的温床。
 */
enum class ViewBaseline {
    /** 命中绑定（release 快照段 / 节点绑定行 / IR 内嵌段）——块集按绑定精确裁剪，含空集 */
    BOUND,

    /** 无绑定基线（存量实例、独立表单）——整表单呈现 + 零可编辑，写入面按既有兼容口径回落缺省 */
    UNBOUND,

    /** 结构不可解析（表单版本快照行查无 = 数据异常）——呈现与写入都取最保守档，不回落全可编辑 */
    UNRESOLVABLE,
}

/**
 * 任务视图解析引用（R15-6 ——输入从绑定行换为 release + nodeKey；taskId 在场时 nodeKey/actor 由流程域内解析）
 *
 * [actor] = **谁在看 / 在改**，两消费面同源同义：写面（E8 权限集桥）传提交命令的操作人，
 * 读面（工单详情聚合）传任务行的当前处理人。一期二值口径：非空 = 允许按绑定裁剪出可编辑态，
 * 空 = 只读呈现（未挂人任务 / 未带操作人的读面）。真正的写入合法性由工单状态机命令守卫裁决，
 * 本字段只决定呈现与收窄，不做授权判定。
 */
@Serializable
data class TaskViewRef(
    val businessKey: String,
    val taskId: Long? = null,
    val nodeKey: String? = null,
    val actor: String? = null,
    /** START / TASK / HISTORY 词表（null = TASK 任务语义）*/
    val viewMode: String? = null,
)

/**
 * 审批模板定义读端口（发布校验第二十号 Check20GateKeys 跨域存在性闸供给源：
 * 闸位声明 / PRE approvalKey 引用的流程定义键须「引用存在 + 已发布 + 未挂起」；实现 = kortex-flow
 * 供给域（app 组件扫描直挂），消费方 kortex-design 注入接口——设计域不反向依赖 flow 模块本体，
 * FlowFormAssetReadPort 同款装配形态；端口 bean 缺位且声明在场 = fail-closed ERROR（Check15 先例）。
 */
interface ApprovalTemplateReadPort {
    /**
     * defKey → 模板引用。[status] = EDITING / PUBLISHED / SUSPENDED 词表原值；定义不存在（含已删）= null。
     */
    fun templateRefOf(defKey: String): ApprovalTemplateRef?
}

/** 审批模板引用（存在性闸判定载体——引用存在 / 已发布 / 未挂起三验分离） */
data class ApprovalTemplateRef(
    val defKey: String,
    val status: String,
    val suspended: Boolean,
)

/**
 * 节点视图解析对外面（R12-a / 表单域 E8 升格的流程侧半边）：
 * 表驱动默认实现归本域 task/；表单域 E8 `PermissionSetProvider`（SpiRegistry permission-set-provider）
 * 经 app 装配 adapter 委托本端口（二开替换发生在表单域 E8 槽位，本域不再开第二槽）。
 */
interface FlowViewResolutionApi {
    /**
     * taskRef → 视图集。[businessKey] = 单据锚（快照读取）；[nodeKey] = 流程节点键（发布快照绑定行）；
     * [actor] = 谁在看 / 在改（三态之一期二值：非空 = editable 按绑定裁剪，空 = 只读 display——
     * 见 [TaskViewRef.actor]）。实例 / 节点不存在 = null。
     */
    fun resolve(
        businessKey: String,
        nodeKey: String,
        actor: String?,
    ): SubmitView?

    /**
     * R15-6 换轨入口（releaseId 钉版实例优先读 release.nodeBindings 快照段，无 release
     * 回落 (defKey, processVersion) 的 kx_node_binding 行，再缺回落 IR 内嵌 formBinding 存量语义；
     * viewMode = START 全量可编辑 / HISTORY 全量只读，均不查绑定）。默认实现委托旧三参签名，
     * 既有实现零破坏渐进换轨。
     */
    fun resolve(ref: TaskViewRef): SubmitView? = resolve(ref.businessKey, ref.nodeKey ?: return null, ref.actor)
}
