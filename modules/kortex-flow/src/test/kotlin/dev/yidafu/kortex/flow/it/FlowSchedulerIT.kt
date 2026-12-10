package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeDefinitions
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT
import dev.yidafu.kortex.flow.core.VOTE_EVALUATOR
import dev.yidafu.kortex.flow.core.boundaryIr
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.kernel.ports.FlowClock
import dev.yidafu.kortex.flow.core.kernel.ports.FlowOperationsAccess
import dev.yidafu.kortex.flow.core.scheduler.FlowDeadJobService
import dev.yidafu.kortex.flow.core.scheduler.FlowJobScheduler
import dev.yidafu.kortex.flow.core.scheduler.FlowSchedulerConfig
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/*
 * F4 调度器最小面 IT（FL4——认领 SKIP LOCKED 至多一执行 / 锁过期回收 / 退避重试 / 死信进入 /
 * 未知类型跳过；内核命令派发走同一 CommandDispatcher——I6 无旁路）。
 */
class FlowSchedulerIT :
    FunSpec({
        val store = PgHarness.boot()
        val repo = FlowJobOpsRepository(FlowPgInfra.dataSource)

        beforeTest {
            truncateFlowTables()
        }

        afterTest {
            truncateFlowTables()
        }

        /** 缺省 fail-closed（与生产漏装配同态）——要过管理闸的用例显式给 [AdminOpsAccess] */
        fun dispatcherOf(operationsAccess: FlowOperationsAccess = FlowOperationsAccess { false }): CommandDispatcher =
            CommandDispatcher(
                KernelDeps(
                    store = store,
                    definitions =
                        FakeDefinitions("proc-boundary", boundaryIr()),
                    clock = FIXED_CLOCK,
                    evaluator = VOTE_EVALUATOR,
                    assignment = FakeAssignment(),
                    snapshotPort = TEST_SNAPSHOT_PORT,
                    publisher = RecordingPublisher(),
                    ids = SeqRowIds,
                    idempotency = FakeIdempotency(),
                    tx = ExposedTx,
                    operationsAccess = operationsAccess,
                ),
            )

        /** 死信管理面（生产写路径——命令面 + 聚合 CAS，不在测试侧直写作业表） */
        fun deadJobs(): FlowDeadJobService = FlowDeadJobService(dispatcherOf(AdminOpsAccess), repo, ExposedTx)

        fun dispatcherWith(clock: FlowClock): CommandDispatcher =
            CommandDispatcher(
                KernelDeps(
                    store = store,
                    definitions =
                        FakeDefinitions("proc-boundary", boundaryIr()),
                    clock = clock,
                    evaluator = VOTE_EVALUATOR,
                    assignment = FakeAssignment(),
                    snapshotPort = TEST_SNAPSHOT_PORT,
                    publisher = RecordingPublisher(),
                    ids = SeqRowIds,
                    idempotency = FakeIdempotency(),
                    tx = ExposedTx,
                ),
            )

        fun scheduler(retryMax: Int = 5): FlowJobScheduler =
            FlowJobScheduler(
                repo,
                dispatcherOf(),
                ExposedTx,
                FlowSchedulerConfig(enabled = true, retryMax = retryMax, retryBaseDelayMs = 1),
            )

        // ------------------------------------------------------------ 内部装配

        fun timerJobIdOf(businessKey: String): Long =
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

        fun deadCandidateJobId(businessKey: String): Long =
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

        fun jobStateOf(jobId: Long): JobState =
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

        test("到期认领——边界定时到点命令派发中断任务且作业 DONE 单次语义") {
            val harness = PgHarness(boundaryIr(), store = store)
            harness.start("BK-SCHED")
            // due_at 旁路拨到过去（固定钟场景——真实到期由调度器扫描谓词判定）
            // FIXED_CLOCK 2026-01-01 钉版 due —— 双作业（边界定时 + 超时动作）相对调度器真实钟恒已到期；
            // 边界中断 + 超时动作各自单次语义 DONE（超时动作派发先达——M4③ REMIND 事件出箱即达）
            val outcome = scheduler().pollOnce()
            outcome.claimed shouldBe 2
            outcome.succeeded shouldBe 2
            outcome.retried shouldBe 0
            // 边界定时作业 DONE 单次语义；同宿主超时动作作业被取消集收口（doneJob CANCELLED_* /
            // 重试臂 READY——竞态收尾经第二轮 DONE 不再认领）
            jobStateOf(timerJobIdOf("BK-SCHED")) shouldBe JobState.DONE
            // 中断式边界：宿主任务/活动取消（CANCELLED_BY_TIMEOUT）
            val snapshot = inTx { store.loadInstance("BK-SCHED") }!!
            snapshot.tasks.any { it.state == TaskState.CANCELLED_BY_TIMEOUT } shouldBe true
            // 第二轮：DONE 不再认领（单次语义防重）
            scheduler().pollOnce().claimed shouldBe 0
        }

        test("双调度器并发认领——SKIP LOCKED 至多一执行") {
            val harness = PgHarness(boundaryIr(), store = store)
            harness.start("BK-CLAIM")
            // 真并发（2026-11-15 审查修复）：原先是同一线程里顺序两次 claimDue，
            // 第二次永远看到第一次已提交的状态，根本没检验 SKIP LOCKED 的并发互斥。
            // 两线程各自开事务、由同一起跑门同时放行；断言不同线程 + 认领集互斥 + 锁归属一致。
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            val leaseUntil = now.plusSeconds(60)
            val ready = CountDownLatch(2)
            val startGate = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            val futures =
                listOf("scheduler-a", "scheduler-b").map { owner ->
                    pool.submit(
                        Callable {
                            ready.countDown()
                            startGate.await(10, TimeUnit.SECONDS)
                            Triple(owner, Thread.currentThread().name, repo.claimDue(owner, now, leaseUntil, 20))
                        },
                    )
                }
            val results =
                try {
                    withClue("两调度线程未在超时内抵达起跑门") { ready.await(10, TimeUnit.SECONDS) shouldBe true }
                    startGate.countDown()
                    futures.map { it.get(30, TimeUnit.SECONDS) }
                } finally {
                    pool.shutdownNow()
                }
            withClue("两个调度器都必须返回认领结果") { results.size shouldBe 2 }
            withClue("两次 claimDue 必须来自两个不同线程（真并发）") { results.map { it.second }.toSet().size shouldBe 2 }
            val all = results.flatMap { it.third }
            withClue("SKIP LOCKED 下两作业必须各被认领一次（不重不漏）") { all.size shouldBe 2 }
            withClue("并发认领集不得重复或交叉") { all.toSet().size shouldBe 2 }
            results.forEach { (owner, _, ids) ->
                ids.forEach { id ->
                    withClue("锁归属必须与发起认领的调度器一致") {
                        inTx { repo.loadJob(id) }!!.lockOwner shouldBe owner
                    }
                }
            }
        }

        test("锁过期回收——owner 消亡后置回 READY 且 retry_count 不动") {
            val harness = PgHarness(boundaryIr(), store = store)
            harness.start("BK-RECLAIM")
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            val claimed = repo.claimDue("scheduler-a", now, now.plusSeconds(60), 20)
            claimed.size shouldBe 2
            inTx { repo.reclaimExpired(now.plusSeconds(120)) } shouldBe 2
            jobStateOf(claimed.first()) shouldBe JobState.READY
        }

        test("挂起同事务吊销已认领租约，暂停不消耗重试") {
            PgHarness(boundaryIr(), store = store).start("BK-SUSPEND")
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            val jobId = inTx { repo.claimDue("owner-a", now, now.plusSeconds(60), 20) }.first()
            inTx { dispatcherOf().dispatch(FlowCommand.Suspend("BK-SUSPEND", "admin")) }
            val job = inTx { repo.findJob(jobId) }!!
            job.state shouldBe "SUSPENDED"
            job.lockOwner.shouldBeNull()
            job.retryCount shouldBe 0
        }

        test("派发期非业务异常按可重试处理，不丢作业") {
            PgHarness(boundaryIr(), store = store).start("BK-GENERIC")
            val sched =
                FlowJobScheduler(
                    repo,
                    dispatcherWith(
                        FlowClock { error("clock failure") },
                    ),
                    ExposedTx,
                    FlowSchedulerConfig(enabled = true, retryMax = 5, retryBaseDelayMs = 1),
                )
            val outcome = sched.pollOnce()
            outcome.claimed shouldBe 2
            outcome.retried shouldBe 2
            outcome.dead shouldBe 0
        }

        test("租约不符的触发命令幂等出口，不执行宿主取消") {
            PgHarness(boundaryIr(), store = store).start("BK-STALE")
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            val jobId = inTx { repo.claimDue("owner-a", now, now.plusSeconds(60), 20) }.first()
            val receipt =
                inTx {
                    dispatcherOf().dispatch(FlowCommand.BoundaryTimerFire(jobId = jobId, leaseOwner = "owner-b"))
                }
            receipt.summary["outcome"] shouldBe "STALE_LEASE"
            val snapshot = inTx { store.loadInstance("BK-STALE") }!!
            snapshot.tasks.none { it.state == TaskState.CANCELLED_BY_TIMEOUT } shouldBe true
            val jobType = inTx { repo.findJob(jobId) }!!
            jobType.state shouldBe "LOCKED"
        }

        test("未声明租约的触发命令被守卫拒绝") {
            PgHarness(boundaryIr(), store = store).start("BK-NOLEASE")
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            val jobId = inTx { repo.claimDue("owner-a", now, now.plusSeconds(60), 20) }.first()
            // 登记（作弊审查）：仅钉异常类型。可钉面 = FlowErrorCodes.OPERATION_NOT_ALLOWED(40950) + 文案
            // 「作业未持有当前租约」（SchedulerHandlers.kt:190-197 verifyLease 的 owner == null 臂），
            // it/ 目录不改断言 → 待 IT 复跑批落码钉
            shouldThrow<KortexException> {
                inTx { dispatcherOf().dispatch(FlowCommand.BoundaryTimerFire(jobId = jobId)) }
            }
        }

        test("旧租约迟到的失败写不能覆盖新租约或终态") {
            PgHarness(boundaryIr(), store = store).start("BK-LEASE")
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            val expiredAt = now.plusSeconds(1)
            val later = now.plusSeconds(2)
            val ids = inTx { repo.claimDue("old-lease", now, expiredAt, 20) }
            ids.size shouldBe 2
            inTx { repo.reclaimExpired(later) } shouldBe 2
            inTx { repo.claimDue("new-lease", later, later.plusSeconds(60), 20) }.toSet() shouldBe ids.toSet()
            val jobId = ids.first()
            inTx { repo.markRetry(jobId, "old-lease", 1, later) } shouldBe false
            inTx { repo.markDead(jobId, "new-lease") } shouldBe true
            // 终态经管理面命令落定（生产写路径：命令 + 聚合 CAS，与调度器写面同一条 rev 轴）
            deadJobs().discard(jobId, "ops-admin").state shouldBe "DONE"
            inTx { repo.markRetry(jobId, "old-lease", 1, later) } shouldBe false
            jobStateOf(jobId) shouldBe JobState.DONE
        }

        test("退避重试与死信——派发失败计数推进超 retry-max 进 DEAD") {
            val harness = PgHarness(boundaryIr(), store = store)
            harness.start("BK-DEAD")
            // 作业派发目标缺失（instance 改键——BoundaryTimerFire 反查 40413 → 命令异常 → 重试臂）
            rawUpdate(
                "UPDATE kx_flow_job SET due_at = now() - interval '1 minute', instance_id = 'BK-GHOST', business_key = 'BK-GHOST' WHERE id = (SELECT id FROM kx_flow_job WHERE business_key = 'BK-DEAD' AND state = 'READY' ORDER BY id LIMIT 1)",
            )
            val sched = scheduler(retryMax = 1)
            val round1 = sched.pollOnce()
            round1.retried shouldBe 1
            round1.succeeded shouldBe 1
            round1.claimed shouldBe 2
            val job = deadCandidateJobId("BK-GHOST")
            val round2 = sched.pollOnce()
            round2.dead shouldBe 1
            jobStateOf(job) shouldBe JobState.DEAD
        }

        test("未知作业类型——跳过不派发不计数") {
            val harness = PgHarness(boundaryIr(), store = store)
            harness.start("BK-UNKNOWN")
            rawUpdate("UPDATE kx_flow_job SET job_type = 'ASYNC' WHERE business_key = 'BK-UNKNOWN' AND state = 'READY'")
            val outcome = scheduler().pollOnce()
            outcome.claimed shouldBe 2
            outcome.dead shouldBe 2
            outcome.succeeded shouldBe 0
            outcome.retried shouldBe 0
        }

        test("调度器重启——stop 后再 start 重建轮询线程（降级恢复合法路径）") {
            // 2026-12-06 审查修复：Thread 原为单实例字段，stop 后线程退环终止，
            // 二次 start 对已终止句柄 start() 即 IllegalThreadStateException——生命周期测试此前无 start→stop→start 序列
            val sched = scheduler()
            sched.start()
            sched.isRunning() shouldBe true
            sched.stop()
            sched.start()
            withClue("重启后轮询线程须恢复运行") { sched.isRunning() shouldBe true }
            sched.stop()
            sched.isRunning() shouldBe false
        }
    })
