package dev.yidafu.kortex.flow.core.kernel.command

import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.Vote
import kotlinx.serialization.Serializable

/**
 * 命令目录（逐一成命令对象 + 命令元数据——幂等 scope / 审计 trigger）。
 * 一切状态变更 = 命令（I6 无旁路：web / 调度器 / SLA 回调 / 迁移全经 CommandDispatcher）。
 *
 * 幂等键通道（I2 双通道）：web / SLA 回调族命令携 [idemKey]；调度器命令（Job 族）无键——
 * job DONE 单次语义即幂等。
 */
sealed interface FlowCommand {
    /** 操作人（X-Actor-Id；SYSTEM 通道 = sys:* 机器主体 R5） */
    val actor: String

    /** 幂等键（null = 调度器命令——job DONE 单次语义即幂等） */
    val idemKey: String?

    /**
     * START 启动。
     *
     * [releaseId] = 联合发布快照钉版（R15-6 ——发起入口解析 (formKey, processDefKey) 最新台账行
     * 产物；null = 无联合发布基线〔独立表单 / 纯审批流程 / 存量实例〕，回落 form_version + process_version
     * 既有语义）。审计摘要随全字段 toString() 变化——START 幂等键短生命周期，无历史比对依赖。
     */
    data class Start(
        val businessKey: String,
        val defKey: String,
        override val actor: String,
        override val idemKey: String? = null,
        val releaseId: String? = null,
    ) : FlowCommand

    /** CLAIM 签收（CREATED → CLAIMED + 候选集清空） */
    data class Claim(
        val taskId: Long,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    /** TASK_COMPLETE 任务完成（带 vote；MI 子任务 = 计数推进 + 收敛评估） */
    data class TaskComplete(
        val taskId: Long,
        val vote: Vote,
        val comment: String? = null,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    /** REJECT 打回（complete vote = REJECT 触发；域级打断；意见必填）*/
    data class Reject(
        val taskId: Long,
        val targetNodeKey: String,
        val comment: String,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    /** BOUNDARY_TIMER_FIRE 边界定时触发（调度器命令——无幂等键，job DONE 防重） */
    data class BoundaryTimerFire(
        val jobId: Long,
        override val actor: String = SYSTEM_ACTOR,
        override val idemKey: String? = null,
        val leaseOwner: String? = null,
    ) : FlowCommand

    /** TIMEOUT_ACTION 超时动作（M4③；调度器命令） */
    data class TimeoutAction(
        val jobId: Long,
        override val actor: String = SYSTEM_ACTOR,
        override val idemKey: String? = null,
        val leaseOwner: String? = null,
    ) : FlowCommand

    /** SKIP 跳步（web 管理员；reason 必填——人工干预审计三问） */
    data class Skip(
        val sourceActivityInstId: Long,
        val targetNodeKey: String,
        val comment: String,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    /** FORCE_TERMINATE 强终（web 管理员；全树终值） */
    data class ForceTerminate(
        val businessKey: String,
        val comment: String,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    /** RECALL 撤回（发起人守卫 + reason 必填；撤回不可逆由终态守卫保证） */
    data class Recall(
        val businessKey: String,
        val comment: String,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    /** SUSPEND 挂起（作用域内执行级联 + READY 作业挂起位；幂等） */
    data class Suspend(
        val businessKey: String,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    /** RESUME 恢复（对称恢复；定时器不丢——作业仍在） */
    data class Resume(
        val businessKey: String,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    /** ADD_SIGN 加签（MI 计数扩张 + 子任务创建；M_OF_N 阈值随 total 重算） */
    data class AddSign(
        val taskId: Long,
        val addedAssignee: String,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    /** REMOVE_SIGN 减签（MI 计数收缩 + 子任务取消；M_OF_N 阈值随 total 重算） */
    data class RemoveSign(
        val taskId: Long,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    /** TRANSFER 转派（assignee CAS + 旧候选收口） */
    data class Transfer(
        val taskId: Long,
        val newAssignee: String,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    /** MIGRATE 迁移单单执行体（预检 BLOCKING = 本前置校验规则复用，dry-run 同规则单源）*/
    data class Migrate(
        val businessKey: String,
        val targetDefKey: String,
        val targetVersion: Int,
        val targetIr: ProcessIr,
        val activityMapping: Map<String, String>,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    /**
     * REPLAY_DEAD_JOB 死信重放（管理面 F5——DEAD → READY，到期时刻重排到当下立即入队）。
     * 写走聚合：rev CAS 随变更集落库，与调度器认领写互相失效化；管理闸在内核守卫，不在协议层。
     */
    data class ReplayDeadJob(
        val jobId: Long,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    /** DISCARD_DEAD_JOB 死信丢弃（管理面 F5——DEAD → DONE 终结不执行，作业不再被认领） */
    data class DiscardDeadJob(
        val jobId: Long,
        override val actor: String,
        override val idemKey: String? = null,
    ) : FlowCommand

    companion object {
        /** SYSTEM 通道操作人（AUTO_APPROVE / AUTO_REJECT / 调度器命令——R5 机器主体） */
        const val SYSTEM_ACTOR = "sys:flow-scheduler"
    }
}

/** 命令回执（幂等回放载体——@Serializable，complete 落 response_snapshot） */
@Serializable
data class CommandReceipt(
    val trigger: String,
    val businessKey: String,
    val summary: Map<String, String> = emptyMap(),
)
