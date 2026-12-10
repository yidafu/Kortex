package dev.yidafu.kortex.flow.core.kernel.command

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.handlers.AddSignHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.BoundaryTimerFireHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.ClaimHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.CommandHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.DiscardDeadJobHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.ForceTerminateHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.MigrateHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.RecallHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.RejectHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.RemoveSignHandler
import dev.yidafu.kortex.flow.core.kernel.command.handlers.ReplayDeadJobHandler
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
import dev.yidafu.kortex.flow.core.kernel.ports.FlowOperationsAccess
import dev.yidafu.kortex.flow.core.kernel.ports.RowIdSequence
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskResult
import dev.yidafu.kortex.flow.core.kernel.ports.SnapshotProjectionPort
import dev.yidafu.kortex.flow.core.kernel.ports.TaskFormHook
import dev.yidafu.kortex.intake.api.IdempotencyBegin
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.intake.api.IdempotencyScope
import java.security.MessageDigest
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
    /** R12-c 任务表单钩子（E18——缺省 null = 零挂点；注册通道）*/
    val taskHook: TaskFormHook? = null,
    /**
     * 服务任务同步直执执行器（T1 serviceTask 卡——缺省 noop 空成功：Harness / 差分驱动器零扰动；
     * 生产由 app 装配 SPI·HTTP 适配器覆盖）。缺省实现零依赖内联——不另设 defaults 类。
     */
    val serviceTaskExecutor: ServiceTaskExecutorPort =
        ServiceTaskExecutorPort { ServiceTaskResult.NOOP_SUCCESS },
    /**
     * 流程运维资格端口（跳步 / 强终 / 死信处置这类管理型命令的守卫问它）。
     * 缺省 **fail-closed**：装配方没显式给供给者时人人非管理员，命令一律 409/IDENTITY——
     * 宁可管理员操作在缺装配时不可用，也不静默降级成「谁都能运维别人的单据」。
     */
    val operationsAccess: FlowOperationsAccess = FlowOperationsAccess { false },
)

/** 事务边界端口（app 装配 = Spring @Transactional 桥；单测直跑）；web / 调度器 / 迁移全经此（I6） */
interface TransactionExecutor {
    fun <R> inTransaction(block: () -> R): R
}

/**
 * 命令派发器（Dispatcher 管线——FL3 代码化，唯一入口）：
 * 幂等 replay/begin（独立短事务——平台切面序）→ repeat(重试上限) { tx { 钉 IR + 重载聚合 →
 * Guard → handler → 聚合规范序 flush → 事件事务尾 flush } → 幂等 complete } →
 * 冲突重试（重载即天然串行化点）/ 耗尽 40964 显式失败。
 */
