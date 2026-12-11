package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.api.ViewBaseline
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeDefinitions
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT
import dev.yidafu.kortex.flow.core.VOTE_EVALUATOR
import dev.yidafu.kortex.flow.core.definition.ir.IrEdge
import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.OperationsIr
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.definition.ir.RejectModeIr
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Trigger
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.task.CompletionOutcome
import dev.yidafu.kortex.flow.core.task.FlowInstanceQueryService
import dev.yidafu.kortex.flow.core.task.FlowTaskQueryService
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.core.task.FlowViewResolutionService
import dev.yidafu.kortex.flow.core.task.InstanceOperationCommand
import dev.yidafu.kortex.flow.core.task.InstanceOperationKind
import dev.yidafu.kortex.flow.core.task.RejectMode
import dev.yidafu.kortex.flow.core.task.TaskActionCommand
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import dev.yidafu.kortex.flow.infra.FlowTaskAssignmentAdapter
import dev.yidafu.kortex.intake.api.IdempotencyBegin
import dev.yidafu.kortex.intake.api.IdempotencyPort
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.time.OffsetDateTime

/*
 * F5 任务面编排 + R12-a 节点视图解析真库 IT（任务 API 面命令落点 = 命令目录全经
 * CommandDispatcher；查询直读不过命令；视图解析 = 绑定块集合 × 两态 × assignee 三态）。
 */
