package dev.yidafu.kortex.flow.core.scheduler

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository.ClaimedJob
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import org.slf4j.LoggerFactory

/*
 * F4 作业调度器最小面（FL4——DB 持久化作业 + JVM 内轮询器；§2.7 调度器细则）：
 * 认领（SKIP LOCKED）→ 新事务 dispatch(jobCommand)〔I6 无旁路——命令写集含 job DONE 单次语义〕→
 * 失败退避重试（base×2^n 封顶 30min）→ 超 retry-max 进 DEAD；锁过期回收重派（崩溃窗口①后②前）。
 * 心跳续期 / 容器 kill 专项 / 死信管理端点随 F4 全量批挂账；一期无定时触发源（种子模板不含定时
 * 节点）——扫描器落码 + 认领 IT 即达一期口径（切片 D 任务书 §P2-8）。
 */

/** 调度器配置（kortex.flow.scheduler.*——@ConfigurationProperties 装配随 app 批，缺省内置 §2.12） */
data class FlowSchedulerConfig(
    val enabled: Boolean = true,
    val pollIntervalMs: Long = 1000,
    val claimBatch: Int = 20,
    val lockTtlMs: Long = 60000,
    val retryMax: Int = 5,
    val retryBaseDelayMs: Long = 30000,
    val commandRetryMax: Int = 3,
)

/** 单轮认领结果（IT 断言载体） */
data class PollOutcome(
    val claimed: Int,
    val succeeded: Int,
    val retried: Int,
    val dead: Int,
)

class FlowJobScheduler(
    private val repo: FlowJobOpsRepository,
    private val dispatcher: CommandDispatcher,
    private val tx: dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor,
    private val config: FlowSchedulerConfig = FlowSchedulerConfig(),
) {
    private val log = LoggerFactory.getLogger(FlowJobScheduler::class.java)

    /**
     * 单轮：锁过期回收 → 到期认领 → 逐条命令派发（认领短事务 → 命令新事务——§2.5.6 接续协议）。
     * 命令乐观冲突（竞态已消）= 幂等出口不计失败；其余异常退避重试 / 死信。
     */
    fun pollOnce(): PollOutcome {
        var retried = 0
        var dead = 0
        var succeeded = 0
        val reclaimed = tx.inTransaction { repo.reclaimExpired(now()) }
        if (reclaimed > 0) log.info("flow scheduler reclaimed {} expired locks", reclaimed)
        // Same worker can reclaim the same job. Fence by a fresh batch token + job ID, not worker identity.
        val owner = UUID.randomUUID().toString()
        val claimed =
            tx.inTransaction {
                repo.claimDue(owner, now(), nowPlus(config.lockTtlMs), config.claimBatch)
            }
        for (jobId in claimed) {
            val job = tx.inTransaction { repo.loadJob(jobId) }
            if (job == null || job.lockOwner != owner) {
                succeeded++ // 已完成、被暂停或租约失效：无需重试。
                continue
            }
            when (processClaim(job, owner)) {
                ClaimOutcome.DONE -> succeeded++
                ClaimOutcome.RETRIED -> retried++
                ClaimOutcome.DEAD -> dead++
            }
        }
        return PollOutcome(claimed.size, succeeded, retried, dead)
    }

    @Volatile
    private var running = false

    /** 轮询线程句柄（每次 start 重建——stop 后线程已终止，复用单实例句柄二次 start 即 IllegalThreadStateException） */
    @Volatile
    private var thread: Thread? = null

    fun start() {
        if (!config.enabled || running) return
        // 重启路径：先收旧线程（中断打断退环途中的 sleep + 有界 join）再置 running——
        // 顺序反了旧线程会看见新 running 续环，双轮询线程并存
        thread?.let { old ->
            old.interrupt()
            old.join(JOIN_TIMEOUT_MS)
        }
        running = true
        thread =
            Thread(
                {
                    while (running) {
                        try {
                            pollOnce()
                        } catch (ex: Exception) {
                            log.warn("flow scheduler poll failed: {}", ex.message)
                        }
                        Thread.sleep(config.pollIntervalMs)
                    }
                },
                "flow-job-scheduler",
            ).also {
                it.isDaemon = true
                it.start()
            }
    }

    fun stop() {
        running = false
        // 打断退环途中的 sleep——加速线程终止（pollOnce 内 DB 操作不受中断影响，loop 条件收口）
        thread?.interrupt()
    }

    /** 轮询运行态（只读）——启停语义的可观测位：IT 断言与运维探针共用，不触碰线程句柄。 */
    fun isRunning(): Boolean = running

    // ------------------------------------------------------------ 内部装配

    private enum class ClaimOutcome { DONE, RETRIED, DEAD }

    private fun processClaim(
        job: ClaimedJob,
        owner: String,
    ): ClaimOutcome {
        val command =
            when (job.type) {
                "TIMER" -> FlowCommand.BoundaryTimerFire(jobId = job.id, leaseOwner = owner)
                "TIMEOUT_ACTION" -> FlowCommand.TimeoutAction(jobId = job.id, leaseOwner = owner)
                else -> return deadLetter(job, owner)
            }
        try {
            dispatcher.dispatch(command)
            return ClaimOutcome.DONE
        } catch (ex: KortexException) {
            // 挂起与作业派发竞争：挂起事务已吊销租约，不应消耗失败次数或打错误日志。
            if (ex.errorCode == FlowErrorCodes.INSTANCE_SUSPENDED) return ClaimOutcome.DONE
            log.warn("flow job dispatch failed: jobId={} type={} err={}", job.id, job.type, ex.message)
        } catch (ex: Exception) {
            log.warn("flow job dispatch failed: jobId={} type={} err={}", job.id, job.type, ex.message)
        }
        if (job.retryCount >= config.retryMax) return deadLetter(job, owner)
        val count = job.retryCount + 1
        val updated = tx.inTransaction { repo.markRetry(job.id, owner, count, backoffDue(count)) }
        return if (updated) ClaimOutcome.RETRIED else ClaimOutcome.DONE
    }

    private fun deadLetter(
        job: ClaimedJob,
        owner: String,
    ): ClaimOutcome {
        if (!tx.inTransaction { repo.markDead(job.id, owner) }) return ClaimOutcome.DONE
        log.warn("flow job dead-lettered: jobId={} type={} retries={}", job.id, job.type, job.retryCount)
        return ClaimOutcome.DEAD
    }

    /** 退避基值 2^n 封顶 30min（消息域同型口径，§2.7） */
    private fun backoffDue(retryCount: Int): OffsetDateTime {
        val capped = retryCount.coerceAtMost(8)
        val delay = config.retryBaseDelayMs * (1L shl capped)
        return nowPlus(delay.coerceAtMost(MAX_BACKOFF_MS))
    }

    private fun now(): OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC)

    private fun nowPlus(ms: Long): OffsetDateTime = now().plusNanos(ms * 1_000_000)

    private companion object {
        const val MAX_BACKOFF_MS = 30L * 60 * 1000

        /** start 重启路径等待旧轮询线程退出的有界上限 */
        const val JOIN_TIMEOUT_MS = 1000L
    }
}
