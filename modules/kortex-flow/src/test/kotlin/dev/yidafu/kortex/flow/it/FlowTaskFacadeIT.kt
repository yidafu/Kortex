package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.VOTE_EVALUATOR
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.core.task.TaskActionCommand
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/*
 * F5 任务面编排 + R12-a 节点视图解析真库 IT（§2.7 任务 API 面命令落点 = 命令目录全经
 * CommandDispatcher；查询直读不过命令；视图解析 = 绑定块集合 × 两态 × assignee 三态）。
 */
class FlowTaskFacadeIT {
    private val store = PgHarness.boot()

    private val relStub =
        DocumentRelApiStub().apply {
            register("BK-TASK", "seed-approval-sheet", 1)
        }

    private val directory =
        FormDirectoryStub().apply {
            register(
                "seed-approval-sheet",
                blocks = listOf("apply-info", "approval-opinion"),
                fieldsByBlock = mapOf("apply-info" to listOf("apply-title"), "approval-opinion" to listOf("approval-opinion")),
            )
        }

    private val approvalIr = approvalChainIr()

    private fun service(): FlowTaskService =
        FlowTaskService(
            dispatcherOf(approvalIr),
            FlowTaskQueryRepository(),
            store,
            ExposedTx,
        )

    private fun dispatcherOf(
        ir: dev.yidafu.kortex.flow.core.definition.ir.ProcessIr,
        defKey: String = "proc-approval",
    ): CommandDispatcher =
        CommandDispatcher(
            KernelDeps(
                store = store,
                definitions =
                    dev.yidafu.kortex.flow.core
                        .FakeDefinitions(defKey, ir),
                clock = FIXED_CLOCK,
                evaluator = VOTE_EVALUATOR,
                assignment = FakeAssignment(default = listOf("alice")),
                snapshotPort = dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT,
                publisher = RecordingPublisher(),
                ids = SeqRowIds,
                idempotency = FakeIdempotency(),
                tx = ExposedTx,
            ),
        )

    @BeforeTest
    fun setUp() {
        truncateFlowTables()
    }

    @AfterTest
    fun tearDown() {
        truncateFlowTables()
    }

    @Test
    fun `候选回写守卫——未签收替换成功，已终局与非法标识拒绝`() {
        val adapter =
            dev.yidafu.kortex.flow.infra
                .FlowTaskAssignmentAdapter()
        dispatcherOf(approvalIr).dispatch(
            dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
                .Start("BK-TASK", "proc-approval", "alice"),
        )
        val task = inTx { store.loadInstance("BK-TASK") }!!.tasks.single()
        assertTrue(adapter.addCandidatesIfUnclaimed(task.id.toString(), listOf("bob", "bob"), "group-a"))
        inTx { store.loadInstance("BK-TASK") }!!.tasks.single().let {
            assertEquals(listOf("bob"), it.candidateUsers)
            assertEquals(listOf("group-a"), it.candidateGroups)
        }
        service().claim(TaskActionCommand(taskId = task.id, actor = "bob"))
        assertTrue(!adapter.addCandidatesIfUnclaimed(task.id.toString(), listOf("carol"), null))
        assertFailsWith<KortexException> { adapter.addCandidatesIfUnclaimed("abc", listOf("carol"), null) }
        assertFailsWith<KortexException> { adapter.addCandidatesIfUnclaimed("999999", listOf("carol"), null) }
    }

    @Test
    fun `办理命令非法票值与打回目标容错`() {
        val svc = service()
        dispatcherOf(approvalIr).dispatch(
            dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
                .Start("BK-TASK", "proc-approval", "alice"),
        )
        val task = inTx { store.loadInstance("BK-TASK") }!!.tasks.single()
        assertFailsWith<KortexException> { svc.complete(TaskActionCommand(taskId = task.id, actor = "alice", vote = "MAYBE")) }
        assertFailsWith<KortexException> {
            svc.complete(TaskActionCommand(taskId = 999999, actor = "alice", vote = "REJECT", comment = "x", rejectTarget = "start"))
        }
    }

