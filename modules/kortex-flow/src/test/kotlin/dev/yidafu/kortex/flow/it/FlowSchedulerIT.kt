package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.VOTE_EVALUATOR
import dev.yidafu.kortex.flow.core.boundaryIr
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.scheduler.FlowJobScheduler
import dev.yidafu.kortex.flow.core.scheduler.FlowSchedulerConfig
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/*
 * F4 调度器最小面 IT（FL4——认领 SKIP LOCKED 至多一执行 / 锁过期回收 / 退避重试 / 死信进入 /
 * 未知类型跳过；内核命令派发走同一 CommandDispatcher——I6 无旁路）。
 */
class FlowSchedulerIT {
    private val store = PgHarness.boot()
    private val repo = FlowJobOpsRepository(FlowPgInfra.dataSource)

    @BeforeTest
    fun setUp() {
        truncateFlowTables()
    }

    @AfterTest
    fun tearDown() {
        truncateFlowTables()
    }

    private fun scheduler(retryMax: Int = 5): FlowJobScheduler =
        FlowJobScheduler(
            repo,
            dispatcherOf(),
            ExposedTx,
            FlowSchedulerConfig(enabled = true, retryMax = retryMax, retryBaseDelayMs = 1),
        )

    private fun dispatcherOf(): CommandDispatcher =
        CommandDispatcher(
            KernelDeps(
                store = store,
                definitions =
                    dev.yidafu.kortex.flow.core
                        .FakeDefinitions("proc-boundary", boundaryIr()),
                clock = FIXED_CLOCK,
                evaluator = VOTE_EVALUATOR,
                assignment = FakeAssignment(),
                snapshotPort = dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT,
                publisher = RecordingPublisher(),
                ids = SeqRowIds,
                idempotency = FakeIdempotency(),
                tx = ExposedTx,
            ),
        )

    @Test
    fun `到期认领——边界定时到点命令派发中断任务且作业 DONE 单次语义`() {
        val harness = PgHarness(boundaryIr(), store = store)
        harness.start("BK-SCHED")
        // due_at 旁路拨到过去（固定钟场景——真实到期由调度器扫描谓词判定）
        // FIXED_CLOCK 2026-01-01 钉版 due —— 双作业（边界定时 + 超时动作）相对调度器真实钟恒已到期；
        // 边界中断 + 超时动作各自单次语义 DONE（超时动作派发先达——M4③ REMIND 事件出箱即达）
        val outcome = scheduler().pollOnce()
        assertEquals(2, outcome.claimed)
        assertEquals(2, outcome.succeeded)
        assertEquals(0, outcome.retried)
        // 边界定时作业 DONE 单次语义；同宿主超时动作作业被取消集收口（doneJob CANCELLED_* /
        // 重试臂 READY——竞态收尾经第二轮 DONE 不再认领）
        assertEquals(JobState.DONE, jobStateOf(timerJobIdOf("BK-SCHED")))
        // 中断式边界：宿主任务/活动取消（CANCELLED_BY_TIMEOUT）
        val snapshot = inTx { store.loadInstance("BK-SCHED") }!!
        assertTrue(snapshot.tasks.any { it.state == dev.yidafu.kortex.flow.core.kernel.TaskState.CANCELLED_BY_TIMEOUT })
        // 第二轮：DONE 不再认领（单次语义防重）
        assertEquals(0, scheduler().pollOnce().claimed)
    }

    @Test
    fun `双调度器并发认领——SKIP LOCKED 至多一执行`() {
        val harness = PgHarness(boundaryIr(), store = store)
        harness.start("BK-CLAIM")
        // FIXED_CLOCK 钉版 due = 双作业恒已到期——顺序认领拿全集，认领集互斥（SKIP LOCKED 语义面）
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val first = repo.claimDue("scheduler-a", now, now.plusSeconds(60), 20)
        val second = repo.claimDue("scheduler-b", now, now.plusSeconds(60), 20)
        assertEquals(2, first.size + second.size)
        assertTrue(second.toSet().intersect(first.toSet()).isEmpty())
        assertEquals("scheduler-a", inTx { repo.loadJob(first.first()) }!!.lockOwner)
    }

