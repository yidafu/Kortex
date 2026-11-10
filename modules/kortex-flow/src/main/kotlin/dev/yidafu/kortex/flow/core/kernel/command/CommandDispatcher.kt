package dev.yidafu.kortex.flow.core.kernel.command

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.idempotency.IdempotencyOutcome
import dev.yidafu.kortex.common.idempotency.IdempotencyPort
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.handlers.AddSignHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.BoundaryTimerFireHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.ClaimHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.CommandHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.ForceTerminateHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.MigrateHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.RecallHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.RejectHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.RemoveSignHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.ResumeHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.SkipHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.StartHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.SuspendHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.TaskCompleteHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.TimeoutActionHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.TransferHandler
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.core.kernel.engine.OptimisticConflictException
import dev.yidafu.kortex.flow.core.kernel.ports.AssignmentPort
import dev.yidafu.kortex.flow.core.kernel.ports.ConditionEvaluatorPort
import dev.yidafu.kortex.flow.core.kernel.ports.DefinitionSnapshotPort
import dev.yidafu.kortex.flow.core.kernel.ports.EventPublisherPort
import dev.yidafu.kortex.flow.core.kernel.ports.FlowClock
import dev.yidafu.kortex.flow.core.kernel.ports.RowIdSequence
import dev.yidafu.kortex.flow.core.kernel.ports.SnapshotProjectionPort
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

/**
 * 命令依赖束（内核端口集合——FlowKernel / app 装配 / 差分驱动器共用单一装配面）。
 */
data class KernelDeps(
    val store: ExecutionStore,
    val definitions: DefinitionSnapshotPort,
    val clock: FlowClock,
    val evaluator: ConditionEvaluatorPort,
    val assignment: AssignmentPort,
    val snapshotPort: SnapshotProjectionPort,
    val publisher: EventPublisherPort,
    val ids: RowIdSequence,
    val idempotency: IdempotencyPort,
    val tx: TransactionExecutor,
    val config: KernelConfig = KernelConfig(),
)

/** 事务边界端口（app 装配 = Spring @Transactional 桥；单测直跑）；web / 调度器 / 迁移全经此（I6） */
interface TransactionExecutor {
    fun <R> inTransaction(block: () -> R): R
}

/**
 * 命令派发器（§2.5.6 Dispatcher 管线——FL3 代码化，唯一入口）：
 * 幂等 replay/begin（独立短事务——平台切面序）→ repeat(重试上限) { tx { 钉 IR + 重载聚合 →
 * Guard → handler → 聚合规范序 flush → 事件事务尾 flush } → 幂等 complete } →
 * 冲突重试（重载即天然串行化点）/ 耗尽 40964 显式失败。
 */