    @Test
    fun `待办已办与任务命令全链——claim transfer addSign complete 与 todo 谓词`() {
        val svc = service()
        dispatcherOf(approvalIr).dispatch(
            dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
                .Start("BK-TASK", "proc-approval", "alice"),
        )
        val task = inTx { store.loadInstance("BK-TASK") }!!.tasks.single()

        // 待办（assignee = alice 候选）
        assertEquals(1, inTx { svc.todo("alice") }.size)
        assertEquals(0, inTx { svc.todo("bob") }.size)
        // 签收 → 候选清空 + CLAIMED
        svc.claim(TaskActionCommand(taskId = task.id, actor = "alice"))
        assertEquals(1, inTx { svc.todo("alice", tab = "CLAIMED") }.size)
        assertEquals(0, inTx { svc.todo("alice", tab = "CANDIDATE") }.size)
        // 转派
        svc.transfer(TaskActionCommand(taskId = task.id, actor = "alice", newAssignee = "bob"))
        assertEquals(1, inTx { svc.todo("bob", tab = "CLAIMED") }.size)
        // 加签仅适用于会签（MI）任务——非 MI 任务 40950 拒（§2.7 add-sign 语义）
        assertFailsWith<KortexException> {
            svc.addSign(TaskActionCommand(taskId = task.id, actor = "bob", addedAssignee = "carol"))
        }
        // 办理（APPROVE）
        val target = inTx { store.loadInstance("BK-TASK") }!!.tasks.first { !it.state.isFinal }
        svc.complete(TaskActionCommand(taskId = target.id, actor = "bob", vote = "APPROVE"))
        assertEquals(1, inTx { store.loadInstance("BK-TASK") }!!.tasks.count { it.state == TaskState.COMPLETED })
        // timeline
        assertTrue(inTx { svc.timeline("BK-TASK") }.isNotEmpty())
    }

    @Test
    fun `complete vote 值域与驳回意见必填`() {
        val svc = service()
        dispatcherOf(approvalIr).dispatch(
            dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
                .Start("BK-VOTE", "proc-approval", "alice"),
        )
        val task = inTx { store.loadInstance("BK-VOTE") }!!.tasks.single()
        val exVote =
            assertFailsWith<KortexException> {
                svc.complete(TaskActionCommand(taskId = task.id, actor = "alice", vote = "MAYBE"))
            }
        assertEquals(40001, exVote.errorCode.code)
        val exComment =
            assertFailsWith<KortexException> {
                svc.complete(TaskActionCommand(taskId = task.id, actor = "alice", vote = "REJECT"))
            }
        assertEquals(40001, exComment.errorCode.code)
    }

    @Test
    fun `vote REJECT 无打回目标 = 审批型投票语义（TASK_COMPLETE 直达网关）`() {
        val svc = service()
        dispatcherOf(
            approvalIr,
        ).dispatch(
            dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
                .Start("BK-RVOTE", "proc-approval", "alice"),
        )
        val task = inTx { store.loadInstance("BK-RVOTE") }!!.tasks.single()
        svc.complete(TaskActionCommand(taskId = task.id, actor = "alice", vote = "REJECT", comment = "不批准"))
        val tasks = inTx { store.loadInstance("BK-RVOTE") }!!.tasks
        assertEquals(Vote.REJECT, tasks.first { it.id == task.id }.vote)
        // 网关默认边 → tB 停靠（驳回即投票语义——审批型模板）
        assertEquals("tB", inTx { store.loadInstance("BK-RVOTE") }!!.root().activityId)
    }

    @Test
    fun `vote REJECT 携打回目标 = REJECT 打回命令（域级打断重建）`() {
        val rejectIr =
            dev.yidafu.kortex.flow.core.definition.ir.ProcessIr(
                dev.yidafu.kortex.flow.core.definition.ir.ProcessIr.CURRENT_VERSION,
                "proc-reject",
                listOf(
                    dev.yidafu.kortex.flow.core.definition.ir.IrNode(
                        key = "t1",
                        type = dev.yidafu.kortex.flow.core.definition.ir.NodeType.USER_TASK,
                        name = "办理",
                    ),
                    dev.yidafu.kortex.flow.core.definition.ir.IrNode(
                        key = "t2",
                        type = dev.yidafu.kortex.flow.core.definition.ir.NodeType.USER_TASK,
                        name = "审核",
                    ),
                    dev.yidafu.kortex.flow.core.definition.ir.IrNode(
                        key = "start",
                        type = dev.yidafu.kortex.flow.core.definition.ir.NodeType.START,
                    ),
                    dev.yidafu.kortex.flow.core.definition.ir.IrNode(
                        key = "end",
                        type = dev.yidafu.kortex.flow.core.definition.ir.NodeType.END,
                    ),
                ),
                listOf(
                    dev.yidafu.kortex.flow.core.definition.ir
                        .IrEdge("e0", "start", "t1"),
                    dev.yidafu.kortex.flow.core.definition.ir
                        .IrEdge("e1", "t1", "t2"),
                    dev.yidafu.kortex.flow.core.definition.ir
                        .IrEdge("e2", "t2", "end"),
                ),
            )
        val irWithOps =
            rejectIr.copy(
                nodes =
                    rejectIr.nodes.map { node ->
                        if (node.key == "t2") {
                            node.copy(
                                operations =
                                    dev.yidafu.kortex.flow.core.definition.ir.OperationsIr(
                                        rejectEnabled = true,
                                        rejectMode = dev.yidafu.kortex.flow.core.definition.ir.RejectModeIr.JUMP,
                                        rejectToNodes = listOf("t1"),
                                    ),
                            )
                        } else {
                            node
                        }
                    },
            )
        val dispatcher = dispatcherOf(irWithOps, defKey = "proc-reject")
        dispatcher.dispatch(
            dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
                .Start("BK-RJ", "proc-reject", "alice"),
        )
        val svc = FlowTaskService(dispatcher, FlowTaskQueryRepository(), store, ExposedTx)
        // 先办结 t1 → t2 停靠
        val t1Task = inTx { store.loadInstance("BK-RJ") }!!.tasks.first { it.nodeKey == "t1" }
        svc.complete(TaskActionCommand(taskId = t1Task.id, actor = "alice", vote = "APPROVE"))
        val t2 = inTx { store.loadInstance("BK-RJ") }!!.tasks.first { it.nodeKey == "t2" }
        // rejectTarget 白名单解析走查询仓——调用面事务内（web 层 Spring tx 语义）
        inTx {
            svc.complete(TaskActionCommand(taskId = t2.id, actor = "alice", vote = "REJECT", comment = "退回办理", rejectTarget = "t1"))
        }
        // 打回重建：t1 活动实例重建 + 新任务
        val tasks = inTx { store.loadInstance("BK-RJ") }!!.tasks
        assertTrue(tasks.any { it.nodeKey == "t1" && !it.state.isFinal })
    }