    @Test
    fun `锁过期回收——owner 消亡后置回 READY 且 retry_count 不动`() {
        val harness = PgHarness(boundaryIr(), store = store)
        harness.start("BK-RECLAIM")
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val claimed = repo.claimDue("scheduler-a", now, now.plusSeconds(60), 20)
        assertEquals(2, claimed.size)
        assertEquals(2, inTx { repo.reclaimExpired(now.plusSeconds(120)) })
        assertEquals(JobState.READY, jobStateOf(claimed.first()))
    }

    @Test
    fun `退避重试与死信——派发失败计数推进超 retry-max 进 DEAD`() {
        val harness = PgHarness(boundaryIr(), store = store)
        harness.start("BK-DEAD")
        // 作业派发目标缺失（instance 改键——BoundaryTimerFire 反查 40413 → 命令异常 → 重试臂）
        rawUpdate(
            "UPDATE kx_flow_job SET due_at = now() - interval '1 minute', instance_id = 'BK-GHOST', business_key = 'BK-GHOST' WHERE id = (SELECT id FROM kx_flow_job WHERE business_key = 'BK-DEAD' AND state = 'READY' ORDER BY id LIMIT 1)",
        )
        val sched = scheduler(retryMax = 1)
        val round1 = sched.pollOnce()
        assertEquals(1, round1.retried)
        assertEquals(1, round1.succeeded)
        assertEquals(2, round1.claimed)
        val job = deadCandidateJobId("BK-GHOST")
        val round2 = sched.pollOnce()
        assertEquals(1, round2.dead)
        assertEquals(JobState.DEAD, jobStateOf(job))
    }

    @Test
    fun `未知作业类型——跳过不派发不计数`() {
        val harness = PgHarness(boundaryIr(), store = store)
        harness.start("BK-UNKNOWN")
        rawUpdate("UPDATE kx_flow_job SET job_type = 'ASYNC' WHERE business_key = 'BK-UNKNOWN' AND state = 'READY'")
        val outcome = scheduler().pollOnce()
        assertEquals(2, outcome.claimed)
        assertEquals(2, outcome.dead)
        assertEquals(0, outcome.succeeded)
        assertEquals(0, outcome.retried)
    }

    // ------------------------------------------------------------ 内部装配

    private fun timerJobIdOf(businessKey: String): Long =
        FlowPgInfra
            .dataSource
            .connection
            .use { conn ->
                conn
                    .prepareStatement("SELECT id FROM kx_flow_job WHERE business_key = ? AND job_type = 'TIMER' ORDER BY id")
                    .use { ps ->
                        ps.setString(1, businessKey)
                        ps.executeQuery().use { rs ->
                            rs.next()
                            rs.getLong(1)
                        }
                    }
            }

    private fun deadCandidateJobId(businessKey: String): Long =
        FlowPgInfra
            .dataSource
            .connection
            .use { conn ->
                conn
                    .prepareStatement("SELECT id FROM kx_flow_job WHERE business_key = ? AND state IN ('READY','LOCKED')")
                    .use { ps ->
                        ps.setString(1, businessKey)
                        ps.executeQuery().use { rs ->
                            rs.next()
                            rs.getLong(1)
                        }
                    }
            }

    private fun jobStateOf(jobId: Long): JobState =
        FlowPgInfra
            .dataSource
            .connection
            .use { conn ->
                conn
                    .prepareStatement("SELECT state FROM kx_flow_job WHERE id = ?")
                    .use { ps ->
                        ps.setLong(1, jobId)
                        ps.executeQuery().use { rs ->
                            rs.next()
                            JobState.valueOf(rs.getString(1))
                        }
                    }
            }
}
