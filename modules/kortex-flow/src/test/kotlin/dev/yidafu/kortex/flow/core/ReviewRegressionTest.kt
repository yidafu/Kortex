package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 2026-12-07 复审批次回归：单命令推进预算跨嵌套续推共享 / 顺序会签拒绝动态加签。 */
class ReviewRegressionTest {
    @Test
    fun `单命令推进预算跨嵌套续推共享——同步服务任务回环不绕过上限`() {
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
        val ex = assertFailsWith<KortexException> { harness.start() }
        assertEquals(FlowErrorCodes.CONCURRENT_MODIFICATION.code, ex.errorCode.code)
    }

    @Test
    fun `顺序会签拒绝动态加签，避免打乱冻结顺序`() {
        val harness =
            Harness(
                miIr(
                    dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr(
                        dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr.ALL,
                        sequential = true,
                    ),
                ),
                assignment = FakeAssignment(default = listOf("u1", "u2")),
            )
        harness.start()
        val task = harness.store.tasksOf("BK-1").single()
        val ex =
            assertFailsWith<KortexException> {
                harness.dispatcher.dispatch(FlowCommand.AddSign(task.id, addedAssignee = "u3", actor = "u1"))
            }
        assertEquals(FlowErrorCodes.OPERATION_NOT_ALLOWED.code, ex.errorCode.code)
    }

    @Test
    fun `M_OF_N 缺阈值属发布拦截面外，运行期硬失败而不是猜默认值`() {
        val harness =
            Harness(
                miIr(
                    dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr(
                        dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr.M_OF_N,
                        m = null,
                    ),
                ),
            )
        harness.start()
        val task = harness.store.tasksOf("BK-1").single()
        val ex =
            assertFailsWith<KortexException> {
                harness.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, Vote.APPROVE, null, "alice"))
            }
        assertEquals(FlowErrorCodes.KERNEL_DEFENSIVE.code, ex.errorCode.code)
    }

    @Test
    fun `并行会签允许加签而顺序会签拒绝`() {
        val parallel = Harness(miIr(approvalAny()), assignment = FakeAssignment(default = listOf("u1")))
        parallel.start()
        val task = parallel.store.tasksOf("BK-1").single()
        assertEquals("ADD_SIGN", parallel.dispatcher.dispatch(FlowCommand.AddSign(task.id, addedAssignee = "u2", actor = "u1")).trigger)
    }

    @Test
    fun `发起未知定义给 40412 而不是空指针`() {
        val harness = Harness(linearIr(), defKey = "proc")
        val ex = assertFailsWith<KortexException> { harness.dispatcher.dispatch(FlowCommand.Start("BK-NODEF", "ghost-proc", "alice")) }
        assertEquals(FlowErrorCodes.DEF_NOT_FOUND.code, ex.errorCode.code)
    }

    @Test
    fun `定义快照端口默认精确选版实现返回空而不是回落最新`() {
        val port = FakeDefinitions("proc", linearIr())
        assertEquals(null, port.publishedForRelease("proc", "rel-1"))
    }
}
