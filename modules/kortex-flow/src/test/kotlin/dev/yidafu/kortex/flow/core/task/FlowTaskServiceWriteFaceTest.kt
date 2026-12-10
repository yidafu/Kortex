package dev.yidafu.kortex.flow.core.task

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.Harness
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.DenyReason
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.engine.ActivityInstRow
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.flow.core.kernel.ports.FlowOperationsAccess
import dev.yidafu.kortex.flow.core.twoTaskIr
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.beEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

/**
 * 任务 / 实例写面的内核入口守卫。
 *
 * 这里钉的是「门面在把命令交给内核**之前**做了什么判定」：管理闸的问询对象与次序、
 * 五类运维操作各自落到哪条命令臂、跳步源停留点的选择规则、以及载荷缺项的错误码归位。
 * 命令自身的执行语义（打回 / 强终 / 会签对内核的写入面）由内核命令族测试与真库 IT 面钉，
 * 此处不重复——门面的失败必须发生在派发之前，故全部断言可在内存夹具上成立。
 *
 * 查询仓以真身注入但本文件不触达它：需要读真库的臂（打回白名单解析、命令后回读）归 IT 面。
 */
class FlowTaskServiceWriteFaceTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        /** 记录式授权替身：既给判定，也留「谁被问询过」的证据 */
        class RecordingAccess(
            private val admin: Boolean,
        ) : FlowOperationsAccess {
            val checked = mutableListOf<String>()

            override fun isAdministrator(username: String): Boolean {
                checked += username
                return admin
            }
        }

        fun harness(): Harness = Harness(twoTaskIr()).also { it.start() }

        fun writeFace(
            h: Harness,
            access: FlowOperationsAccess,
        ): FlowTaskService = FlowTaskService(h.dispatcher, FlowTaskQueryRepository(), h.store, h.deps.tx, access)

        fun ops(
            op: InstanceOperationKind,
            actor: String = ADMIN,
            businessKey: String = BK,
            target: String? = null,
            reason: String = "运维处置",
        ) = InstanceOperationCommand(
            businessKey = businessKey,
            op = op,
            actor = actor,
            target = target,
            reason = reason,
        )

        /** 把唯一停留点改成指定形态（跳步源选择只读快照的活动停留点） */
        fun reshapeSoleInst(
            h: Harness,
            block: (ActivityInstRow) -> ActivityInstRow,
        ) {
            val state = h.store.instance(BK)
            val inst = state.activityInsts.values.single()
            state.activityInsts[inst.id] = block(inst)
        }

        test("挂起 / 恢复 / 跳步 / 强终各落对应命令臂（管理员视角）") {
            val h = harness()
            val svc = writeFace(h, RecordingAccess(admin = true))

            svc.instanceOperation(ops(InstanceOperationKind.SUSPEND)).trigger shouldBe Trigger.SUSPEND.name
            svc.instanceOperation(ops(InstanceOperationKind.RESUME)).trigger shouldBe Trigger.RESUME.name
            svc.instanceOperation(ops(InstanceOperationKind.SKIP, target = "t2")).summary["to"] shouldBe "t2"
            svc.instanceOperation(ops(InstanceOperationKind.FORCE_TERMINATE)).trigger shouldBe Trigger.FORCE_TERMINATE.name
        }

        test("撤回落撤回臂——发起人自用，管理闸不问询") {
            val h = harness()
            val access = RecordingAccess(admin = false)
            val svc = writeFace(h, access)

            // 发起人（Harness 建单主体）撤回自己的实例：非管理员也放行，闸门一次都不该被问
            svc.instanceOperation(ops(InstanceOperationKind.RECALL, actor = Harness.ACTOR)).trigger shouldBe Trigger.RECALL.name
            access.checked should beEmpty()
        }

        test("四类管理型操作对非管理员一律 40965/IDENTITY 且派发前拦停") {
            val gated =
                listOf(
                    InstanceOperationKind.SKIP,
                    InstanceOperationKind.FORCE_TERMINATE,
                    InstanceOperationKind.SUSPEND,
                    InstanceOperationKind.RESUME,
                )
            val h = harness()
            val access = RecordingAccess(admin = false)
            val svc = writeFace(h, access)

            gated.forEach { op ->
                val e = shouldThrow<KortexException> { svc.instanceOperation(ops(op, actor = OUTSIDER, target = "t2")) }
                e.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED
                e.httpStatus shouldBe 409
                e.issues?.single()?.field shouldBe "denyReason"
                e.issues?.single()?.message shouldBe DenyReason.IDENTITY.name
            }
            // 逐次问询，不缓存不短路成「一次判定代表全部操作」
            access.checked shouldHaveSize gated.size
            // 拦停在派发之前：实例仍在跑
            h.store.root(BK).state shouldBe ExecutionState.RUNNING
        }

        test("跳步缺目标 = 400，且不装载实例") {
            val h = harness()
            val svc = writeFace(h, RecordingAccess(admin = true))

            val e = shouldThrow<KortexException> { svc.instanceOperation(ops(InstanceOperationKind.SKIP)) }

            e.errorCode shouldBe ErrorCodes.BAD_REQUEST
            e.message shouldBe "SKIP 目标节点必填（target）"
            h.store.root(BK).state shouldBe ExecutionState.RUNNING
        }

        test("跳步源：仅有 MI 父节点活跃时退化取它") {
            val h = harness()
            val svc = writeFace(h, RecordingAccess(admin = true))
            // 会签父节点是**唯一**活跃停留点：没有更该跳的普通停留点，退化取父节点
            reshapeSoleInst(h) { it.copy(miRole = MiRole.PARENT) }

            svc.instanceOperation(ops(InstanceOperationKind.SKIP, target = "t2")).trigger shouldBe Trigger.SKIP.name
        }

        test("无活跃停留点可跳步 = 40965") {
            val h = harness()
            val svc = writeFace(h, RecordingAccess(admin = true))
            reshapeSoleInst(h) { it.copy(state = ActivityInstState.COMPLETED) }

            val e = shouldThrow<KortexException> { svc.instanceOperation(ops(InstanceOperationKind.SKIP, target = "t2")) }

            e.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED
            e.message shouldBe "无活动停留点可跳步"
        }

        test("强终变体先过管理闸再看载荷：越权者拿不到缺项提示") {
            val h = harness()
            val access = RecordingAccess(admin = false)
            val svc = writeFace(h, access)

            // vote / comment 全缺——若先校载荷会报 400，报 40965 才证明闸在前
            val e =
                shouldThrow<KortexException> {
                    svc.complete(TaskActionCommand(taskId = 1L, actor = OUTSIDER, rejectMode = RejectMode.TERMINATE))
                }

            e.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED
            access.checked shouldBe listOf(OUTSIDER)
        }

        test("强终变体管理员缺驳回意见 = 400（与常规驳回同口径）") {
            val h = harness()
            val svc = writeFace(h, RecordingAccess(admin = true))

            val e =
                shouldThrow<KortexException> {
                    svc.complete(
                        TaskActionCommand(
                            taskId = 1L,
                            actor = ADMIN,
                            vote = "REJECT",
                            rejectMode = RejectMode.TERMINATE,
                        ),
                    )
                }

            e.errorCode shouldBe ErrorCodes.BAD_REQUEST
            e.message shouldBe "驳回意见必填（8.2 强制项）"
        }

        test("强终变体只认驳回票——投 APPROVE 却要求强终 = 载荷自相矛盾，400 且不派发") {
            val h = harness()
            val svc = writeFace(h, RecordingAccess(admin = true))

            val e =
                shouldThrow<KortexException> {
                    svc.complete(
                        TaskActionCommand(
                            taskId = 1L,
                            actor = ADMIN,
                            vote = "APPROVE",
                            comment = "同意，但顺手关停",
                            rejectMode = RejectMode.TERMINATE,
                        ),
                    )
                }

            e.errorCode shouldBe ErrorCodes.BAD_REQUEST
            e.message shouldBe "驳回意见必填（8.2 强制项）"
            // 票面与意见一起先看：自相矛盾的载荷不该推动实例
            h.store.root(BK).state shouldBe ExecutionState.RUNNING
        }

        test("驳回意见必填按空白归一——null / 空串 / 全空格在两道闸上同口径") {
            val h = harness()
            val svc = writeFace(h, RecordingAccess(admin = true))

            listOf<String?>(null, "", "   ").forEach { comment ->
                // 常规驳回闸
                val scoped =
                    shouldThrow<KortexException> {
                        svc.complete(TaskActionCommand(taskId = 1L, actor = ADMIN, vote = "REJECT", comment = comment))
                    }
                scoped.errorCode shouldBe ErrorCodes.BAD_REQUEST
                scoped.message shouldBe "驳回意见必填（8.2 强制项）"
                // 强终变体闸：先过管理闸再看票面与意见，空白意见同样拦停
                val terminated =
                    shouldThrow<KortexException> {
                        svc.complete(
                            TaskActionCommand(
                                taskId = 1L,
                                actor = ADMIN,
                                vote = "REJECT",
                                comment = comment,
                                rejectMode = RejectMode.TERMINATE,
                            ),
                        )
                    }
                terminated.errorCode shouldBe ErrorCodes.BAD_REQUEST
            }
            // 六道拦停全在派发之前
            h.store.root(BK).state shouldBe ExecutionState.RUNNING
        }

        test("办理载荷值域与驳回意见必填在校验层拦停") {
            val h = harness()
            val svc = writeFace(h, RecordingAccess(admin = true))

            val badVote = shouldThrow<KortexException> { svc.complete(TaskActionCommand(taskId = 1L, actor = ADMIN, vote = "MAYBE")) }
            badVote.errorCode shouldBe ErrorCodes.BAD_REQUEST
            badVote.message shouldBe "vote 值域外（APPROVE / REJECT）：MAYBE"

            val noComment = shouldThrow<KortexException> { svc.complete(TaskActionCommand(taskId = 1L, actor = ADMIN, vote = "REJECT")) }
            noComment.errorCode shouldBe ErrorCodes.BAD_REQUEST
            noComment.message shouldBe "驳回意见必填（8.2 强制项）"
        }

        test("转派 / 加签缺目标处理人 = 400（协议层缺项由内核兜底）") {
            val h = harness()
            val svc = writeFace(h, RecordingAccess(admin = true))

            val transfer = shouldThrow<KortexException> { svc.transfer(TaskActionCommand(taskId = 1L, actor = ADMIN)) }
            transfer.errorCode shouldBe ErrorCodes.BAD_REQUEST
            transfer.message shouldBe "转派目标处理人必填"

            val addSign = shouldThrow<KortexException> { svc.addSign(TaskActionCommand(taskId = 1L, actor = ADMIN)) }
            addSign.errorCode shouldBe ErrorCodes.BAD_REQUEST
            addSign.message shouldBe "加签目标处理人必填"
        }

        test("办理结论载体按值可比——要素齐等即同一事实，任一要素不同即两事实") {
            val completed = CompletionOutcome.Completed(7L, "COMPLETED", "COMPLETE", BK)

            completed shouldBe CompletionOutcome.Completed(7L, "COMPLETED", "COMPLETE", BK)
            completed.hashCode() shouldBe CompletionOutcome.Completed(7L, "COMPLETED", "COMPLETE", BK).hashCode()
            completed shouldNotBe CompletionOutcome.Completed(8L, "COMPLETED", "COMPLETE", BK)
            completed shouldNotBe CompletionOutcome.Completed(7L, "CLAIMED", "COMPLETE", BK)
            completed shouldNotBe CompletionOutcome.Completed(7L, "COMPLETED", "REJECT_SCOPE", BK)
            completed shouldNotBe CompletionOutcome.Completed(7L, "COMPLETED", "COMPLETE", "BK-2")

            val terminated = CompletionOutcome.Terminated(7L, "FORCE_TERMINATE", BK)

            terminated shouldBe CompletionOutcome.Terminated(7L, "FORCE_TERMINATE", BK)
            terminated.hashCode() shouldBe CompletionOutcome.Terminated(7L, "FORCE_TERMINATE", BK).hashCode()
            terminated shouldNotBe CompletionOutcome.Terminated(8L, "FORCE_TERMINATE", BK)
            terminated shouldNotBe CompletionOutcome.Terminated(7L, "SKIP", BK)
            terminated shouldNotBe CompletionOutcome.Terminated(7L, "FORCE_TERMINATE", "BK-2")
        }
    })

private const val BK = "BK-1"
private const val ADMIN = "process-admin"
private const val OUTSIDER = "worker-1"
