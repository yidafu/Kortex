package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.TEST_NOW
import dev.yidafu.kortex.flow.core.boundaryIr
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.ports.FlowOperationsAccess
import dev.yidafu.kortex.flow.core.scheduler.FlowDeadJobService
import dev.yidafu.kortex.flow.core.scheduler.FlowJobScheduler
import dev.yidafu.kortex.flow.core.scheduler.FlowSchedulerConfig
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import java.time.ZoneOffset

/*
 * 死信管理面真库 IT（管理动作收编进命令面后的落库真身）：
 * 重放与丢弃的写不再是绕过聚合的裸 UPDATE——它随变更集走同一条 rev CAS 轴，因此这里钉的是
 * 「rev 精确 +1 / 锁面清空 / due_at 重排到内核当下 / 同实例其它作业分毫未动」，
 * 以及认领面真的不再捞被丢弃的作业（不是只看响应体好看）。
 * 死信态由旁路直写注入（作业怎么死的由调度器 IT 族负责，本档只管处置面）。
 */

/** 作业列真身（dueNow = due_at 是否等于内核当下——按 timestamptz 比较，不受会话时区渲染影响） */
private data class JobCols(
    val state: String,
    val rev: Long,
    val retryCount: Int,
    val lockOwner: String?,
    val dueNow: Boolean,
)