class CommandDispatcher(
    private val deps: KernelDeps,
) {
    fun dispatch(command: FlowCommand): CommandReceipt {
        val idemKey = command.idemKey
        var idemRecordId: String? = null
        if (idemKey != null) {
            // intake.api 三结果型（C2 收编）：旧 InFlight 40902 独立码随 Conflict 合并退役；flow 命令
            // 幂等 scope 归 GENERIC（旧 "flow:XXX" 操作类别标记随值域收窄三值退役）
            when (val outcome = deps.idempotency.begin(idemKey, command.actor, IdempotencyScope.GENERIC, digestOf(command))) {
                is IdempotencyBegin.Replay -> {
                    return decodeReplay(outcome.responseSnapshot)
                }

                IdempotencyBegin.Conflict -> {
                    throw KortexException(ErrorCodes.IDEMPOTENCY_DIGEST_MISMATCH, "幂等键冲突（同键异摘要或处理中超时）：$idemKey")
                }

                is IdempotencyBegin.FirstTime -> {
                    idemRecordId = outcome.recordId
                }
            }
        }
        var lastConflict = OptimisticConflictException("未发生")
        repeat(deps.config.commandRetryMax + 1) {
            try {
                val receipt =
                    deps.tx.inTransaction {
                        // 反查装载在命令事务内（任务/作业/活动实例族 store 直读与聚合重载同一连接——
                        // 切片 D F2：store 实装后反查面必须吃事务上下文，裸调用无连接语义）
                        val businessKey = resolveBusinessKey(command)
                        if (businessKey == null) {
                            // 调度器命令作业已消亡（崩溃窗口③后：job DONE 不再认领）——job DONE 单次语义幂等出口
                            goneReceiptOf(command)
                        } else {
                            val ctx = contextOf(command, businessKey)
                            CommandGuard.check(command, ctx)
                            val receipt = handlerOf(command).apply(ctx)
                            ctx.aggregate.flush(deps.store)
                            ctx.events.flush()
                            receipt
                        }
                    }
                completeIdempotency(receipt, idemRecordId)
                return receipt
            } catch (e: OptimisticConflictException) {
                // 三出口之重试臂：重载受影响子树 → 前置校验自然消化竞态（重试语义；无 sleep）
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
            is FlowCommand.Start -> {
                command.businessKey
            }

            is FlowCommand.Claim -> {
                requireTaskKey(command.taskId)
            }

            is FlowCommand.TaskComplete -> {
                requireTaskKey(command.taskId)
            }

            is FlowCommand.Reject -> {
                requireTaskKey(command.taskId)
            }

            is FlowCommand.Transfer -> {
                requireTaskKey(command.taskId)
            }

            is FlowCommand.AddSign -> {
                requireTaskKey(command.taskId)
            }

            is FlowCommand.RemoveSign -> {
                requireTaskKey(command.taskId)
            }

            is FlowCommand.BoundaryTimerFire -> {
                deps.store.jobBusinessKey(command.jobId)
            }

            is FlowCommand.TimeoutAction -> {
                deps.store.jobBusinessKey(command.jobId)
            }

            is FlowCommand.Skip -> {
                deps.store.activityInstBusinessKey(command.sourceActivityInstId)
                    ?: throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "活动实例不存在：${command.sourceActivityInstId}")
            }

            is FlowCommand.ForceTerminate -> {
                command.businessKey
            }

            is FlowCommand.Recall -> {
                command.businessKey
            }

            is FlowCommand.Suspend -> {
                command.businessKey
            }

            is FlowCommand.Resume -> {
                command.businessKey
            }

            is FlowCommand.Migrate -> {
                command.businessKey
            }

            // 死信管理两命令的作业必须在册：写走聚合 CAS，作业不在册 = 管理动作落空 40950，
            // 不走调度器命令的 JOB_GONE 幂等出口（那条语义是「作业已消亡即无需再做」）
            is FlowCommand.ReplayDeadJob -> {
                requireJobKey(command.jobId)
            }

            is FlowCommand.DiscardDeadJob -> {
                requireJobKey(command.jobId)
            }
        }

    private fun requireTaskKey(taskId: Long): String =
        deps.store.taskBusinessKey(taskId)
            ?: throw KortexException(FlowErrorCodes.TASK_NOT_FOUND, "任务不存在：$taskId")

    /** 死信命令的作业反查（缺位分码与协议面原口径同：40950 + `作业不存在：#id`） */
    private fun requireJobKey(jobId: Long): String =
        deps.store.jobBusinessKey(jobId)
            ?: throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "作业不存在：#$jobId")

    /**
     * 命令上下文（CommandContext 构造：钉 IR + 重载聚合——重载集 ⊇ 写集，T0 整实例重载）。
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
                if (command.releaseId == null) {
                    deps.definitions.latestPublished(command.defKey)
                } else {
                    deps.definitions.publishedForRelease(command.defKey, command.releaseId)
                } ?: throw KortexException(FlowErrorCodes.DEF_NOT_FOUND, "无可用的已发布流程版本：${command.defKey}")
            return CommandContext(command, def.ir, def.version, ExecutionAggregate(snapshot, deps.ids), deps, def.suspended)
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
            is FlowCommand.ReplayDeadJob -> ReplayDeadJobHandler
            is FlowCommand.DiscardDeadJob -> DiscardDeadJobHandler
        }

    // ---- 幂等 ----

    private fun completeIdempotency(
        receipt: CommandReceipt,
        recordId: String?,
    ) {
        // recordId 为空 = 命令未携幂等键（begin 未发生——FirstTime 与键共生，无键即无 recordId）；
        // abandon 不经内核绑定（纯 JVM 纪律）——业务回滚场景由 impl PROCESSING 回收 + 5s 轮询兜底
        val id = recordId ?: return
        deps.idempotency.complete(id, encodeReceipt(receipt).toString(), 200)
    }

    private fun encodeReceipt(receipt: CommandReceipt): JsonElement =
        KJson.default.encodeToJsonElement(CommandReceipt.serializer(), receipt)

    private fun decodeReplay(snapshot: String): CommandReceipt {
        val parsed =
            runCatching { KJson.default.parseToJsonElement(snapshot) }.getOrElse {
                throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "幂等回放快照损坏（DONE 快照非法 JSON）")
            }
        return KJson.default.decodeFromJsonElement(CommandReceipt.serializer(), parsed)
    }

    /**
     * 命令摘要（幂等冲突检测锚——kx_idempotency_record.request_hash VARCHAR(64)：T0 期 toString()
     * 直存为潜伏缺陷，测试 Fake 无列宽校验未及爆，真库首跑 98>64 实证；sha256 hex 恰 64。
     * 摘要输入 = 命令全字段形态（同键异体 → 409xx 冲突语义不变）。
     */
    private fun digestOf(command: FlowCommand): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(command.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    /**
     * 空锚出口：只服务两条调度器命令——作业已消亡（崩溃窗口③后 job DONE 不再认领）时的单次语义回执。
     *
     * 不变式（新增作业族命令时必须守住）：`resolveBusinessKey` 对不存在的行**抛 40950** 而不是返回
     * null——只有 BoundaryTimerFire / TimeoutAction 允许返回 null。返回 null 的新命令落到最后的
     * 兜底臂 = 显式防御出口（50001）：**不猜它的回执**。此前这里是把命令强转成 TimeoutAction，
     * 新命令忘了在此列名就会在运行期变 `ClassCastException`——一个假象「作业已消亡」的回执（幂等表
     * 就此记成成功）比一次显式失败更难查。要么在这里显式列出自己的回执，要么改抛错。
     */
    private fun goneReceiptOf(command: FlowCommand): CommandReceipt =
        when (command) {
            is FlowCommand.BoundaryTimerFire -> {
                CommandReceipt("BOUNDARY_FIRE", "", mapOf("jobId" to command.jobId.toString(), "outcome" to "JOB_GONE"))
            }

            is FlowCommand.TimeoutAction -> {
                CommandReceipt("TIMEOUT_ACTION", "", mapOf("jobId" to command.jobId.toString(), "outcome" to "JOB_GONE"))
            }

            else -> {
                throw KortexException(
                    FlowErrorCodes.KERNEL_DEFENSIVE,
                    "命令 ${command::class.simpleName} 的 businessKey 解析返回 null，却没有声明空锚回执——" +
                        "resolveBusinessKey 只允许调度器命令返回 null",
                )
            }
        }
}