class CommandDispatcher(
    private val deps: KernelDeps,
) {
    fun dispatch(command: FlowCommand): CommandReceipt {
        val idemKey = command.idemKey
        if (idemKey != null) {
            when (val outcome = deps.idempotency.begin(idemKey, command.actor, scopeOf(command), digestOf(command))) {
                is IdempotencyOutcome.Replay -> return decodeReplay(outcome.responseSnapshot)
                IdempotencyOutcome.Proceed -> Unit
                IdempotencyOutcome.DigestMismatch ->
                    throw KortexException(ErrorCodes.IDEMPOTENCY_DIGEST_MISMATCH, "幂等键同键异摘要：$idemKey")
                IdempotencyOutcome.InFlight ->
                    throw KortexException(ErrorCodes.VERSION_CONFLICT, "幂等键并发重入（PROCESSING 未超时）：$idemKey")
            }
        }
        val businessKey = resolveBusinessKey(command)
        if (businessKey == null) {
            // 调度器命令作业已消亡（崩溃窗口③后：job DONE 不再认领）——job DONE 单次语义幂等出口
            return goneReceiptOf(command)
        }
        var lastConflict = OptimisticConflictException("未发生")
        repeat(deps.config.commandRetryMax + 1) {
            try {
                val receipt =
                    deps.tx.inTransaction {
                        val ctx = contextOf(command, businessKey)
                        CommandGuard.check(command, ctx)
                        val receipt = handlerOf(command).apply(ctx)
                        ctx.aggregate.flush(deps.store)
                        ctx.events.flush()
                        receipt
                    }
                completeIdempotency(command, receipt)
                return receipt
            } catch (e: OptimisticConflictException) {
                // 三出口之重试臂：重载受影响子树 → 前置校验自然消化竞态（§2.5.1 重试语义；无 sleep）
                lastConflict = e
            }
        }
        throw KortexException(
            FlowErrorCodes.CONCURRENT_MODIFICATION,
            "命令乐观锁重试耗尽（40964）：${command::class.simpleName}；last = ${lastConflict.message}",
        )
    }

    // ---- 装载 ----

    /** 命令 → businessKey（任务族反查 40414 / SKIP 40950；作业族 null = 已消亡幂等出口） */
    private fun resolveBusinessKey(command: FlowCommand): String? =
        when (command) {
            is FlowCommand.Start -> command.businessKey
            is FlowCommand.Claim -> requireTaskKey(command.taskId)
            is FlowCommand.TaskComplete -> requireTaskKey(command.taskId)
            is FlowCommand.Reject -> requireTaskKey(command.taskId)
            is FlowCommand.Transfer -> requireTaskKey(command.taskId)
            is FlowCommand.AddSign -> requireTaskKey(command.taskId)
            is FlowCommand.RemoveSign -> requireTaskKey(command.taskId)
            is FlowCommand.BoundaryTimerFire -> deps.store.jobBusinessKey(command.jobId)
            is FlowCommand.TimeoutAction -> deps.store.jobBusinessKey(command.jobId)
            is FlowCommand.Skip ->
                deps.store.activityInstBusinessKey(command.sourceActivityInstId)
                    ?: throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "活动实例不存在：${command.sourceActivityInstId}")
            is FlowCommand.ForceTerminate -> command.businessKey
            is FlowCommand.Recall -> command.businessKey
            is FlowCommand.Suspend -> command.businessKey
            is FlowCommand.Resume -> command.businessKey
            is FlowCommand.Migrate -> command.businessKey
        }

    private fun requireTaskKey(taskId: Long): String =
        deps.store.taskBusinessKey(taskId)
            ?: throw KortexException(FlowErrorCodes.TASK_NOT_FOUND, "任务不存在：$taskId")

    /**
     * 命令上下文（§2.5.5 CommandContext 构造：钉 IR + 重载聚合——重载集 ⊇ 写集，T0 整实例重载）。
     * START 例外：实例尚不存在为合法前提（重复发起由 Guard 40961 拦），空聚合 + 发布版 IR；
     * 其余命令实例缺失 = 40413。
     */
    private fun contextOf(
        command: FlowCommand,
        businessKey: String,
    ): CommandContext {
        val snapshot = deps.store.loadInstance(businessKey)
        if (command is FlowCommand.Start) {
            val def =
                deps.definitions.latestPublished(command.defKey)
                    ?: throw KortexException(FlowErrorCodes.DEF_NOT_FOUND, "定义无已发布版本：${command.defKey}")
            return CommandContext(command, def.ir, def.version, ExecutionAggregate(snapshot, deps.ids), deps)
        }
        val loaded =
            snapshot
                ?: throw KortexException(FlowErrorCodes.INSTANCE_NOT_FOUND, "实例不存在：$businessKey")
        return CommandContext(command, loaded.ir, loaded.version, ExecutionAggregate(loaded, deps.ids), deps)
    }

    private fun handlerOf(command: FlowCommand): CommandHandler =
        when (command) {
            is FlowCommand.Start -> StartHandler
            is FlowCommand.Claim -> ClaimHandler
            is FlowCommand.TaskComplete -> TaskCompleteHandler
            is FlowCommand.Reject -> RejectHandler
            is FlowCommand.BoundaryTimerFire -> BoundaryTimerFireHandler
            is FlowCommand.TimeoutAction -> TimeoutActionHandler
            is FlowCommand.Skip -> SkipHandler
            is FlowCommand.ForceTerminate -> ForceTerminateHandler
            is FlowCommand.Recall -> RecallHandler
            is FlowCommand.Suspend -> SuspendHandler
            is FlowCommand.Resume -> ResumeHandler
            is FlowCommand.AddSign -> AddSignHandler
            is FlowCommand.RemoveSign -> RemoveSignHandler
            is FlowCommand.Transfer -> TransferHandler
            is FlowCommand.Migrate -> MigrateHandler
        }

    // ---- 幂等 ----

    private fun completeIdempotency(
        command: FlowCommand,
        receipt: CommandReceipt,
    ) {
        val key = command.idemKey ?: return
        deps.idempotency.complete(key, command.actor, encodeReceipt(receipt))
    }

    private fun encodeReceipt(receipt: CommandReceipt): JsonElement =
        KJson.default.encodeToJsonElement(CommandReceipt.serializer(), receipt)

    private fun decodeReplay(snapshot: JsonElement?): CommandReceipt {
        if (snapshot == null) {
            throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "幂等回放快照缺失（DONE 无 response_snapshot）")
        }
        return KJson.default.decodeFromJsonElement(CommandReceipt.serializer(), snapshot)
    }

    private fun digestOf(command: FlowCommand): String = command.toString()

    private fun scopeOf(command: FlowCommand): String = "flow:${command::class.simpleName}"

    private fun goneReceiptOf(command: FlowCommand): CommandReceipt =
        when (command) {
            is FlowCommand.BoundaryTimerFire ->
                CommandReceipt("BOUNDARY_FIRE", "", mapOf("jobId" to command.jobId.toString(), "outcome" to "JOB_GONE"))
            else ->
                CommandReceipt(
                    "TIMEOUT_ACTION",
                    "",
                    mapOf("jobId" to (command as FlowCommand.TimeoutAction).jobId.toString(), "outcome" to "JOB_GONE"),
                )
        }
}
