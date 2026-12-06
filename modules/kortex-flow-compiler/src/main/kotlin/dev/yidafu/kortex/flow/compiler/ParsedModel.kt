package dev.yidafu.kortex.flow.compiler

/*
 * 解析期内存模型（§2.4 两段式第一段产物）：BPMN DOM → 结构保真的原始投影。
 *
 * 值域判定（枚举 / 布尔 / 整数）不在本层——属性原样保留（字符串 / 已判定的结构布尔），
 * 由 BpmnValidator（规则检查）与 IrEmitter（typed 映射）经 AttrParsers 单源解析，
 * 保证「校验判定的值域」与「落 IR 的值」同源。
 */

/** T0/T1 子集元素种类（编译后 NodeType 的解析前形态——§2.3 元素语义卡逐一对应） */
enum class NodeKind {
    START_EVENT,
    END_EVENT,
    EXCLUSIVE_GATEWAY,
    PARALLEL_GATEWAY,
    USER_TASK,
    SUBPROCESS,
    BOUNDARY_EVENT,
    INTERMEDIATE_CATCH_EVENT,

    /** T1 服务任务（2026-11-21 裁定同步直执——词汇白名单收编即 T1 显式开启，§2.3 serviceTask 卡） */
    SERVICE_TASK,
}

/** 解析后的流程节点（扁平：parentKey 表达子流程作用域；属性原文保留待校验/映射） */
data class ParsedNode(
    val id: String,
    val kind: NodeKind,
    /** 所在 subProcess 元素 id；根作用域 = null */
    val parentKey: String? = null,
    val name: String? = null,
    /** endEvent + terminateEventDefinition（终止 end；错误 end = T0 语义位同无类型处理） */
    val terminate: Boolean = false,
    /** exclusiveGateway@default 指向的 sequenceFlow id */
    val defaultFlowId: String? = null,
    /** boundaryEvent@attachedToRef 宿主节点 id */
    val attachedTo: String? = null,
    /** boundaryEvent@cancelActivity 原文（缺省 true；非法值待校验） */
    val cancelActivityRaw: String? = null,
    /** timerEventDefinition/timeDuration 原文（ISO-8601 duration 待校验） */
    val timerDuration: String? = null,
    /** timerEventDefinition 含 timeCycle/timeDate 子元素（T0 仅 timeDuration） */
    val timerOtherPeriod: Boolean = false,
    /** multiInstanceLoopCharacteristics 存在（userTask 限定——他处出现由解析层记 SUBSET） */
    val mi: Boolean = false,
    /** multiInstanceLoopCharacteristics@isSequential == "true"（顺序 MI） */
    val miSequential: Boolean = false,
    /** 子元素 *EventDefinition 局部名清单（事件定义白名单校验输入，V1） */
    val eventDefs: List<String> = emptyList(),
    /** kortex 扩展元素原文属性（family → 属性表；存在性即声明位） */
    val ext: KortexNodeExt? = null,
)

/** kortex 扩展元素集（解析层只收属性表；值域校验与 typed 映射在下游单源解析） */
data class KortexNodeExt(
    val formBinding: Map<String, String>? = null,
    val assignee: Map<String, String>? = null,
    val approval: Map<String, String>? = null,
    val timeoutAction: Map<String, String>? = null,
    val messageRuleKeys: Map<String, String>? = null,
    val operations: Map<String, String>? = null,
    /** T1 服务任务属性族（carrier/spiTypeKey/url/method/timeoutMs/retryCount/requestMapping/responseMapping/failureMode） */
    val serviceTask: Map<String, String>? = null,
)

/** 解析后的顺序流（sourceRef/targetRef 原文保留——悬空由 V1 判定） */
data class ParsedFlow(
    val id: String,
    val sourceRef: String? = null,
    val targetRef: String? = null,
    /** 声明所在容器作用域（process = null / subProcess id）——跨作用域流 V1 拦 */
    val parentKey: String? = null,
    /** conditionExpression 正文（原文；UEL 子集校验在 V4） */
    val conditionSource: String? = null,
    /** conditionExpression@language（null = 缺省 uel） */
    val conditionLanguage: String? = null,
)

/** 流程级 kortex:flowConfig 原文属性 */
data class ParsedFlowConfig(
    val attrs: Map<String, String>,
)

/** 越层 / 不识别元素（SUBSET 家族诊断输入） */
data class UnknownElement(
    val localName: String,
    val parentId: String?,
)

/** 解析产物 + 解析层诊断（PARSE_* 与 SUBSET_* 家族；V1–V5 由校验器补齐） */
data class ParsedProcess(
    val processKey: String?,
    val nodes: List<ParsedNode>,
    val flows: List<ParsedFlow>,
    val flowConfig: ParsedFlowConfig?,
    val unknownElements: List<UnknownElement>,
    val diPlanePresent: Boolean,
    val diShapeIds: Set<String>,
    val diEdgeIds: Set<String>,
)
