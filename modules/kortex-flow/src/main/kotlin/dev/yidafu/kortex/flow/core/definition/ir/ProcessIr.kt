package dev.yidafu.kortex.flow.core.definition.ir

import kotlinx.serialization.Serializable

/**
 * IR 结构（FL9，流程引擎核心设计 §2.3）：发布期编译产物，引擎唯一运行时输入（零 XML/DI/XSD 解析）。
 *
 * - `key` 保持 BPMN element id（迁移 / 审计 / 差分投影三面同源）；
 * - `NodeType` 是编译后的执行类型（userTask + MI → MI_TASK；boundaryEvent → BOUNDARY_TIMER）；
 * - 扩展字段逐项 typed（不存 XML 片段）；布局（DI/坐标）不进 IR。
 */
@Serializable
data class ProcessIr(
    val irVersion: Int,
    val processKey: String,
    val nodes: List<IrNode>,
    val edges: List<IrEdge>,
    val flowConfig: FlowConfigIr = FlowConfigIr(),
) {
    private val nodeIndex: Map<String, IrNode> by lazy { nodes.associateBy { it.key } }
    private val outgoingIndex: Map<String, List<IrEdge>> by lazy { edges.groupBy { it.source } }
    private val incomingIndex: Map<String, List<IrEdge>> by lazy { edges.groupBy { it.target } }

    /** 节点键 → 节点（不存在 = 空引用，调用方按 50001 防御出口处理） */
    fun node(key: String): IrNode? = nodeIndex[key]

    /** 节点出边（声明序 = 条件求值序） */
    fun outgoing(key: String): List<IrEdge> = outgoingIndex[key].orEmpty()

    /** 节点入边 */
    fun incoming(key: String): List<IrEdge> = incomingIndex[key].orEmpty()

    /** 出度（网关 fork/join 判型） */
    fun outDegree(key: String): Int = outgoing(key).size

    /** 入度（join fork_base = 编译期 join 入度，V1 配平保证 = fork 出边基数） */
    fun inDegree(key: String): Int = incoming(key).size

    /** 作用域根内起始节点（SUBPROCESS 作用域进入的推进起点；根作用域 = 唯一 startEvent） */
    fun startOf(parentKey: String?): IrNode? = nodes.firstOrNull { it.type == NodeType.START && it.parentKey == parentKey }

    companion object {
        /** IR schema 兼容版本（引擎兼容 N/N-1——§2.3 irVersion） */
        const val CURRENT_VERSION: Int = 1
    }
}

/** 编译后的执行类型（非 BPMN 元素名镜像——§2.3 NodeType） */
@Serializable
enum class NodeType {
    START,
    END,
    USER_TASK,
    EXCLUSIVE_GATEWAY,
    PARALLEL_GATEWAY,
    MI_TASK,
    BOUNDARY_TIMER,
    INTERMEDIATE_TIMER,
    SUBPROCESS,
}

@Serializable
data class IrNode(
    val key: String,
    val type: NodeType,
    val parentKey: String? = null,
    val name: String? = null,
    val formBinding: FormBindingIr? = null,
    val assignee: AssigneeIr? = null,
    val approval: ApprovalIr? = null,
    val timeout: TimeoutIr? = null,
    val messageRuleKeys: List<String> = emptyList(),
    val operations: OperationsIr? = null,
    val attachedTo: String? = null,
    val cancelActivity: Boolean? = null,
    val timer: TimerIr? = null,
    /** end 子类型位：endEvent 无 / 终止（§2.3 endEvent 卡——terminate = 实例全树终结；错误 end = T0 语义位同无类型处理） */
    val terminate: Boolean = false,
) {
    /** 边界事件挂接目标存在性由发布校验 V1 承载；本属性 = 该节点为边界事件时的宿主键 */
    val isBoundary: Boolean get() = attachedTo != null
}

@Serializable
data class IrEdge(
    val key: String,
    val source: String,
    val target: String,
    val condition: ConditionIr? = null,
    val isDefault: Boolean = false,
)

/** 条件载体：T0 = UEL 比较子集（FL2 经 UEL→JS 单点翻译器求值；T1 起 kortex-quickjs 全语法） */
@Serializable
data class ConditionIr(
    val language: String = LANGUAGE_UEL,
    val source: String,
) {
    companion object {
        const val LANGUAGE_UEL = "uel"
        const val LANGUAGE_QUICKJS = "kortex-quickjs"
    }
}