class FlowDeadJobIT :
    FunSpec({
        val store = PgHarness.boot()
        val repo = FlowJobOpsRepository(FlowPgInfra.dataSource)

        beforeTest {
            truncateFlowTables()
        }

        afterTest {
            truncateFlowTables()
        }

        fun deadJobs(access: FlowOperationsAccess = AdminOpsAccess): FlowDeadJobService =
            FlowDeadJobService(
                PgHarness(boundaryIr(), defKey = "proc-boundary", store = store, operationsAccess = access).dispatcher,
                repo,
                ExposedTx,
            )

        fun queryLong(sql: String): Long =
            FlowPgInfra
                .dataSource
                .connection
                .use { conn ->
                    conn
                        .prepareStatement(sql)
                        .use { ps ->
                            ps.executeQuery().use { rs ->
                                rs.next()
                                rs.getLong(1)
                            }
                        }
                }

        /** 边界定时实例 + 边界定时器的死信注入（DEAD + 陈旧锁主 + 已耗尽计数 + 到期时刻推后一小时 + rev 前移） */
        fun seedDeadJob(businessKey: String): Long {
            PgHarness(boundaryIr(), defKey = "proc-boundary", store = store).start(businessKey)
            rawUpdate(
                "UPDATE kx_flow_job SET state = 'DEAD', retry_count = 3, lock_owner = 'stale-owner', " +
                    "due_at = due_at - interval '1 hour', rev = rev + 1 " +
                    "WHERE business_key = '$businessKey' AND job_type = 'TIMER'",
            ) shouldBe 1
            return queryLong("SELECT id FROM kx_flow_job WHERE business_key = '$businessKey' AND job_type = 'TIMER'")
        }

        fun cols(jobId: Long): JobCols =
            FlowPgInfra
                .dataSource
                .connection
                .use { conn ->
                    conn
                        .prepareStatement(
                            "SELECT state, rev, retry_count, lock_owner, (due_at = ?::timestamptz) AS due_now " +
                                "FROM kx_flow_job WHERE id = ?",
                        ).use { ps ->
                            ps.setString(1, TEST_NOW.toString())
                            ps.setLong(2, jobId)
                            ps.executeQuery().use { rs ->
                                rs.next()
                                JobCols(
                                    state = rs.getString(1),
                                    rev = rs.getLong(2),
                                    retryCount = rs.getInt(3),
                                    lockOwner = rs.getString(4),
                                    dueNow = rs.getBoolean(5),
                                )
                            }
                        }
                }

        test("重放 DEAD 作业：rev 精确 +1、锁面清空、到期时刻重排到内核当下") {
            val jobId = seedDeadJob("BK-REPLAY")
            val before = cols(jobId)
            before.state shouldBe "DEAD"
            before.dueNow shouldBe false

            val view = deadJobs().replay(jobId, "ops-admin")

            view.state shouldBe "READY"
            view.retryCount shouldBe 3
            view.lockOwner shouldBe null
            // 视图侧载体是 OffsetDateTime（作业表 timestamptz），内核当下是 kotlinx Instant——按 ISO-Z 文本对钉
            view.dueAt.toInstant().toString() shouldBe TEST_NOW.toString()
            val after = cols(jobId)
            after.state shouldBe "READY"
            after.rev shouldBe before.rev + 1
            after.lockOwner shouldBe null
            after.retryCount shouldBe 3
            after.dueNow shouldBe true
        }

        test("重放只动死信那一行——同实例兄弟作业分毫未动") {
            val jobId = seedDeadJob("BK-SCOPE")
            val siblingId = queryLong("SELECT id FROM kx_flow_job WHERE business_key = 'BK-SCOPE' AND job_type <> 'TIMER'")
            val siblingBefore = cols(siblingId)

            deadJobs().replay(jobId, "ops-admin")

            cols(siblingId) shouldBe siblingBefore
        }

        test("丢弃 DEAD 作业：DONE 终结且调度器不再认领") {
            val jobId = seedDeadJob("BK-DISCARD")
            val before = cols(jobId)

            val view = deadJobs().discard(jobId, "ops-admin")

            view.state shouldBe "DONE"
            view.businessKey shouldBe "BK-DISCARD"
            cols(jobId).let { after ->
                after.state shouldBe "DONE"
                after.rev shouldBe before.rev + 1
                after.lockOwner shouldBe null
            }
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            inTx { repo.claimDue("owner-a", now, now.plusSeconds(60), 20) }.filter { it == jobId } shouldBe emptyList()
        }

        test("非管理员处置死信按 40965 拒——rev 与状态原样") {
            val jobId = seedDeadJob("BK-GATE")
            val before = cols(jobId)

            val e =
                shouldThrow<KortexException> {
                    deadJobs(access = FlowOperationsAccess { false }).discard(jobId, "worker-1")
                }

            e.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED
            e.httpStatus shouldBe 409
            cols(jobId) shouldBe before
        }

        test("非 DEAD 作业不可处置：文案带当前态，行不动") {
            val jobId = seedDeadJob("BK-ALIVE")
            // 目标作业打回 READY——管理动作落在活作业上必须被态守卫拒，且不许顺手清锁
            rawUpdate("UPDATE kx_flow_job SET state = 'READY', lock_owner = 'owner-live' WHERE id = $jobId") shouldBe 1
            val before = cols(jobId)

            val replay =
                shouldThrow<KortexException> {
                    deadJobs().replay(jobId, "ops-admin")
                }
            replay.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED
            replay.message shouldBe "仅 DEAD 作业可重放：当前 READY"

            shouldThrow<KortexException> { deadJobs().discard(jobId, "ops-admin") }.message shouldBe
                "仅 DEAD 作业可丢弃：当前 READY"
            cols(jobId) shouldBe before
        }

        test("作业不在册 = 40950「作业不存在」（管理动作落空，不冒充成功回执）") {
            shouldThrow<KortexException> { deadJobs().replay(999_999_999L, "ops-admin") }.message shouldBe
                "作业不存在：#999999999"
            shouldThrow<KortexException> { deadJobs().discard(999_999_999L, "ops-admin") }.errorCode shouldBe
                FlowErrorCodes.OPERATION_NOT_ALLOWED
        }

        test("登记：死信所属实例缺失 = 40413（CAS 写经聚合装载，不再有脱离实例的孤儿写）") {
            val jobId = seedDeadJob("BK-ORPHAN")
            rawUpdate("UPDATE kx_flow_job SET business_key = 'BK-GHOST', instance_id = 'BK-GHOST' WHERE id = $jobId") shouldBe 1

            val e =
                shouldThrow<KortexException> {
                    deadJobs().replay(jobId, "ops-admin")
                }

            e.errorCode.code shouldBe 40413
            cols(jobId).state shouldBe "DEAD"
        }

        test("登记：作业自报锚与实例侧行集不一致 = 40950 落空，不凭空造行") {
            // 反查读 business_key、聚合按 instance_id 装载——两列一旦劈叉，管理动作必须落空而不是新建一行
            val jobId = seedDeadJob("BK-SKEW")
            PgHarness(boundaryIr(), defKey = "proc-boundary", store = store).start("BK-SKEW-TARGET")
            rawUpdate("UPDATE kx_flow_job SET business_key = 'BK-SKEW-TARGET' WHERE id = $jobId") shouldBe 1

            val e =
                shouldThrow<KortexException> {
                    deadJobs().discard(jobId, "ops-admin")
                }

            e.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED
            e.message shouldBe "作业不存在：#$jobId"
            cols(jobId).state shouldBe "DEAD"
        }

        test("重放不是只改字段——到期时刻重排后调度器真的重新认领并跑完") {
            val jobId = seedDeadJob("BK-LOOP")
            deadJobs().replay(jobId, "ops-admin")
            val scheduler =
                FlowJobScheduler(
                    repo,
                    PgHarness(boundaryIr(), defKey = "proc-boundary", store = store).dispatcher,
                    ExposedTx,
                    FlowSchedulerConfig(enabled = true, retryMax = 5, retryBaseDelayMs = 1),
                )

            val round = scheduler.pollOnce()

            round.claimed shouldBe 2
            round.dead shouldBe 0
            // 死信行被重新认领并执行到底（不是停在 READY 等人工）
            cols(jobId).state shouldBe "DONE"
        }
    })
