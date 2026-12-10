package dev.yidafu.kortex.flow.core.kernel

/*
 * 内核态模型全集（生命周期 / 状态迁移矩阵）：
 * 落库行恒见 ACTIVE——READY→ACTIVE 同事务瞬态，查询面不见 READY；内核行对象
 * 直接以 ACTIVE 起步，READY 仅出现在 join 记账行的活跃唯一索引语义。
 */

/** 执行行状态（执行行状态机）*/
enum class ExecutionState {
    RUNNING,
    SUSPENDED,
    COMPLETED,
    TERMINATED,
    ;

    /**
     * 终值判定单源（内核行对象与读面 SQL 谓词共用同一词表切分——读面按名过滤时不得另列终值清单，
     * 否则新增终值只改一处 = 在途实例统计口径悄悄漏一类）。
     */
    val isFinal: Boolean get() = this == COMPLETED || this == TERMINATED
}

/** 活动实例状态（含取消分码——kx_flow_activity_inst.state 全集）*/
enum class ActivityInstState {
    ACTIVE,
    COMPLETED,

    /** join 记账行活跃态（uk_flow_join_active 部分唯一索引覆盖面） */
    READY,
    CANCELLED_BY_SHORT_CIRCUIT,
    CANCELLED_BY_REJECT_SCOPE,
    CANCELLED_BY_TIMEOUT,
    CANCELLED_BY_TERMINATE,
    CANCELLED_BY_SKIP,
    CANCELLED_BY_MIGRATE,
    ;

    val isCancelled: Boolean get() = name.startsWith("CANCELLED_")

    /** 终态（重载见终态 = 幂等命中或 40966 / 409，I4） */
    val isFinal: Boolean get() = this == COMPLETED || isCancelled
}

/** 任务状态（任务状态迁移矩阵；取消分码同活动实例）*/
enum class TaskState {
    CREATED,
    CLAIMED,
    COMPLETED,
    CANCELLED_BY_SHORT_CIRCUIT,
    CANCELLED_BY_REJECT_SCOPE,
    CANCELLED_BY_TIMEOUT,
    CANCELLED_BY_TERMINATE,
    CANCELLED_BY_SKIP,
    CANCELLED_BY_MIGRATE,
    ;

    val isCancelled: Boolean get() = name.startsWith("CANCELLED_")

    val isFinal: Boolean get() = this == COMPLETED || isCancelled
}

/** 作业状态（作业状态机：READY ⇄ SUSPENDED；READY → LOCKED → DONE/DEAD；LOCKED → READY 回收）*/
enum class JobState {
    READY,
    SUSPENDED,
    LOCKED,
    DONE,
    DEAD,
}

/** 作业类型（kx_flow_job.type：TIMER + 超时动作）*/
enum class JobType {
    /** 边界定时（中断 / 非中断）与中间定时捕获 */
    TIMER,

    /** M4③ 超时动作（payload = action + 目标任务） */
    TIMEOUT_ACTION,
}

/** 等待点原因（DockOrPass.Dock.wait）*/
enum class WaitReason {
    USER_TASK,
    MI,
    TIMER,
    JOIN,
    SUBPROCESS,
}

/** 转移日志 trigger 全集（kx_flow_transition_log.trigger；append-only 业务审计权威）*/
enum class Trigger {
    START,
    CLAIM,
    COMPLETE,
    REJECT_SCOPE,
    REJECT_TERMINATE,
    SKIP,
    FORCE_TERMINATE,
    SUSPEND,
    RESUME,
    RECALL,
    ADD_SIGN,
    REMOVE_SIGN,
    TRANSFER,
    BOUNDARY_FIRE,
    TIMEOUT_ACTION,
    MIGRATE,
}

/** 决策票（完成任务落 vote 列；AUTO_APPROVE / AUTO_REJECT SYSTEM 通道同型） */
enum class Vote {
    APPROVE,
    REJECT,
}

/** 守卫拒绝原因四类（M08 OperationGuard 同构——40950 DenyReason 随 data） */
enum class DenyReason {
    /** 单据态守卫（单据不存在 / 状态不允许） */
    DOCUMENT,

    /** 实例态守卫（挂起 / 终态 / 重复发起） */
    INSTANCE,

    /** 任务态守卫（已签收 / 已完成 / 已取消 / 操作未开放） */
    TASK,

    /** 身份守卫（非发起人 / 非候选 / 权限不足） */
    IDENTITY,
}

/** flow.* 事件词表（内核发射面首批最小集；词表只增不改）*/
object FlowEventTypes {
    const val INSTANCE_STARTED = "flow.instance.started"
    const val INSTANCE_COMPLETED = "flow.instance.completed"
    const val INSTANCE_TERMINATED = "flow.instance.terminated"
    const val INSTANCE_RECALLED = "flow.instance.recalled"
    const val INSTANCE_SUSPENDED = "flow.instance.suspended"
    const val INSTANCE_RESUMED = "flow.instance.resumed"
    const val INSTANCE_MIGRATED = "flow.instance.migrated"
    const val ACTIVITY_ENTERED = "flow.activity.entered"
    const val ACTIVITY_COMPLETED = "flow.activity.completed"
    const val ACTIVITY_CANCELLED = "flow.activity.cancelled"
    const val TASK_CREATED = "flow.task.created"
    const val TASK_CLAIMED = "flow.task.claimed"
    const val TASK_COMPLETED = "flow.task.completed"
    const val TASK_TRANSFERRED = "flow.task.transferred"
    const val TIMEOUT_ACTION = "flow.timeout.action"

    /** 服务任务执行事实（T1 serviceTask 卡——carrier/success/error/outputs 留痕；ACTIVITY_COMPLETED 保持单发） */
    const val SERVICE_EXECUTED = "flow.service.executed"
}

/** M4③ 超时动作作业载荷（kx_flow_job payload；TIMEOUT_ACTION 行；持久化序列化载体随 F2）*/
data class TimeoutJobPayload(
    val action: String,
    val taskId: Long? = null,
    val nodeKey: String? = null,
)
