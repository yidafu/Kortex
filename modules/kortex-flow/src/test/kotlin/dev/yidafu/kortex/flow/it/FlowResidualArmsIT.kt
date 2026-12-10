package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeDefinitions
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.TEST_NOW
import dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT
import dev.yidafu.kortex.flow.core.VOTE_EVALUATOR
import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.definition.PublishBindingValidator
import dev.yidafu.kortex.flow.core.definition.ir.OperationsIr
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.TimeoutJobPayload
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow
import dev.yidafu.kortex.flow.core.kernel.engine.JobRow
import dev.yidafu.kortex.flow.core.kernel.engine.OptimisticConflictException
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeType
import dev.yidafu.kortex.flow.core.scheduler.FlowJobScheduler
import dev.yidafu.kortex.flow.core.scheduler.FlowSchedulerConfig
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.core.task.FlowViewResolutionService
import dev.yidafu.kortex.flow.core.task.TaskActionCommand
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/*
 * kover 收口第三波（切片 D 尾批——负路径可达臂）：任务面参数卫语句（转派/加签缺目标、REJECT
 * 空意见、未知任务携打回目标）/ Reject JUMP 白名单命中分支 / 视图解析 editable 过滤与空块目录
 * 退化双臂 / 定义面重复键与未知定义卫语句 / V2 校验发起绑定 ERROR 臂 / store CAS 失配四行族
 * （execution/task/activity/job stale rev）/ store 唯一约束外 SQLException 原样透出臂。
 */
