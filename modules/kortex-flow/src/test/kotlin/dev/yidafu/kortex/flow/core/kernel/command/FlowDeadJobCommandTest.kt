package dev.yidafu.kortex.flow.core.kernel.command

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.Harness
import dev.yidafu.kortex.flow.core.TEST_NOW
import dev.yidafu.kortex.flow.core.kernel.DenyReason
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.command.handlers.TRIGGER_DISCARD_DEAD_JOB
import dev.yidafu.kortex.flow.core.kernel.command.handlers.TRIGGER_REPLAY_DEAD_JOB
import dev.yidafu.kortex.flow.core.kernel.engine.JobRow
import dev.yidafu.kortex.flow.core.kernel.ports.FlowOperationsAccess
import dev.yidafu.kortex.flow.core.seedExecution
import dev.yidafu.kortex.flow.core.seedInst
import dev.yidafu.kortex.flow.core.seedInstance
import dev.yidafu.kortex.flow.core.seedTimerJob
import dev.yidafu.kortex.flow.core.twoTaskIr
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.hours

/*
 * 死信管理命令面单测（F5 管理面收编进命令目录后的三件牙）：
 * 一、身份闸在内核守卫——协议层拿掉管理员口径后，拒绝面仍由命令面自己给出，
 *     且拦在派发前：作业行一字未动（含 rev）。
 * 二、作业态守卫在 handler——幂等回放优先于态拒，非 DEAD 的当前态进文案（管理动作要能自证为何没做成）。
 * 三、写落点与回执——重放重排到期时刻、清锁主、保住死因计数；回执触发器名不进取自转移日志词表
 *     （本操作不是流程转移：不发事件、不落转移日志）。
 */

private val ADMIN = FlowOperationsAccess { true }

private val NO_ADMIN = FlowOperationsAccess { false }

/** 死信作业种子（DEAD + 陈旧锁主 + 已耗尽的重试计数——重放只该改态与到期时刻，不该抹死因） */
private fun deadJob(
    id: Long = 4001,
    state: JobState = JobState.DEAD,
) = seedTimerJob(id, "BK-1", "t1", "t1", state = state).apply {
    dueAt = TEST_NOW - 1.hours
    lockOwner = "worker-stale"
    retryCount = 3
}

class FlowDeadJobCommandTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        /** 装配一个只有一行死信作业的实例（执行树停在 t1，作业挂 t1——命令只碰作业行，不推流程） */
        fun harnessWith(
            vararg jobs: JobRow,
            access: FlowOperationsAccess = ADMIN,
        ): Harness {
            val h = Harness(twoTaskIr(), operationsAccess = access)
            seedInstance(
                h.store,
                twoTaskIr(),
                executions = listOf(seedExecution(1001, "BK-1", "t1")),
                insts = listOf(seedInst(2001, "BK-1", 1001, "t1")),
                jobs = jobs.toList(),
            )
            return h
        }

        /** 死信作业单行读出（种子恒一行——多行即种子写错，single 当场红） */
        fun onlyJob(h: Harness): JobRow = h.store.jobsOf("BK-1").single()

        test("非管理员重放死信按 40965 拒且作业行一字未动") {
            val h = harnessWith(deadJob(), access = NO_ADMIN)

            val e =
                shouldThrow<KortexException> {
                    h.dispatcher.dispatch(FlowCommand.ReplayDeadJob(4001, "worker-1"))
                }

            e.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED
            e.httpStatus shouldBe 409
            e.message shouldBe "该操作仅限流程管理员"
            e.issues?.single()?.field shouldBe "denyReason"
            e.issues?.single()?.message shouldBe DenyReason.IDENTITY.name
            val job = h.store.jobsOf("BK-1").single()
            job.state shouldBe JobState.DEAD
            job.rev shouldBe 0L
            job.dueAt shouldBe TEST_NOW - 1.hours
            job.lockOwner shouldBe "worker-stale"
        }

        test("非管理员丢弃死信走同一道闸（两条命令同闸不同动作）") {
            val h = harnessWith(deadJob(state = JobState.DEAD), access = NO_ADMIN)

            val e =
                shouldThrow<KortexException> {
                    h.dispatcher.dispatch(FlowCommand.DiscardDeadJob(4001, "worker-1"))
                }

            e.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED
            e.issues?.single()?.message shouldBe DenyReason.IDENTITY.name
            onlyJob(h).state shouldBe JobState.DEAD
        }

        test("管理员重放：DEAD → READY、到期时刻重排当下、锁主清空、死因计数保留") {
            val h = harnessWith(deadJob())

            val receipt = h.dispatcher.dispatch(FlowCommand.ReplayDeadJob(4001, "ops-admin"))

            receipt.trigger shouldBe TRIGGER_REPLAY_DEAD_JOB
            receipt.businessKey shouldBe "BK-1"
            receipt.summary shouldBe mapOf("jobId" to "4001", "state" to JobState.READY.name)
            val job = h.store.jobsOf("BK-1").single()
            job.state shouldBe JobState.READY
            job.dueAt shouldBe TEST_NOW
            job.lockOwner shouldBe null
            job.retryCount shouldBe 3
            // 落库经 rev CAS：变更集写回把 rev 推进一格（与调度器认领写同一条轴）
            job.rev shouldBe 1L
            // 死信处置不是流程转移：零转移日志、零事件
            h.store.instance("BK-1").transitionLogs shouldBe emptyList()
            h.publisher.events shouldBe emptyList()
        }

        test("管理员丢弃：DEAD → DONE 终结且计数保持") {
            val h = harnessWith(deadJob())

            val receipt = h.dispatcher.dispatch(FlowCommand.DiscardDeadJob(4001, "ops-admin"))

            receipt.trigger shouldBe TRIGGER_DISCARD_DEAD_JOB
            receipt.summary shouldBe mapOf("jobId" to "4001", "state" to JobState.DONE.name)
            val job = h.store.jobsOf("BK-1").single()
            job.state shouldBe JobState.DONE
            job.lockOwner shouldBe null
            job.retryCount shouldBe 3
        }

        test("非 DEAD 作业不可处置——当前态进文案（重放拒 READY / 丢弃拒 LOCKED）") {
            val ready = harnessWith(deadJob(state = JobState.READY))
            shouldThrow<KortexException> {
                ready.dispatcher.dispatch(FlowCommand.ReplayDeadJob(4001, "ops-admin"))
            }.let { e ->
                e.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED
                e.message shouldBe "仅 DEAD 作业可重放：当前 READY"
            }
            onlyJob(ready).state shouldBe JobState.READY

            val locked = harnessWith(deadJob(state = JobState.LOCKED))
            shouldThrow<KortexException> {
                locked.dispatcher.dispatch(FlowCommand.DiscardDeadJob(4001, "ops-admin"))
            }.message shouldBe "仅 DEAD 作业可丢弃：当前 LOCKED"
            onlyJob(locked).state shouldBe JobState.LOCKED
        }

        test("作业不在册按 40950 报「作业不存在」而不是静默成功") {
            val h = harnessWith(deadJob())

            val e =
                shouldThrow<KortexException> {
                    h.dispatcher.dispatch(FlowCommand.ReplayDeadJob(9999, "ops-admin"))
                }

            e.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED
            e.message shouldBe "作业不存在：#9999"
            // 另一条动作同码（同一反查入口）
            shouldThrow<KortexException> {
                h.dispatcher.dispatch(FlowCommand.DiscardDeadJob(9999, "ops-admin"))
            }.message shouldBe "作业不存在：#9999"
            onlyJob(h).state shouldBe JobState.DEAD
        }

        test("实例挂起不拦死信处置——重放照落 READY，待认领由认领侧挂起谓词把关") {
            val h = Harness(twoTaskIr(), operationsAccess = ADMIN)
            seedInstance(
                h.store,
                twoTaskIr(),
                executions = listOf(seedExecution(1001, "BK-1", "t1", state = ExecutionState.SUSPENDED)),
                insts = listOf(seedInst(2001, "BK-1", 1001, "t1")),
                jobs = listOf(deadJob()),
            )

            h.dispatcher.dispatch(FlowCommand.ReplayDeadJob(4001, "ops-admin"))

            onlyJob(h).state shouldBe JobState.READY
            h.store.root("BK-1").state shouldBe ExecutionState.SUSPENDED
        }
    })