/**
 * 表单绑定（formVersion 发布时由表单域目录解析为具体版本——运行时不再做 FOLLOW_LATEST 解析，§2.3；
 * 编译器不可知 = null，发布路径解析回填 / 随发布快照锁定）。
 * blocks = R13 块绑定词表（块集合 × 展示/编辑两态——表单域 §4.14；displayFields/editableFields 退役）。
 */
@Serializable
data class FormBindingIr(
    val formKey: String,
    val formVersion: Int? = null,
    val versionPolicy: VersionPolicyIr = VersionPolicyIr.FOLLOW_LATEST,
    val fixedVersion: Int? = null,
    /** 块绑定（R13-a）：blockKey × editable 两态；编辑蕴含展示（editable-only 键发射即含展示态） */
    val blocks: List<BlockRefIr> = emptyList(),
)

/** 块引用（R13：块 = 表单 schema 一等结构单元随 form_version 快照冻结——拆块纪律 = 权限异质即拆块） */
@Serializable
data class BlockRefIr(
    val blockKey: String,
    val editable: Boolean = false,
)

@Serializable
enum class VersionPolicyIr {
    FOLLOW_LATEST,
    FIXED,
}

/** 参与者声明（候选集解析唯一入口 = AssignmentPort，§2.5.5 端口表） */
@Serializable
data class AssigneeIr(
    val ruleKey: String? = null,
    val role: String? = null,
    val fixedUsers: List<String> = emptyList(),
    val expression: String? = null,
)

/** MI 会签策略（§2.3 映射表：ALL 任一拒短路 / ANY 首过 / M_OF_N 双收敛） */
@Serializable
data class ApprovalIr(
    val policy: ApprovalPolicyIr,
    val m: Int? = null,
    val sequential: Boolean = false,
)

@Serializable
enum class ApprovalPolicyIr {
    ALL,
    ANY,
    M_OF_N,
}

/**
 * 打回一等语义载体（§2.3 打 canonical 卡：kortex:operations@rejectMode + rejectToNodes 白名单——
 * moddle 载体纪律 = operations 承载驳回 / 转办可用性，故落 OperationsIr 非 ApprovalIr）。
 */
@Serializable
enum class RejectModeIr {
    /** 回跳（默认）：域级打断 + 目标重建 */
    JUMP,

    /** 终止：不重建，走强终变体 */
    TERMINATE,
}

/** 边界定时 / M4③ 动作集声明（动作语义本体在宿主节点 timeout 上） */
@Serializable
data class TimeoutIr(
    val actions: List<TimeoutActionIr> = emptyList(),
)

/** M4③ 超时动作集（REMIND/AUTO_APPROVE/AUTO_REJECT 引擎内执行；URGE/ESCALATE/TRANSFER = outbox / 端口回调邻域） */
@Serializable
enum class TimeoutActionIr {
    REMIND,
    AUTO_APPROVE,
    AUTO_REJECT,
    URGE,
    ESCALATE,
    TRANSFER,
}

/** 原仓 Operations 七开关掘取子集（打回 / 转办可用性 + 打回词表，M02 §4.1） */
@Serializable
data class OperationsIr(
    val rejectEnabled: Boolean = true,
    val transferEnabled: Boolean = true,
    val rejectMode: RejectModeIr = RejectModeIr.JUMP,
    /** 驳回目标白名单（空 = 可驳至任意已经过节点——§2.3 打回卡） */
    val rejectToNodes: List<String> = emptyList(),
)

/** 定时声明：ISO-8601 duration（T0 仅 timeDuration，无周期重臂——§2.5.8④） */
@Serializable
data class TimerIr(
    val timeDuration: String,
)

/** 流程级配置（原仓六键两开关收窄集——§2.6 kx_process_version.flow_config_json） */
@Serializable
data class FlowConfigIr(
    val recallEnabled: Boolean = true,
    val transferredHandlerVisibility: TransferredHandlerVisibilityIr = TransferredHandlerVisibilityIr.ALL,
)

@Serializable
enum class TransferredHandlerVisibilityIr {
    ALL,
    CURRENT,
}
