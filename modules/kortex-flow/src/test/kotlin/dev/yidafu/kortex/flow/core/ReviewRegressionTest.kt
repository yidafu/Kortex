package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelConfig
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** 2026-12-07 复审批次回归：单命令推进预算跨嵌套续推共享 / 顺序会签拒绝动态加签。 */
class ReviewRegressionTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("单命令推进预算跨嵌套续推共享——同步服务任务回环不绕过上限") {
            val ir =
                irOf(
                    nodes =
                        listOf(
                            nodeOf("start", NodeType.START),
                            nodeOf("svc", NodeType.SERVICE_TASK) {
                                copy(serviceTask = ServiceTaskIr(carrier = ServiceTaskCarrierIr.SPI, spiTypeKey = "noop"))
                            },
                            nodeOf("end", NodeType.END),
                        ),
                    edges = listOf(edgeOf("e1", "start", "svc"), edgeOf("e2", "svc", "svc")),
                )
            val harness = Harness(ir, config = KernelConfig(maxAdvanceSteps = 5))
            val ex = shouldThrow<KortexException> { harness.start() }
            ex.errorCode.code shouldBe FlowErrorCodes.CONCURRENT_MODIFICATION.code
        }

        test("顺序会签拒绝动态加签，避免打乱冻结顺序") {
            val harness =
                Harness(
                    miIr(
                        ApprovalIr(
                            ApprovalPolicyIr.ALL,
                            sequential = true,
                        ),
                    ),
                    assignment = FakeAssignment(default = listOf("u1", "u2")),
                )
            harness.start()
            val task = harness.store.tasksOf("BK-1").single()
            val ex =
                shouldThrow<KortexException> {
                    harness.dispatcher.dispatch(FlowCommand.AddSign(task.id, addedAssignee = "u3", actor = "u1"))
                }
            ex.errorCode.code shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED.code
        }

        test("M_OF_N 缺阈值属发布拦截面外，运行期硬失败而不是猜默认值") {
            val harness =
                Harness(
                    miIr(
                        ApprovalIr(
                            ApprovalPolicyIr.M_OF_N,
                            m = null,
                        ),
                    ),
                )
            harness.start()
            val task = harness.store.tasksOf("BK-1").single()
            val ex =
                shouldThrow<KortexException> {
                    harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
                }
            ex.errorCode.code shouldBe FlowErrorCodes.KERNEL_DEFENSIVE.code
        }

        test("并行会签允许加签") {
            val parallel = Harness(miIr(approvalAny()), assignment = FakeAssignment(default = listOf("u1")))
            parallel.start()
            val task = parallel.store.tasksOf("BK-1").single()
            val receipt = parallel.dispatcher.dispatch(FlowCommand.AddSign(task.id, addedAssignee = "u2", actor = "u1"))
            receipt.trigger shouldBe "ADD_SIGN"
            // 原用例只断 trigger（回执恒为该常量）。补生产加工面：miTotal = 基数 1（NodeBehaviors.kt:164
            // `miTotal = assignees.size`）+1（SignHandlers.kt:37），随回执交出（SignHandlers.kt:64）。
            receipt.summary["miTotal"] shouldBe "2"
            // 加签任务行随命令落库：候选 = addedAssignee，回执 taskId 即该行（SignHandlers.kt:54 / :64）
            val addedId = requireNotNull(receipt.summary["taskId"]).toLong()
            val addedTask = parallel.store.tasksOf("BK-1").single { it.id == addedId }
            addedTask.candidateUsers.single() shouldBe "u2"
            // 顺序会签拒绝臂不属本用例（本文件 `顺序会签拒绝动态加签，避免打乱冻结顺序`——SignHandlers.kt:34-36）
        }

        test("发起未知定义给 40412 而不是空指针") {
            val harness = Harness(linearIr(), defKey = "proc")
            val ex = shouldThrow<KortexException> { harness.dispatcher.dispatch(FlowCommand.Start("BK-NODEF", "ghost-proc", "alice")) }
            ex.errorCode.code shouldBe FlowErrorCodes.DEF_NOT_FOUND.code
        }

        test("定义快照端口默认精确选版实现返回空而不是回落最新") {
            val port = FakeDefinitions("proc", linearIr())
            port.publishedForRelease("proc", "rel-1") shouldBe null
        }
    })
