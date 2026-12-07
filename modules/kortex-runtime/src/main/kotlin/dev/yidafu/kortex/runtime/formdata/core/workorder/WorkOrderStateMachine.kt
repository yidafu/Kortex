package dev.yidafu.kortex.runtime.formdata.core.workorder

/*
 * 工单状态机纯函数（表单域核心设计 §4.11.4——迁移表 + guard 规格；无 IO 无端口）：
 * 六态封闭集（终态出边为零）+ 11 条迁移。guard 的运行期判定（actor 归属/目标在职/池成员/
 * reason 必填）在命令服务按 [Guard] 规格执行——本表只声明规格，纯函数可全表 IT。
 */

/** 六态封闭集（新增状态 = 契约 + 前端 + 统计口径同步变更，走评审——不开放配置注册） */
enum class WoState {
    PENDING_APPROVAL,
    PENDING_DISPATCH,
    PENDING_ACCEPT,
    PROCESSING,
    CLOSED,
    CANCELLED,
}

/** 状态命令（CREATE 由 POST /form-data 承载不进命令面；REPLY/PRIORITY_CHANGE 非迁移动作另路） */
enum class WoAction {
    APPROVE,
    REJECT,
    WITHDRAW,
    DISPATCH,
    ACCEPT,
    RETURN_TO_POOL,
    TRANSFER,
    CLOSE,
    CANCEL,
}

/** guard 规格（命令服务逐条执行——§4.11.4 迁移表 guard 列） */
enum class Guard {
    /** 审批人集合（流程域给出；A4 fake = 恒过） */
    APPROVER_SET,

    /** actor = 申请人 */
    APPLICANT,

    /** actor = 申请人或主管（CANCEL 前两态——§4.11.4 #11「申请人仅前两态、主管任意在途」） */
    APPLICANT_OR_SUPERVISOR,

    /** actor = handler 或主管（主管判定经组织端口；A4 fake = handler 或池成员） */
    HANDLER_OR_SUPERVISOR,

    /** actor = handler；handler 为空时 actor ∈ pool 成员（认领并写 handler）——否则 40302 */
    HANDLER_OR_POOL_MEMBER,

    /** 目标 handler 在职 / 目标 pool 启用（经组织/池端口） */
    TARGET_ACTIVE,

    /** reason 必填（DUPLICATE/INVALID/OTHER 等终态/改道语义须携带） */
    REASON_REQUIRED,

    /** 分派结果 handler 或 pool 至少其一非空 */
    DISPATCH_RESULT_NON_EMPTY,
}

/** 终态原因封闭集（closeReason 列值域——非终态恒 null） */
enum class WoCloseReason {
    RESOLVED,
    APPROVAL_REJECTED,
    WITHDRAWN,
    DUPLICATE,
    INVALID,
    OTHER,
}

/** 迁移规格（from → action → to + guard 集 + 副作用标记） */
data class WoTransition(
    val from: WoState,
    val action: WoAction,
    val to: WoState,
    val guards: List<Guard> = emptyList(),
    /** 终态写（completed_at + close_reason 缺省映射；REJECT/WITHDRAW 固定映射） */
    val terminalReason: WoCloseReason? = null,
    /** 持有人写（DISPATCH/TRANSFER：handler/pool + assigned_at） */
    val writesHolder: Boolean = false,
    /** 首响时点写（ACCEPT：processing_started_at 一次写入幂等首写） */
    val marksProcessingStart: Boolean = false,
    /** 清 handler 留 pool（RETURN_TO_POOL） */
    val clearsHandler: Boolean = false,
)

