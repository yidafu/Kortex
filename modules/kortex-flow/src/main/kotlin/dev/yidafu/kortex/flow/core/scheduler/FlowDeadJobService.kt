package dev.yidafu.kortex.flow.core.scheduler

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import java.time.OffsetDateTime

/**
 * 死信作业视图（管理面响应源——作业读面的核心形态；wire 投影在协议层单点映射）。
 * `state` / `type` 保持词表名文本：作业态与作业类型的分码口径由作业表列值单源，核心不另造枚举。
 */
data class DeadJobView(
    val id: Long,
    val type: String,
    val instanceId: String,
    val businessKey: String,
    val state: String,
    val dueAt: OffsetDateTime,
    val lockOwner: String?,
    val retryCount: Int,
)

/**
 * 死信管理面（F5——重放 / 丢弃）。
 *
 * 两条动作同型 = 「命令 + 命令后回读」：写经命令面（身份闸在守卫、CAS 在聚合刷写），响应经作业
 * 读面。协议层因此不再持作业仓、事务原语与管理员闸——它只剩身份提取与词表映射。
 */
class FlowDeadJobService(
    private val dispatcher: CommandDispatcher,
    private val jobOps: FlowJobOpsRepository,
    private val tx: TransactionExecutor,
) {
    /** 死信重放：DEAD → READY，到期时刻重排到当下立即入队（非 DEAD / 非管理员在命令面分码） */
    fun replay(
        jobId: Long,
        actor: String,
        idemKey: String? = null,
    ): DeadJobView {
        dispatcher.dispatch(FlowCommand.ReplayDeadJob(jobId, actor, idemKey))
        return viewOf(jobId)
    }

    /** 死信丢弃：DEAD → DONE 终结，作业不再被认领（死因计数与历史行保持原样） */
    fun discard(
        jobId: Long,
        actor: String,
        idemKey: String? = null,
    ): DeadJobView {
        dispatcher.dispatch(FlowCommand.DiscardDeadJob(jobId, actor, idemKey))
        return viewOf(jobId)
    }

    /** 命令后回读（回执只证明命令落定，响应要报当前态——回读缺位 = 并发窗口，如实报而不冒充） */
    private fun viewOf(jobId: Long): DeadJobView =
        tx
            .inTransaction { jobOps.findJob(jobId) }
            ?.let { row ->
                DeadJobView(
                    id = row.id,
                    type = row.type,
                    instanceId = row.instanceId,
                    businessKey = row.businessKey,
                    state = row.state,
                    dueAt = row.dueAt,
                    lockOwner = row.lockOwner,
                    retryCount = row.retryCount,
                )
            }
            ?: throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "作业行已终结或不存在")
}
