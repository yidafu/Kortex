package dev.yidafu.kortex.flow.core.kernel.engine

import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.TimeoutJobPayload
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.Vote
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/*
 * 执行树行对象（列集的内核内存形态——Table + Row 载体定式：纯数据行 + 伴生持久化接触点，
 * 持久化栈替换时行类型存活）。列集与 kx_flow_* 表逐列对齐；id 由 RowIdSequence 分配。
 */

/** 作用域类型（kx_flow_execution.scope——打回域级打断边界）*/
enum class ScopeType {
    PROCESS,
    SUBPROCESS,
}

/** MI 角色（kx_flow_activity_inst.mi_role） */
enum class MiRole {
    PARENT,
    CHILD,
}

/** 执行行（kx_flow_execution——token 载体；根执行 = 流程实例标识） */
data class ExecutionRow(
    val id: Long,
    val instanceId: String,
    val parentExecutionId: Long?,
    /** 仅根执行持有（UQ uk_flow_business_key——一单据一实例终身制）*/
    val businessKey: String?,
    /** 当前停留活动（等待点）；瞬态过渡不落库（原位推进） */
    var activityId: String?,
    var scope: ScopeType,
    var state: ExecutionState,
    var isActive: Boolean,
    val startedAt: Instant,
    var endedAt: Instant? = null,
    var rev: Long = 0,
    /** 发起人快照（RECALL 发起人守卫单源；列集增补位——落 Exposed 时补列，设计回填注记）*/
    var startedBy: String? = null,
    /**
     * 实例头 IR（仅根执行行非空——规则 3 在途钉快照；kx_flow_execution.def_key / process_version /
     * ir_json 三列承载，ExposedExecutionStore 随 InstanceBinding 落库。设计回填注记：列集增补位）。
     */
    var irJson: ProcessIr? = null,
    /** 命令内原位推进的乐观锁预期（mutate 前快照，flush 时 CAS 校验） */
    var expectedRev: Long = 0,
) {
    val isRoot: Boolean get() = parentExecutionId == null

    /** 终值判定委 `ExecutionState.isFinal`（单源——读面 SQL 谓词与内核行对象同一词表切分） */
    val isTerminal: Boolean get() = state.isFinal
}

/** 活动实例行（kx_flow_activity_inst——join 与 MI 的串行化点） */
data class ActivityInstRow(
    val id: Long,
    val instanceId: String,
    var executionId: Long,
    var activityId: String,
    var parentInstId: Long? = null,
    var miRole: MiRole? = null,
    var miIndex: Int? = null,
    var state: ActivityInstState = ActivityInstState.ACTIVE,
    /** join 语义：该活动为 join 时 = 入度基数（V1 配平保证）；其余 null */
    var forkBase: Int? = null,
    var arrivedCount: Int = 0,
    /** MI 计数四列（MI 父行非空——同事务更新，串行化点）*/
    var miTotal: Int = 0,
    var miActive: Int = 0,
    var miCompleted: Int = 0,
    var miReject: Int = 0,
    var miRemainingAssignees: List<String>? = null,
    var enteredAt: Instant,
    var completedAt: Instant? = null,
    var rev: Long = 0,
    var expectedRev: Long = 0,
)

/** 任务行（kx_flow_task） */
data class TaskRow(
    val id: Long,
    val instanceId: String,
    val activityInstId: Long,
    val businessKey: String,
    val nodeKey: String,
    val nodeName: String?,
    var assignee: String? = null,
    var candidateUsers: List<String> = emptyList(),
    var candidateGroups: List<String> = emptyList(),
    var state: TaskState = TaskState.CREATED,
    var vote: Vote? = null,
    var comment: String? = null,
    var miInstId: Long? = null,
    var claimAt: Instant? = null,
    var completeAt: Instant? = null,
    var idempotencyKey: String? = null,
    /** R12-c 任务表单 seed（kx_flow_task.seed_json——onTaskCreated 钩子产物；展示面载荷非引擎变量，I5 同款） */
    var seedJson: JsonElement? = null,
    var rev: Long = 0,
    var expectedRev: Long = 0,
)

/** 作业行（kx_flow_job——FL4 DB 持久化；锁主 / 锁期 / 认领归调度器，内核只写 DONE）*/
data class JobRow(
    val id: Long,
    val instanceId: String,
    val type: JobType,
    /** 触发节点（MIGRATE 重映射目标） */
    var nodeKey: String,
    /** 挂接的活动键（边界定时 = 宿主；超时动作 = 任务节点；中间定时 = 自身节点；MIGRATE 重映射） */
    var attachedToKey: String,
    val taskId: Long? = null,
    /** 到期时刻（死信重放按管理动作重排——随 [rev] CAS 整行写回，不再有绕过聚合的裸 UPDATE） */
    var dueAt: Instant,
    /** 边界作业中断位（cancelActivity） */
    val cancelActivity: Boolean = false,
    var payload: TimeoutJobPayload? = null,
    var state: JobState = JobState.READY,
    var lockOwner: String? = null,
    var retryCount: Int = 0,
    var rev: Long = 0,
    var expectedRev: Long = 0,
) {
    val isTimer: Boolean get() = type == JobType.TIMER
}

/** 转移日志行（kx_flow_transition_log——append-only 业务审计权威；明细 JSONB） */
data class TransitionLogRow(
    val instanceId: String,
    val businessKey: String,
    val trigger: Trigger,
    val fromRef: String? = null,
    val toRef: String? = null,
    val detail: JsonObject,
    val at: Instant,
)

/** 活动历史行（kx_flow_hi_activity——同步写 FL5；瞬态节点照记 entered = completed 同刻）*/
data class HiActivityRow(
    val instanceId: String,
    val activityId: String,
    val executionId: Long,
    val enteredAt: Instant,
    val completedAt: Instant,
    val finalState: ActivityInstState?,
)

/** 任务历史行（kx_flow_hi_task——含 vote / comment） */
data class HiTaskRow(
    val instanceId: String,
    val nodeKey: String,
    val taskId: Long,
    val assignee: String?,
    val vote: Vote?,
    val comment: String?,
    val completedAt: Instant,
)

/** 作业历史行（kx_flow_hi_job——含重试轨迹 outcomes） */
data class HiJobRow(
    val instanceId: String,
    val jobId: Long,
    val nodeKey: String,
    val outcome: String,
    val at: Instant,
)

/** 取消集（CancelSet：子任务行 / 子活动实例行 / 挂接 job / 子执行——取消枚举单点）*/
data class CancelSet(
    val executions: List<ExecutionRow>,
    val activityInsts: List<ActivityInstRow>,
    val tasks: List<TaskRow>,
    val jobs: List<JobRow>,
)
