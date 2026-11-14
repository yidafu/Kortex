package dev.yidafu.kortex.flow.api

import kotlinx.serialization.Serializable

/*
 * 流程域内部契约包（手写非生成——§2.1「对外稳定面 = kortex-api 内部契约包三 Api」切片 D 落位子集）：
 * 域间零编译依赖经本包，实现一律装配层/供给域注入（app 装配桥双向——WorkOrderApprovalPort 同款形态）。
 * 切片 D 落位：FlowFormDirectoryPort（V2 绑定引用校验 + formVersion 发布回填的表单目录源）/
 * ApprovalDecisionPort（R11-f 反向接线——审批终态回传工单执行器）/ FlowViewResolutionApi
 * （R12-a 节点视图解析默认实现对外面——E8 槽位委托源）。
 */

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
 * 审批决议端口（R11-f 反向接线——§2.13「审批终态回传，由工单执行器幂等消费并转一次 APPROVE/REJECT
 * 迁移」的同事务承载：审批实例终态事件（flow.instance.completed / terminated / recalled）在命令事务内
 * 拦截直调本端口；实现 = app 装配桥（驱动工单状态机命令 + 审批通过自动派单）。幂等锚 = businessKey +
 * 工单状态 CAS（终态重入由状态机迁移表外拒绝自然收敛）。
 */
interface ApprovalDecisionPort {
    /** 审批通过（实例完成且无驳回票）→ 工单 APPROVE（PENDING_APPROVAL → PENDING_DISPATCH）+ 自动派单 */
    fun onApproved(
        businessKey: String,
        actor: String,
    )

    /** 审批驳回（实例完成/终止且含驳回票）→ 工单 REJECT（→ CANCELLED，closeReason = APPROVAL_REJECTED） */
    fun onRejected(
        businessKey: String,
        actor: String,
        comment: String?,
    )

    /** 审批撤回（RECALL——发起人守卫）→ 工单 WITHDRAW（→ CANCELLED，closeReason = WITHDRAWN） */
    fun onWithdrawn(
        businessKey: String,
        actor: String,
    )
}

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
)

/**
 * 节点视图解析对外面（R12-a / 表单域 E8 升格的流程侧半边——流程域核心设计 §2.14）：
 * 表驱动默认实现归本域 task/；表单域 E8 `PermissionSetProvider`（SpiRegistry permission-set-provider）
 * 经 app 装配 adapter 委托本端口（二开替换发生在表单域 E8 槽位，本域不再开第二槽）。
 */
interface FlowViewResolutionApi {
    /**
     * taskRef → 视图集。[businessKey] = 单据锚（快照读取）；[nodeKey] = 流程节点键（发布快照绑定行）；
     * [assignee] = 三态（本人 / 候选 / 只读——一期二值：assignee 非空 = editable，否则 display）。
     * 实例 / 节点不存在 = null。
     */
    fun resolve(
        businessKey: String,
        nodeKey: String,
        assignee: String?,
    ): SubmitView?
}