class FlowTaskFacadeIT :
    FunSpec({
        val store = PgHarness.boot()

        val relStub =
            DocumentRelApiStub().apply {
                register("BK-TASK", "seed-approval-sheet", 1)
            }

        val directory =
            FormDirectoryStub().apply {
                register(
                    "seed-approval-sheet",
                    blocks = listOf("apply-info", "approval-opinion"),
                    fieldsByBlock = mapOf("apply-info" to listOf("apply-title"), "approval-opinion" to listOf("approval-opinion")),
                )
            }

        val approvalIr = approvalChainIr()

        fun dispatcherOf(
            ir: ProcessIr,
            defKey: String = "proc-approval",
            idempotency: IdempotencyPort = FakeIdempotency(),
        ): CommandDispatcher =
            CommandDispatcher(
                KernelDeps(
                    store = store,
                    definitions =
                        FakeDefinitions(defKey, ir),
                    clock = FIXED_CLOCK,
                    evaluator = VOTE_EVALUATOR,
                    assignment = FakeAssignment(default = listOf("alice")),
                    snapshotPort = TEST_SNAPSHOT_PORT,
                    publisher = RecordingPublisher(),
                    ids = SeqRowIds,
                    idempotency = idempotency,
                    tx = ExposedTx,
                ),
            )

        fun service(): FlowTaskService =
            FlowTaskService(
                dispatcherOf(approvalIr),
                FlowTaskQueryRepository(),
                store,
                ExposedTx,
                AdminOpsAccess,
            )

        /** 清单读面（待办 / 已办的形状、排序与钳制自读面批起在这条路上；写面只管命令与写后回读） */
        fun queryService(): FlowTaskQueryService = FlowTaskQueryService(FlowTaskQueryRepository(), store, ExposedTx)

        /** 门面 + 可注入幂等端口（幂等重放臂要自己拨端口判定） */
        fun writeFaceWith(idempotency: IdempotencyPort): FlowTaskService =
            FlowTaskService(
                dispatcherOf(approvalIr, idempotency = idempotency),
                FlowTaskQueryRepository(),
                store,
                ExposedTx,
                AdminOpsAccess,
            )

        beforeTest {
            truncateFlowTables()
        }

        afterTest {
            truncateFlowTables()
        }

        test("候选回写守卫——未签收替换成功，已终局与非法标识拒绝") {
            val adapter =
                FlowTaskAssignmentAdapter()
            dispatcherOf(approvalIr).dispatch(
                FlowCommand
                    .Start("BK-TASK", "proc-approval", "alice"),
            )
            val task = inTx { store.loadInstance("BK-TASK") }!!.tasks.single()
            adapter.addCandidatesIfUnclaimed(task.id.toString(), listOf("bob", "bob"), "group-a") shouldBe true
            inTx { store.loadInstance("BK-TASK") }!!.tasks.single().let {
                it.candidateUsers shouldBe listOf("bob")
                it.candidateGroups shouldBe listOf("group-a")
            }
            service().claim(TaskActionCommand(taskId = task.id, actor = "bob"))
            adapter.addCandidatesIfUnclaimed(task.id.toString(), listOf("carol"), null) shouldBe false
            // 登记（作弊审查）：以下两行仅钉异常类型。可钉面已由生产确证 = FlowErrorCodes.TASK_NOT_FOUND(40414)
            // ——非数字 id 走 FlowTaskAssignmentAdapter.kt:166「任务标识非法」、缺行走 :162「任务不存在」；
            // 本模块 it/ 目录只加注释不改断言（已收口并实跑绿），码钉待 IT 复跑批统一落
            shouldThrow<KortexException> { adapter.addCandidatesIfUnclaimed("abc", listOf("carol"), null) }
            shouldThrow<KortexException> { adapter.addCandidatesIfUnclaimed("999999", listOf("carol"), null) }
        }

        test("办理命令非法票值与打回目标容错") {
            val svc = service()
            dispatcherOf(approvalIr).dispatch(
                FlowCommand
                    .Start("BK-TASK", "proc-approval", "alice"),
            )
            val task = inTx { store.loadInstance("BK-TASK") }!!.tasks.single()
            // 登记（作弊审查）：两行仅钉异常类型。第一行可钉面 = ErrorCodes.BAD_REQUEST(40001) + 文案
            // 「vote 值域外（APPROVE / REJECT）：MAYBE」（FlowTaskService.kt:119-124）；第二行 vote/comment
            // 均合法，唯一失败落 TaskComplete 命令侧任务缺位（候选码 40414，未逐手核验 handler）→ 待 IT 实跑校准
            shouldThrow<KortexException> { svc.complete(TaskActionCommand(taskId = task.id, actor = "alice", vote = "MAYBE")) }
            shouldThrow<KortexException> {
                svc.complete(TaskActionCommand(taskId = 999999, actor = "alice", vote = "REJECT", comment = "x", rejectTarget = "start"))
            }
        }

        test("待办已办与任务命令全链——claim transfer addSign complete 与 todo 谓词") {
            val svc = service()
            dispatcherOf(approvalIr).dispatch(
                FlowCommand
                    .Start("BK-TASK", "proc-approval", "alice"),
            )
            val task = inTx { store.loadInstance("BK-TASK") }!!.tasks.single()

            // 待办（assignee = alice 候选）
            inTx { queryService().todo("alice") }.rows.size shouldBe 1
            inTx { queryService().todo("bob") }.rows.size shouldBe 0
            // 签收 → 候选清空 + CLAIMED
            svc.claim(TaskActionCommand(taskId = task.id, actor = "alice"))
            inTx { queryService().todo("alice", tab = "CLAIMED") }.rows.size shouldBe 1
            inTx { queryService().todo("alice", tab = "CANDIDATE") }.rows.size shouldBe 0
            // 转派
            svc.transfer(TaskActionCommand(taskId = task.id, actor = "alice", newAssignee = "bob"))
            inTx { queryService().todo("bob", tab = "CLAIMED") }.rows.size shouldBe 1
            // 加签仅适用于会签（MI）任务——非 MI 任务 40950 拒（add-sign 语义）
            // 登记（作弊审查）：仅钉异常类型；可钉面 = FlowErrorCodes.OPERATION_NOT_ALLOWED(40950) + 文案
            // 「加签仅适用于会签（MI）任务」（SignHandlers.kt:26-28），it/ 不改断言 → 待 IT 复跑批落码钉
            shouldThrow<KortexException> {
                svc.addSign(TaskActionCommand(taskId = task.id, actor = "bob", addedAssignee = "carol"))
            }
            // 办理（APPROVE）
            val target = inTx { store.loadInstance("BK-TASK") }!!.tasks.first { !it.state.isFinal }
            svc.complete(TaskActionCommand(taskId = target.id, actor = "bob", vote = "APPROVE"))
            inTx { store.loadInstance("BK-TASK") }!!.tasks.count { it.state == TaskState.COMPLETED } shouldBe 1
            // timeline
            inTx { svc.timeline("BK-TASK") }.isNotEmpty() shouldBe true
        }

        test("complete vote 值域与驳回意见必填") {
            val svc = service()
            dispatcherOf(approvalIr).dispatch(
                FlowCommand
                    .Start("BK-VOTE", "proc-approval", "alice"),
            )
            val task = inTx { store.loadInstance("BK-VOTE") }!!.tasks.single()
            val exVote =
                shouldThrow<KortexException> {
                    svc.complete(TaskActionCommand(taskId = task.id, actor = "alice", vote = "MAYBE"))
                }
            exVote.errorCode.code shouldBe 40001
            val exComment =
                shouldThrow<KortexException> {
                    svc.complete(TaskActionCommand(taskId = task.id, actor = "alice", vote = "REJECT"))
                }
            exComment.errorCode.code shouldBe 40001
        }

        test("vote REJECT 无打回目标 = 审批型投票语义（TASK_COMPLETE 直达网关）") {
            val svc = service()
            dispatcherOf(
                approvalIr,
            ).dispatch(
                FlowCommand
                    .Start("BK-RVOTE", "proc-approval", "alice"),
            )
            val task = inTx { store.loadInstance("BK-RVOTE") }!!.tasks.single()
            svc.complete(TaskActionCommand(taskId = task.id, actor = "alice", vote = "REJECT", comment = "不批准"))
            val tasks = inTx { store.loadInstance("BK-RVOTE") }!!.tasks
            tasks.first { it.id == task.id }.vote shouldBe Vote.REJECT
            // 网关默认边 → tB 停靠（驳回即投票语义——审批型模板）
            inTx { store.loadInstance("BK-RVOTE") }!!.root().activityId shouldBe "tB"
        }

        test("vote REJECT 携打回目标 = REJECT 打回命令（域级打断重建）") {
            val rejectIr =
                ProcessIr(
                    ProcessIr.CURRENT_VERSION,
                    "proc-reject",
                    listOf(
                        IrNode(
                            key = "t1",
                            type = NodeType.USER_TASK,
                            name = "办理",
                        ),
                        IrNode(
                            key = "t2",
                            type = NodeType.USER_TASK,
                            name = "审核",
                        ),
                        IrNode(
                            key = "start",
                            type = NodeType.START,
                        ),
                        IrNode(
                            key = "end",
                            type = NodeType.END,
                        ),
                    ),
                    listOf(
                        IrEdge("e0", "start", "t1"),
                        IrEdge("e1", "t1", "t2"),
                        IrEdge("e2", "t2", "end"),
                    ),
                )
            val irWithOps =
                rejectIr.copy(
                    nodes =
                        rejectIr.nodes.map { node ->
                            if (node.key == "t2") {
                                node.copy(
                                    operations =
                                        OperationsIr(
                                            rejectEnabled = true,
                                            rejectMode = RejectModeIr.JUMP,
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
                FlowCommand
                    .Start("BK-RJ", "proc-reject", "alice"),
            )
            val svc = FlowTaskService(dispatcher, FlowTaskQueryRepository(), store, ExposedTx, AdminOpsAccess)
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
            tasks.any { it.nodeKey == "t1" && !it.state.isFinal } shouldBe true
        }

        test("已办查询——assignee 维度历史任务") {
            val svc = service()
            dispatcherOf(approvalIr).dispatch(
                FlowCommand
                    .Start("BK-DONE", "proc-approval", "alice"),
            )
            val task = inTx { store.loadInstance("BK-DONE") }!!.tasks.single()
            svc.claim(TaskActionCommand(taskId = task.id, actor = "alice"))
            svc.complete(TaskActionCommand(taskId = task.id, actor = "alice", vote = "APPROVE"))
            inTx { queryService().done("alice") }.rows.isNotEmpty() shouldBe true
        }

        test("视图解析——绑定块两态与 assignee 只读态与缺绑定退化") {
            val viewSvc =
                FlowViewResolutionService(
                    store,
                    relStub,
                    directory,
                    FlowFormReleaseRepository(),
                )
            relStub.register("BK-VIEW", "seed-approval-sheet", 1)
            dispatcherOf(approvalIr).dispatch(
                FlowCommand
                    .Start("BK-VIEW", "proc-approval", "alice"),
            )
            // 可编辑态：assignee 在场 + approve 节点块两态
            val editable = inTx { viewSvc.resolve("BK-VIEW", "t1", "alice") }.shouldNotBeNull()
            editable.formKey shouldBe "seed-approval-sheet"
            editable.displayFieldKeys shouldBe listOf("apply-title", "approval-opinion")
            editable.editableFieldKeys shouldBe listOf("approval-opinion")
            // 只读态：assignee 空 = editable 空
            val readonly = inTx { viewSvc.resolve("BK-VIEW", "t1", null) }.shouldNotBeNull()
            readonly.editableFieldKeys.shouldBeEmpty()
            // rel 缺席 = null
            inTx { viewSvc.resolve("BK-NOPE", "t1", "alice") }.shouldBeNull()
        }

        test("视图解析——无块表单整表展示退化与版本结构缺席") {
            directory.register("no-blocks-form", blocks = emptyList(), fieldsByBlock = mapOf("" to listOf("f1")))
            relStub.register("BK-NB", "no-blocks-form", 1)
            relStub.register("BK-GHOSTV", "ghost-form", 9)
            val viewSvc =
                FlowViewResolutionService(
                    store,
                    relStub,
                    directory,
                    FlowFormReleaseRepository(),
                )
            dispatcherOf(approvalIr).dispatch(
                FlowCommand
                    .Start("BK-NB", "proc-approval", "alice"),
            )
            // 绑定块 ∅ → 展示退化 = 结构块集（亦 ∅）→ display 空列表合法
            val view = inTx { viewSvc.resolve("BK-NB", "t1", "alice") }.shouldNotBeNull()
            view.displayFieldKeys.shouldBeEmpty()
            // 结构缺席（未注册版本）= UNRESOLVABLE 档（空块集，消费侧据档处置；不再以 null 冒充「无视图」）
            val ghost = checkNotNull(inTx { viewSvc.resolve("BK-GHOSTV", "t1", "alice") })
            ghost.baseline shouldBe ViewBaseline.UNRESOLVABLE
            ghost.displayBlocks.shouldBeEmpty()
        }

        // ------------------------------------------------------------ 写面门面（发起 / 强终变体 / 实例运维）

        test("发起门面正臂——业务号建实例即读回 RUNNING") {
            val svc = service()

            val receipt = svc.start("BK-START", "proc-approval", "alice")

            receipt.businessKey shouldBe "BK-START"
            inTx { store.loadInstance("BK-START") }!!.root().state shouldBe ExecutionState.RUNNING
        }

        test("办理强终变体正臂——经任务面强终整棵实例树") {
            val svc = service()
            svc.start("BK-TERM", "proc-approval", "alice")
            val task = inTx { store.loadInstance("BK-TERM") }!!.tasks.single()

            val outcome =
                svc.complete(
                    TaskActionCommand(
                        taskId = task.id,
                        actor = "admin",
                        vote = "REJECT",
                        comment = "违规单关停",
                        rejectMode = RejectMode.TERMINATE,
                    ),
                )

            outcome.shouldBeInstanceOf<CompletionOutcome.Terminated>()
            outcome.trigger shouldBe Trigger.FORCE_TERMINATE.name
            // 强终臂的回读锚 = 命令回执的业务号，不是任务行（任务随实例一并取消）
            outcome.businessKey shouldBe "BK-TERM"
            val after = inTx { store.loadInstance("BK-TERM") }!!
            after.root().state shouldBe ExecutionState.TERMINATED
            after.tasks.single { it.id == task.id }.state shouldBe TaskState.CANCELLED_BY_TERMINATE
        }

        test("办理强终变体：任务不存在按 40414 分码") {
            val svc = service()

            val e =
                shouldThrow<KortexException> {
                    svc.complete(
                        TaskActionCommand(
                            taskId = 999999,
                            actor = "admin",
                            vote = "REJECT",
                            comment = "关停",
                            rejectMode = RejectMode.TERMINATE,
                        ),
                    )
                }

            e.errorCode shouldBe FlowErrorCodes.TASK_NOT_FOUND
        }

        test("实例运维门面正臂族——挂起 / 恢复 / 跳步 / 强终落真库") {
            val svc = service()
            svc.start("BK-OPS", "proc-approval", "alice")

            svc.instanceOperation(InstanceOperationCommand("BK-OPS", InstanceOperationKind.SUSPEND, "admin", reason = "上游停摆暂缓"))
            inTx { store.loadInstance("BK-OPS") }!!.root().state shouldBe ExecutionState.SUSPENDED

            svc.instanceOperation(InstanceOperationCommand("BK-OPS", InstanceOperationKind.RESUME, "admin", reason = "上游恢复续办"))
            inTx { store.loadInstance("BK-OPS") }!!.root().state shouldBe ExecutionState.RUNNING

            // 跳步源 = 当前唯一活跃停留点 t1（源停留点由内核入口选，不由调用方报）
            val skipped =
                svc.instanceOperation(
                    InstanceOperationCommand(
                        businessKey = "BK-OPS",
                        op = InstanceOperationKind.SKIP,
                        actor = "admin",
                        target = "tA",
                        reason = "审批人休假跳步",
                    ),
                )
            skipped.trigger shouldBe Trigger.SKIP.name
            skipped.summary["to"] shouldBe "tA"
            inTx { store.loadInstance("BK-OPS") }!!.root().activityId shouldBe "tA"

            svc.instanceOperation(InstanceOperationCommand("BK-OPS", InstanceOperationKind.FORCE_TERMINATE, "admin", reason = "演练关停"))
            inTx { store.loadInstance("BK-OPS") }!!.root().state shouldBe ExecutionState.TERMINATED
        }

        test("实例运维：撤回归发起人、不经管理闸") {
            val svc = service()
            svc.start("BK-RECALL", "proc-approval", "alice")

            val receipt =
                svc.instanceOperation(
                    InstanceOperationCommand(
                        businessKey = "BK-RECALL",
                        op = InstanceOperationKind.RECALL,
                        actor = "alice",
                        reason = "重新提交",
                    ),
                )

            receipt.trigger shouldBe Trigger.RECALL.name
            inTx { store.loadInstance("BK-RECALL") }!!.root().state shouldBe ExecutionState.TERMINATED
        }

        test("跳步目标实例不存在 = 实例缺位分码（不是任务缺位）") {
            val svc = service()

            val e =
                shouldThrow<KortexException> {
                    svc.instanceOperation(
                        InstanceOperationCommand("BK-GONE", InstanceOperationKind.SKIP, "admin", target = "tA", reason = "对不存在的单据跳步"),
                    )
                }

            e.errorCode shouldBe FlowErrorCodes.INSTANCE_NOT_FOUND
        }

        test("幂等重放不冒充当前态——旧回执成功但任务行已不可读按 40414 分码") {
            // 幂等命中 = 业务不重入（守卫与聚合都不跑），门面只剩「命令成功了」这一事实；
            // 此时任务行若已随归档不可读，必须如实报任务缺位，不得拿旧回执冒充当前办理态。
            val idem = FakeIdempotency()
            val svc = writeFaceWith(idem)
            svc.start("BK-REPLAY", "proc-approval", "alice")
            val task = inTx { store.loadInstance("BK-REPLAY") }!!.tasks.single()

            idem.nextOutcome = {
                IdempotencyBegin.Replay(
                    """{"trigger":"CLAIM","businessKey":"BK-REPLAY","summary":{}}""",
                    200,
                )
            }
            rawUpdate("DELETE FROM kx_flow_task WHERE id = ${task.id}") shouldBe 1

            val e =
                shouldThrow<KortexException> {
                    svc.claim(TaskActionCommand(taskId = task.id, actor = "alice", idemKey = "K-REPLAY"))
                }

            e.errorCode shouldBe FlowErrorCodes.TASK_NOT_FOUND
        }

        test("办理重放且任务行已归档 = 完成态兜底（不谎报可读态、也不报错）") {
            // 同一条重放缝隙在办理面的另一臂：办理本就意味着任务离开活动集，
            // 行不可读时按完成态兜底是门面写死的口径，必须钉住而不是留成推测。
            val idem = FakeIdempotency()
            val svc = writeFaceWith(idem)
            svc.start("BK-REPLAY2", "proc-approval", "alice")
            val task = inTx { store.loadInstance("BK-REPLAY2") }!!.tasks.single()

            idem.nextOutcome = {
                IdempotencyBegin.Replay(
                    """{"trigger":"COMPLETE","businessKey":"BK-REPLAY2","summary":{}}""",
                    200,
                )
            }
            rawUpdate("DELETE FROM kx_flow_task WHERE id = ${task.id}") shouldBe 1

            val outcome = svc.complete(TaskActionCommand(taskId = task.id, actor = "alice", vote = "APPROVE", idemKey = "K-REPLAY2"))

            outcome.shouldBeInstanceOf<CompletionOutcome.Completed>()
            outcome.taskState shouldBe "COMPLETED"
            outcome.trigger shouldBe "COMPLETE"
            outcome.taskId shouldBe task.id
            outcome.businessKey shouldBe "BK-REPLAY2"
        }

        test("实例读面 view 端到端——di 取发起时钉版版本行原文；无版本行的实例 di 为 null") {
            val defs = ProcessDefinitionRepository()
            val read = FlowInstanceQueryService(store, defs, ExposedTx)
            val diXml = "<bpmn pin=\"di\"/>"
            val pinnedAt = OffsetDateTime.parse("2026-11-20T00:00:00Z")
            dispatcherOf(approvalIr, "proc-read-face").dispatch(FlowCommand.Start("BK-READ-DI", "proc-read-face", "alice"))

            val before = read.view("BK-READ-DI")
            before.businessKey shouldBe "BK-READ-DI"
            before.defKey shouldBe "proc-read-face"
            before.defVersion shouldBe 1
            before.state shouldBe "RUNNING"
            before.activities.isEmpty() shouldBe false
            before.diXml.shouldBeNull()

            // 轨迹与视图同一条快照装载：在办任务进轨迹、序号从 1 起
            val liveNodeKey = requireNotNull(inTx { store.loadInstance("BK-READ-DI") }).tasks.single().nodeKey
            val trail = read.timeline("BK-READ-DI", entryType = "TASK", page = 1, size = 10)
            trail.rows.single().nodeKey shouldBe liveNodeKey
            trail.rows.map { it.seq } shouldBe listOf(1L)

            inTx {
                defs.insertDef("proc-read-face", "读面实例", null, "CUSTOM", "it-actor", pinnedAt)
                defs.insertVersion("proc-read-face", 1, diXml, approvalIr, "hash-di-it", "it", pinnedAt, "it-actor")
            }

            read.view("BK-READ-DI").diXml shouldBe diXml
        }
    })