class FlowResidualArmsIT :
    FunSpec({
        val store = PgHarness.boot()
        val defRepo = ProcessDefinitionRepository()

        fun dispatcherOf(ir: ProcessIr): CommandDispatcher =
            CommandDispatcher(
                KernelDeps(
                    store = store,
                    definitions = FakeDefinitions("proc-approval", ir),
                    clock = FIXED_CLOCK,
                    evaluator = VOTE_EVALUATOR,
                    assignment = FakeAssignment(),
                    snapshotPort = TEST_SNAPSHOT_PORT,
                    publisher = RecordingPublisher(),
                    ids = SeqRowIds,
                    idempotency = FakeIdempotency(),
                    tx = ExposedTx,
                ),
            )

        fun taskService(dispatcher: CommandDispatcher): FlowTaskService =
            FlowTaskService(dispatcher, FlowTaskQueryRepository(), store, ExposedTx, AdminOpsAccess)

        fun definitionService(directory: FlowFormDirectoryPort): FlowDefinitionService =
            FlowDefinitionService(defRepo, BpmnCompiler, directory, PublishBindingValidator(directory), FIXED_CLOCK, ExposedTx)

        fun schedulerOf(dispatcher: CommandDispatcher): FlowJobScheduler =
            FlowJobScheduler(
                FlowJobOpsRepository(FlowPgInfra.dataSource),
                dispatcher,
                ExposedTx,
                FlowSchedulerConfig(enabled = true, retryMax = 5, retryBaseDelayMs = 1),
            )

        /** 节点 operations 覆写变体（JUMP 分支载体——IrNode 数据类 copy） */
        fun withOperations(
            ir: ProcessIr,
            nodeKey: String,
            operations: OperationsIr,
        ): ProcessIr = ir.copy(nodes = ir.nodes.map { if (it.key == nodeKey) it.copy(operations = operations) else it })

        beforeTest {
            truncateFlowTables()
        }

        afterTest {
            truncateFlowTables()
        }

        // ------------------------------------------------------------ 任务面参数卫语句族

        test("任务面卫语句——转派加签缺目标 40001 与 REJECT 空意见 40001 与未知任务携目标 40414") {
            val dispatcher = dispatcherOf(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-GUARD", "proc-approval", "alice"))
            val task = inTx { store.loadInstance("BK-GUARD") }!!.tasks.single()
            val svc = taskService(dispatcher)
            withClue("转派目标处理人必填") {
                shouldThrow<KortexException> {
                    inTx { svc.transfer(TaskActionCommand(task.id, "alice")) }
                }.errorCode.code shouldBe 40001
            }
            withClue("加签目标处理人必填") {
                shouldThrow<KortexException> {
                    inTx { svc.addSign(TaskActionCommand(task.id, "alice")) }
                }.errorCode.code shouldBe 40001
            }
            withClue("驳回意见必填（8.2 强制项）") {
                shouldThrow<KortexException> {
                    inTx { svc.complete(TaskActionCommand(task.id, "alice", vote = "REJECT", comment = "   ")) }
                }.errorCode.code shouldBe 40001
            }
            // 未知任务携打回目标：rejectTargetsOf 首查 businessKeyOfTask null → 白名单空集降级臂
            // → rejectTarget 淘汰退化为投票命令 → 命令侧 requireTaskKey 40414
            shouldThrow<KortexException> {
                inTx { svc.complete(TaskActionCommand(999_999L, "alice", vote = "APPROVE", comment = "ok", rejectTarget = "start")) }
            }.errorCode.code shouldBe 40414
        }

        // ------------------------------------------------------------ Reject JUMP 白名单命中分支

        test("complete REJECT 白名单命中——JUMP 打回分支重停靠") {
            val ir = withOperations(approvalChainIr(), "t1", OperationsIr(rejectToNodes = listOf("start")))
            val dispatcher = dispatcherOf(ir)
            dispatcher.dispatch(FlowCommand.Start("BK-JUMP", "proc-approval", "alice"))
            val task = inTx { store.loadInstance("BK-JUMP") }!!.tasks.single()
            val svc = taskService(dispatcher)
            inTx { svc.complete(TaskActionCommand(task.id, "alice", vote = "REJECT", comment = "打回重报", rejectTarget = "start")) }
            val after = inTx { store.loadInstance("BK-JUMP") }!!
            withClue("JUMP 回跳后 t1 重停靠新任务在场（原任务已终结迁历史）") {
                after.tasks.any { it.nodeKey == "t1" && it.id != task.id } shouldBe true
            }
        }

        // ------------------------------------------------------------ 视图解析 editable 与空块目录双臂

        test("视图解析——editable 过滤臂与空块目录退化臂") {
            val rels = DocumentRelApiStub()
            val directory = FormDirectoryStub()
            directory.register(
                "seed-approval-sheet",
                blocks = listOf("apply-info", "approval-opinion"),
                fieldsByBlock = mapOf("apply-info" to listOf("apply-title"), "approval-opinion" to listOf("approval-opinion")),
            )
            val svc =
                FlowViewResolutionService(
                    store,
                    rels,
                    directory,
                    FlowFormReleaseRepository(),
                )
            // editable 过滤臂：assignee 非空 + 绑定块 editable 标记（approval-opinion editable=true）
            val dispatcher = dispatcherOf(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-VIEW", "proc-approval", "alice"))
            rels.register("BK-VIEW", "seed-approval-sheet", 1)
            val view = inTx { svc.resolve("BK-VIEW", "t1", "alice") }!!
            view.displayFieldKeys shouldBe listOf("apply-title", "approval-opinion")
            view.editableFieldKeys shouldBe listOf("approval-opinion")
            // 空块目录退化臂：绑定块空集 → structure.blocks 兜底（displayBlocks 全量展示）
            val emptyBlocksIr =
                withOperations(approvalChainIr(), "t1", OperationsIr()).let { base ->
                    base.copy(
                        nodes =
                            base.nodes.map {
                                if (it.key ==
                                    "t1"
                                ) {
                                    it.copy(formBinding = it.formBinding?.copy(blocks = emptyList()))
                                } else {
                                    it
                                }
                            },
                    )
                }
            dispatcherOf(emptyBlocksIr).dispatch(FlowCommand.Start("BK-VIEW2", "proc-approval", "alice"))
            rels.register("BK-VIEW2", "seed-approval-sheet", 1)
            val view2 = inTx { svc.resolve("BK-VIEW2", "t1", "bob") }!!
            withClue("空绑定块 → 结构块目录兜底") { view2.displayFieldKeys shouldBe listOf("apply-title", "approval-opinion") }
            withClue("绑定块空集 → editable 空集") { view2.editableFieldKeys.isEmpty() shouldBe true }
            // 实例缺席 + assignee 非空：binding 安全调用链 null → orEmpty（editable 空集——只读退化三臂末位）
            rels.register("BK-RO2", "seed-approval-sheet", 1)
            val view3 = inTx { svc.resolve("BK-RO2", "t1", "alice") }!!
            withClue("实例缺席 editable 空集（安全调用链 null 臂）") { view3.editableFieldKeys.isEmpty() shouldBe true }
        }

        // ------------------------------------------------------------ 定义面卫语句与 V2 校验臂

        test("定义面卫语句——重复键 40901 与未知定义 40412 与 V2 发起绑定 ERROR 臂") {
            val directory = FormDirectoryStub()
            val svc = definitionService(directory)
            inTx { svc.createDefinition("proc-res-dup", "重复键", null, "CUSTOM", "tester") }
            withClue("定义键已存在") {
                shouldThrow<KortexException> {
                    inTx { svc.createDefinition("proc-res-dup", "重复键二", null, "CUSTOM", "tester") }
                }.errorCode.code shouldBe 40901
            }
            withClue("定义不存在") {
                shouldThrow<KortexException> {
                    inTx { svc.changeStatus("proc-res-missing", "SUSPENDED", "tester") }
                }.errorCode.code shouldBe 40412
            }
            // V2 校验：approvalChainIr 的 START 节点无 formBinding → V2_START_BINDING ERROR 臂
            val issues = PublishBindingValidator(directory).validate(approvalChainIr())
            withClue("发起节点未绑发起表单 ERROR 在案") {
                issues.any {
                    it.rule == "V2_START_BINDING" && it.level == CompileIssueLevel.ERROR
                } shouldBe true
            }
        }

        // ------------------------------------------------------------ store CAS 失配四行族

        test("store CAS 失配臂族——execution task activity job stale rev 冲突") {
            val dispatcher = dispatcherOf(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-CAS", "proc-approval", "alice"))
            val snap = inTx { store.loadInstance("BK-CAS") }!!
            // 手工插 job 行（无定时节点实例——CAS 载体）
            val job =
                JobRow(
                    id = inTx { SeqRowIds.next() },
                    instanceId = "BK-CAS",
                    type = JobType.TIMER,
                    nodeKey = "t1",
                    attachedToKey = "t1",
                    dueAt = TEST_NOW,
                )
            inTx {
                store.apply(
                    AggregateChangeSet(insertJobs = listOf(job)),
                )
            }
            job.expectedRev = 1

            // 逐表 CAS 失配须精确命中对应行族，而不是「任意冲突异常即通过」
            fun assertCas(
                table: String,
                block: () -> Unit,
            ) {
                val ex = shouldThrow<OptimisticConflictException> { block() }
                withClue("实际：${ex.message}") { ex.message.orEmpty().shouldContain("$table CAS 失配") }
            }

            // 旁路推 rev → 四行 CAS 全失配
            rawUpdate("UPDATE kx_flow_execution SET rev = rev + 7 WHERE id = ${snap.root().id}")
            assertCas("execution") {
                inTx {
                    store.apply(
                        AggregateChangeSet(updateExecutions = listOf(snap.root())),
                    )
                }
            }
            val task = snap.tasks.single()
            rawUpdate("UPDATE kx_flow_task SET rev = rev + 7 WHERE id = ${task.id}")
            assertCas("task") {
                inTx {
                    store.apply(
                        AggregateChangeSet(updateTasks = listOf(task)),
                    )
                }
            }
            val activity = snap.activityInsts.first()
            rawUpdate("UPDATE kx_flow_activity_inst SET rev = rev + 7 WHERE id = ${activity.id}")
            assertCas("activity_inst") {
                inTx {
                    store.apply(
                        AggregateChangeSet(updateActivityInsts = listOf(activity)),
                    )
                }
            }
            rawUpdate("UPDATE kx_flow_job SET rev = rev + 7 WHERE id = ${job.id}")
            assertCas("job") {
                inTx {
                    store.apply(
                        AggregateChangeSet(updateJobs = listOf(job)),
                    )
                }
            }
        }

        // ------------------------------------------------------------ store 唯一约束外 SQLException 透出臂

        test("store 唯一约束外 SQLException——guardUnique 原样透出不折冲突") {
            val dispatcher = dispatcherOf(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-SQL", "proc-approval", "alice"))
            val snap = inTx { store.loadInstance("BK-SQL") }!!
            // 子执行行 instanceId 超 varchar(64) → 22001 value too long（非 23505）→ 原样透出
            val longExec =
                ExecutionRow(
                    id = inTx { SeqRowIds.next() },
                    instanceId = "X".repeat(80),
                    parentExecutionId = snap.root().id,
                    businessKey = null,
                    activityId = null,
                    scope = ScopeType.PROCESS,
                    state = ExecutionState.RUNNING,
                    isActive = true,
                    startedAt = TEST_NOW,
                    startedBy = "tester",
                )
            val ex =
                shouldThrow<Exception> {
                    inTx {
                        store.apply(
                            AggregateChangeSet(insertExecutions = listOf(longExec)),
                        )
                    }
                }
            withClue("非唯一约束 SQLException 不折冲突异常（guardUnique 透出臂）") { (ex !is OptimisticConflictException) shouldBe true }
        }

        // ------------------------------------------------------------ 超时载荷 taskId 非数值降级臂

        test("超时载荷 taskId 非数值——toLongOrNull 降级 null 臂") {
            val partial =
                buildJsonObject {
                    put("action", JsonPrimitive("ESCALATE"))
                    put("taskId", JsonPrimitive("not-a-number"))
                }
            val decoded = inTx { store.decodePayloadForTest(partial) }
            decoded shouldBe TimeoutJobPayload(action = "ESCALATE", taskId = null, nodeKey = null)
        }

        // ------------------------------------------------------------ 任务面派发正臂与 ghost 节点降级

        test("任务面派发正臂——转派派发与 ghost 节点键白名单降级") {
            val dispatcher = dispatcherOf(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-DISP", "proc-approval", "alice"))
            val task = inTx { store.loadInstance("BK-DISP") }!!.tasks.single()
            val svc = taskService(dispatcher)
            // 转派正臂（命令真实派发——内核 Transfer 语义；加签正臂需 MI 会签夹具，残差注记钉版）
            inTx { svc.transfer(TaskActionCommand(task.id, "alice", newAssignee = "bob")) }
            // ghost 节点键：node_key 不在 IR → ir.node null → 白名单空集降级臂 → rejectTarget 淘汰
            // → 退化投票命令正常完成（REJECT + 意见在案，无打回）
            rawUpdate("UPDATE kx_flow_task SET node_key = 'ghost' WHERE id = ${task.id}")
            val outcome =
                inTx { svc.complete(TaskActionCommand(task.id, "bob", vote = "REJECT", comment = "降级驳回", rejectTarget = "start")) }
            // 原断言 receipt.trigger.isNotEmpty() 对任何回执恒真（trigger 是无空串产出面的 String）。
            // 降级臂的可观察面 = 走投票命令而非打回命令：白名单空集 ⇒ rejectTarget 淘汰 ⇒ dispatch
            // TaskComplete（FlowTaskService.complete 常规臂）⇒ 结论 trigger = Trigger.COMPLETE.name
            // （TaskLifecycleHandlers.kt:71-72）；打回路径的 trigger 是 REJECT_SCOPE（同文件 :143-144）。
            withClue("白名单空集降级臂：应为投票回执而非打回回执") { outcome.trigger shouldBe "COMPLETE" }
            val after = inTx { store.loadInstance("BK-DISP") }!!
            // 投票落定在原任务行：COMPLETED + 意见在案（ExecutionAggregate.kt:441-443）
            val done = after.tasks.single { it.id == task.id }
            done.state shouldBe TaskState.COMPLETED
            done.comment shouldBe "降级驳回"
            // 无打回：JUMP 路径会在 t1 重停靠新任务（对照本文件 `complete REJECT 白名单命中——JUMP 打回分支重停靠`），
            // 降级臂不得出现该新行
            withClue("降级臂无 JUMP 重停靠新任务") { after.tasks.none { it.nodeKey == "t1" && it.id != task.id } shouldBe true }
        }

        // ------------------------------------------------------------ 调度器 TIMEOUT 派发臂与锁回收臂

        test("调度器 TIMEOUT 派发臂与锁过期回收臂") {
            val dispatcher = dispatcherOf(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-SCHED", "proc-approval", "alice"))
            val job =
                JobRow(
                    id = inTx { SeqRowIds.next() },
                    instanceId = "BK-SCHED",
                    type = JobType.TIMEOUT_ACTION,
                    nodeKey = "t1",
                    attachedToKey = "t1",
                    dueAt = TEST_NOW,
                    payload = TimeoutJobPayload(action = "ESCALATE", taskId = null, nodeKey = "t1"),
                )
            inTx {
                store.apply(
                    AggregateChangeSet(insertJobs = listOf(job)),
                )
            }
            // 锁过期回收臂：旁路置 LOCKED + 过期锁 → reclaimExpired 命中（reclaimed > 0 日志臂）
            rawUpdate(
                "UPDATE kx_flow_job SET state = 'LOCKED', lock_owner = 'stale-owner', " +
                    "lock_expires_at = now() - interval '1 hour' WHERE id = ${job.id}",
            )
            val outcome = schedulerOf(dispatcher).pollOnce()
            withClue("到期作业已认领（回收 + 派发单轮完成）") { (outcome.claimed >= 1) shouldBe true }
        }

        // ------------------------------------------------------------ store 载荷编码 null 臂

        test("超时载荷编码 null 臂——taskId 与 nodeKey 缺席不落键") {
            val encoded = inTx { store.encodePayloadForTest(TimeoutJobPayload(action = "X", taskId = null, nodeKey = null)) }
            withClue("action 键在案") { encoded.toString().shouldContain("action") }
            withClue("taskId null 不落键") { encoded.toString().contains("taskId") shouldBe false }
            withClue("nodeKey null 不落键") { encoded.toString().contains("nodeKey") shouldBe false }
        }
    })