    @Test
    fun `已办查询——assignee 维度历史任务`() {
        val svc = service()
        dispatcherOf(approvalIr).dispatch(
            dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
                .Start("BK-DONE", "proc-approval", "alice"),
        )
        val task = inTx { store.loadInstance("BK-DONE") }!!.tasks.single()
        svc.claim(TaskActionCommand(taskId = task.id, actor = "alice"))
        svc.complete(TaskActionCommand(taskId = task.id, actor = "alice", vote = "APPROVE"))
        assertTrue(inTx { svc.done("alice") }.isNotEmpty())
    }

    @Test
    fun `视图解析——绑定块两态与 assignee 只读态与缺绑定退化`() {
        val viewSvc =
            dev.yidafu.kortex.flow.core.task
                .FlowViewResolutionService(
                    store,
                    relStub,
                    directory,
                    dev.yidafu.kortex.flow.domain.repository
                        .FlowFormReleaseRepository(),
                )
        relStub.register("BK-VIEW", "seed-approval-sheet", 1)
        dispatcherOf(approvalIr).dispatch(
            dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
                .Start("BK-VIEW", "proc-approval", "alice"),
        )
        // 可编辑态：assignee 在场 + approve 节点块两态
        val editable = inTx { viewSvc.resolve("BK-VIEW", "t1", "alice") }
        assertNotNull(editable)
        assertEquals("seed-approval-sheet", editable.formKey)
        assertEquals(listOf("apply-title", "approval-opinion"), editable.displayFieldKeys)
        assertEquals(listOf("approval-opinion"), editable.editableFieldKeys)
        // 只读态：assignee 空 = editable 空
        val readonly = inTx { viewSvc.resolve("BK-VIEW", "t1", null) }
        assertNotNull(readonly)
        assertTrue(readonly.editableFieldKeys.isEmpty())
        // rel 缺席 = null
        assertEquals(null, inTx { viewSvc.resolve("BK-NOPE", "t1", "alice") })
    }

    @Test
    fun `视图解析——无块表单整表展示退化与版本结构缺席`() {
        directory.register("no-blocks-form", blocks = emptyList(), fieldsByBlock = mapOf("" to listOf("f1")))
        relStub.register("BK-NB", "no-blocks-form", 1)
        relStub.register("BK-GHOSTV", "ghost-form", 9)
        val viewSvc =
            dev.yidafu.kortex.flow.core.task
                .FlowViewResolutionService(
                    store,
                    relStub,
                    directory,
                    dev.yidafu.kortex.flow.domain.repository
                        .FlowFormReleaseRepository(),
                )
        dispatcherOf(approvalIr).dispatch(
            dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
                .Start("BK-NB", "proc-approval", "alice"),
        )
        // 绑定块 ∅ → 展示退化 = 结构块集（亦 ∅）→ display 空列表合法
        val view = inTx { viewSvc.resolve("BK-NB", "t1", "alice") }
        assertNotNull(view)
        assertTrue(view.displayFieldKeys.isEmpty())
        // 结构缺席（未注册版本）= null
        assertEquals(null, inTx { viewSvc.resolve("BK-GHOSTV", "t1", "alice") })
    }
}