/** 工单状态机（纯函数——迁移表唯一权威；行为基线 = §4.11.4 本表，非原仓对齐） */
object WorkOrderStateMachine {
    /** 11 条迁移（§4.11.4 迁移表 #1-#2 创建路径除外——创建经提交管线特化） */
    val transitions: List<WoTransition> =
        listOf(
            // #3 审批通过
            WoTransition(WoState.PENDING_APPROVAL, WoAction.APPROVE, WoState.PENDING_DISPATCH, listOf(Guard.APPROVER_SET)),
            // #4 审批拒绝
            WoTransition(
                WoState.PENDING_APPROVAL,
                WoAction.REJECT,
                WoState.CANCELLED,
                listOf(Guard.APPROVER_SET),
                terminalReason = WoCloseReason.APPROVAL_REJECTED,
            ),
            // #5 申请人撤回
            WoTransition(
                WoState.PENDING_APPROVAL,
                WoAction.WITHDRAW,
                WoState.CANCELLED,
                listOf(Guard.APPLICANT),
                terminalReason = WoCloseReason.WITHDRAWN,
            ),
            // #6 派单（分派结果应用）
            WoTransition(
                WoState.PENDING_DISPATCH,
                WoAction.DISPATCH,
                WoState.PENDING_ACCEPT,
                listOf(Guard.DISPATCH_RESULT_NON_EMPTY, Guard.TARGET_ACTIVE),
                writesHolder = true,
            ),
            // #7 接单（handler 认领或池成员认领）
            WoTransition(
                WoState.PENDING_ACCEPT,
                WoAction.ACCEPT,
                WoState.PROCESSING,
                listOf(Guard.HANDLER_OR_POOL_MEMBER),
                marksProcessingStart = true,
            ),
            // #8 退回池
            WoTransition(
                WoState.PENDING_ACCEPT,
                WoAction.RETURN_TO_POOL,
                WoState.PENDING_DISPATCH,
                listOf(Guard.HANDLER_OR_SUPERVISOR, Guard.REASON_REQUIRED),
                clearsHandler = true,
            ),
            // #9 转派（PENDING_ACCEPT/PROCESSING 双源）
            WoTransition(
                WoState.PENDING_ACCEPT,
                WoAction.TRANSFER,
                WoState.PENDING_ACCEPT,
                listOf(Guard.HANDLER_OR_SUPERVISOR, Guard.REASON_REQUIRED, Guard.TARGET_ACTIVE),
                writesHolder = true,
            ),
            WoTransition(
                WoState.PROCESSING,
                WoAction.TRANSFER,
                WoState.PENDING_ACCEPT,
                listOf(Guard.HANDLER_OR_SUPERVISOR, Guard.REASON_REQUIRED, Guard.TARGET_ACTIVE),
                writesHolder = true,
            ),
            // #10 关闭（reason 可空缺省 RESOLVED）
            WoTransition(
                WoState.PROCESSING,
                WoAction.CLOSE,
                WoState.CLOSED,
                listOf(Guard.HANDLER_OR_SUPERVISOR),
                terminalReason = WoCloseReason.RESOLVED,
            ),
            // #11 取消（三源；申请人仅前两态、主管任意在途）
            WoTransition(
                WoState.PENDING_DISPATCH,
                WoAction.CANCEL,
                WoState.CANCELLED,
                listOf(Guard.APPLICANT_OR_SUPERVISOR, Guard.REASON_REQUIRED),
                terminalReason = WoCloseReason.OTHER,
            ),
            WoTransition(
                WoState.PENDING_ACCEPT,
                WoAction.CANCEL,
                WoState.CANCELLED,
                listOf(Guard.APPLICANT_OR_SUPERVISOR, Guard.REASON_REQUIRED),
                terminalReason = WoCloseReason.OTHER,
            ),
            WoTransition(
                WoState.PROCESSING,
                WoAction.CANCEL,
                WoState.CANCELLED,
                listOf(Guard.HANDLER_OR_SUPERVISOR, Guard.REASON_REQUIRED),
                terminalReason = WoCloseReason.OTHER,
            ),
        )

    /** 迁移表外一律 40901（不可跳级；终态出边零由表自然保证——CLOSED/CANCELLED 无 from 行） */
    fun resolve(
        from: WoState,
        action: WoAction,
    ): WoTransition? = transitions.firstOrNull { it.from == from && it.action == action }

    /** 可用动作集（命令面提示/前端按钮态；终态恒空） */
    fun availableActions(from: WoState): List<WoAction> = transitions.filter { it.from == from }.map { it.action }

    /** 终态判定（不变式 3 的状态面） */
    fun isTerminal(state: WoState): Boolean = state == WoState.CLOSED || state == WoState.CANCELLED
}
