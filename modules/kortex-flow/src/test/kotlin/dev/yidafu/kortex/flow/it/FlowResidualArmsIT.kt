package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeDefinitions
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.TEST_NOW
import dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT
import dev.yidafu.kortex.flow.core.VOTE_EVALUATOR
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.definition.PublishBindingValidator
import dev.yidafu.kortex.flow.core.definition.ir.OperationsIr
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TimeoutJobPayload
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow
import dev.yidafu.kortex.flow.core.kernel.engine.JobRow
import dev.yidafu.kortex.flow.core.kernel.engine.OptimisticConflictException
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeType
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.core.task.FlowViewResolutionService
import dev.yidafu.kortex.flow.core.task.TaskActionCommand
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/*
 * kover 收口第三波（切片 D 尾批——负路径可达臂）：任务面参数卫语句（转派/加签缺目标、REJECT
 * 空意见、未知任务携打回目标）/ Reject JUMP 白名单命中分支 / 视图解析 editable 过滤与空块目录
 * 退化双臂 / 定义面重复键与未知定义卫语句 / V2 校验发起绑定 ERROR 臂 / store CAS 失配四行族
 * （execution/task/activity/job stale rev）/ store 唯一约束外 SQLException 原样透出臂。
 */
class FlowResidualArmsIT {
    private val store = PgHarness.boot()
    private val defRepo = ProcessDefinitionRepository()

    @BeforeTest
    fun setUp() {
        truncateFlowTables()
    }

    @AfterTest
    fun tearDown() {
        truncateFlowTables()
    }

    private fun dispatcherOf(ir: ProcessIr): CommandDispatcher =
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

    private fun taskService(dispatcher: CommandDispatcher): FlowTaskService =
        FlowTaskService(dispatcher, FlowTaskQueryRepository(), store, ExposedTx)

    private fun definitionService(directory: dev.yidafu.kortex.flow.api.FlowFormDirectoryPort): FlowDefinitionService =
        FlowDefinitionService(defRepo, BpmnCompiler, directory, PublishBindingValidator(directory), FIXED_CLOCK, ExposedTx)

    // ------------------------------------------------------------ 任务面参数卫语句族

    @Test
    fun `任务面卫语句——转派加签缺目标 40001 与 REJECT 空意见 40001 与未知任务携目标 40414`() {
        val dispatcher = dispatcherOf(approvalChainIr())
        dispatcher.dispatch(FlowCommand.Start("BK-GUARD", "proc-approval", "alice"))
        val task = inTx { store.loadInstance("BK-GUARD") }!!.tasks.single()
        val svc = taskService(dispatcher)
        assertEquals(
            40001,
            assertFailsWith<KortexException> {
                inTx { svc.transfer(TaskActionCommand(task.id, "alice")) }
            }.errorCode.code,
            "转派目标处理人必填",
        )
        assertEquals(
            40001,
            assertFailsWith<KortexException> {
                inTx { svc.addSign(TaskActionCommand(task.id, "alice")) }
            }.errorCode.code,
            "加签目标处理人必填",
        )
        assertEquals(
            40001,
            assertFailsWith<KortexException> {
                inTx { svc.complete(TaskActionCommand(task.id, "alice", vote = "REJECT", comment = "   ")) }
            }.errorCode.code,
            "驳回意见必填（8.2 强制项）",
        )
        // 未知任务携打回目标：rejectTargetsOf 首查 businessKeyOfTask null → 白名单空集降级臂
        // → rejectTarget 淘汰退化为投票命令 → 命令侧 requireTaskKey 40414
        assertEquals(
            40414,
            assertFailsWith<KortexException> {
                inTx { svc.complete(TaskActionCommand(999_999L, "alice", vote = "APPROVE", comment = "ok", rejectTarget = "start")) }
            }.errorCode.code,
        )
    }

    // ------------------------------------------------------------ Reject JUMP 白名单命中分支

    @Test
    fun `complete REJECT 白名单命中——JUMP 打回分支重停靠`() {
        val ir = withOperations(approvalChainIr(), "t1", OperationsIr(rejectToNodes = listOf("start")))
        val dispatcher = dispatcherOf(ir)
        dispatcher.dispatch(FlowCommand.Start("BK-JUMP", "proc-approval", "alice"))
        val task = inTx { store.loadInstance("BK-JUMP") }!!.tasks.single()
        val svc = taskService(dispatcher)
        inTx { svc.complete(TaskActionCommand(task.id, "alice", vote = "REJECT", comment = "打回重报", rejectTarget = "start")) }
        val after = inTx { store.loadInstance("BK-JUMP") }!!
        assertTrue(
            after.tasks.any { it.nodeKey == "t1" && it.id != task.id },
            "JUMP 回跳后 t1 重停靠新任务在场（原任务已终结迁历史）",
        )
    }

    // ------------------------------------------------------------ 视图解析 editable 与空块目录双臂

    @Test
    fun `视图解析——editable 过滤臂与空块目录退化臂`() {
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
                dev.yidafu.kortex.flow.domain.repository
                    .FlowFormReleaseRepository(),
            )
        // editable 过滤臂：assignee 非空 + 绑定块 editable 标记（approval-opinion editable=true）
        val dispatcher = dispatcherOf(approvalChainIr())
        dispatcher.dispatch(FlowCommand.Start("BK-VIEW", "proc-approval", "alice"))
        rels.register("BK-VIEW", "seed-approval-sheet", 1)
        val view = inTx { svc.resolve("BK-VIEW", "t1", "alice") }!!
        assertEquals(listOf("apply-title", "approval-opinion"), view.displayFieldKeys)
        assertEquals(listOf("approval-opinion"), view.editableFieldKeys)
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
        assertEquals(listOf("apply-title", "approval-opinion"), view2.displayFieldKeys, "空绑定块 → 结构块目录兜底")
        assertTrue(view2.editableFieldKeys.isEmpty(), "绑定块空集 → editable 空集")
        // 实例缺席 + assignee 非空：binding 安全调用链 null → orEmpty（editable 空集——只读退化三臂末位）
        rels.register("BK-RO2", "seed-approval-sheet", 1)
        val view3 = inTx { svc.resolve("BK-RO2", "t1", "alice") }!!
        assertTrue(view3.editableFieldKeys.isEmpty(), "实例缺席 editable 空集（安全调用链 null 臂）")
    }

    // ------------------------------------------------------------ 定义面卫语句与 V2 校验臂

    @Test
    fun `定义面卫语句——重复键 40901 与未知定义 40412 与 V2 发起绑定 ERROR 臂`() {
        val directory = FormDirectoryStub()
        val svc = definitionService(directory)
        inTx { svc.createDefinition("proc-res-dup", "重复键", null, "CUSTOM", "tester") }
        assertEquals(
            40901,
            assertFailsWith<KortexException> {
                inTx { svc.createDefinition("proc-res-dup", "重复键二", null, "CUSTOM", "tester") }
            }.errorCode.code,
            "定义键已存在",
        )
        assertEquals(
            40412,
            assertFailsWith<KortexException> {
                inTx { svc.changeStatus("proc-res-missing", "SUSPENDED", "tester") }
            }.errorCode.code,
            "定义不存在",
        )
        // V2 校验：approvalChainIr 的 START 节点无 formBinding → V2_START_BINDING ERROR 臂
        val issues = PublishBindingValidator(directory).validate(approvalChainIr())
        assertTrue(
            issues.any {
                it.rule == "V2_START_BINDING" && it.level == dev.yidafu.kortex.flow.core.definition.CompileIssueLevel.ERROR
            },
            "发起节点未绑发起表单 ERROR 在案",
        )
    }

    // ------------------------------------------------------------ store CAS 失配四行族

    @Test
    fun `store CAS 失配臂族——execution task activity job stale rev 冲突`() {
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
                dev.yidafu.kortex.flow.core.kernel.engine
                    .AggregateChangeSet(insertJobs = listOf(job)),
            )
        }
        job.expectedRev = 1

        // 逐表 CAS 失配须精确命中对应行族，而不是「任意冲突异常即通过」
        fun assertCas(
            table: String,
            block: () -> Unit,
        ) {
            val ex = assertFailsWith<OptimisticConflictException>(block = block)
            assertTrue(ex.message.orEmpty().contains("$table CAS 失配"), "实际：${ex.message}")
        }

        // 旁路推 rev → 四行 CAS 全失配
        rawUpdate("UPDATE kx_flow_execution SET rev = rev + 7 WHERE id = ${snap.root().id}")
        assertCas("execution") {
            inTx {
                store.apply(
                    dev.yidafu.kortex.flow.core.kernel.engine
                        .AggregateChangeSet(updateExecutions = listOf(snap.root())),
                )
            }
        }
        val task = snap.tasks.single()
        rawUpdate("UPDATE kx_flow_task SET rev = rev + 7 WHERE id = ${task.id}")
        assertCas("task") {
            inTx {
                store.apply(
                    dev.yidafu.kortex.flow.core.kernel.engine
                        .AggregateChangeSet(updateTasks = listOf(task)),
                )
            }
        }
        val activity = snap.activityInsts.first()
        rawUpdate("UPDATE kx_flow_activity_inst SET rev = rev + 7 WHERE id = ${activity.id}")
        assertCas("activity_inst") {
            inTx {
                store.apply(
                    dev.yidafu.kortex.flow.core.kernel.engine
                        .AggregateChangeSet(updateActivityInsts = listOf(activity)),
                )
            }
        }
        rawUpdate("UPDATE kx_flow_job SET rev = rev + 7 WHERE id = ${job.id}")
        assertCas("job") {
            inTx {
                store.apply(
                    dev.yidafu.kortex.flow.core.kernel.engine
                        .AggregateChangeSet(updateJobs = listOf(job)),
                )
            }
        }
    }

    // ------------------------------------------------------------ store 唯一约束外 SQLException 透出臂

    @Test
    fun `store 唯一约束外 SQLException——guardUnique 原样透出不折冲突`() {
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
            assertFailsWith<Exception> {
                inTx {
                    store.apply(
                        dev.yidafu.kortex.flow.core.kernel.engine
                            .AggregateChangeSet(insertExecutions = listOf(longExec)),
                    )
                }
            }
        assertTrue(ex !is OptimisticConflictException, "非唯一约束 SQLException 不折冲突异常（guardUnique 透出臂）")
    }

    // ------------------------------------------------------------ 超时载荷 taskId 非数值降级臂

    @Test
    fun `超时载荷 taskId 非数值——toLongOrNull 降级 null 臂`() {
        val partial =
            kotlinx.serialization.json.buildJsonObject {
                put("action", kotlinx.serialization.json.JsonPrimitive("ESCALATE"))
                put("taskId", kotlinx.serialization.json.JsonPrimitive("not-a-number"))
            }
        val decoded = inTx { store.decodePayloadForTest(partial) }
        assertEquals(TimeoutJobPayload(action = "ESCALATE", taskId = null, nodeKey = null), decoded)
    }

    // ------------------------------------------------------------ 任务面派发正臂与 ghost 节点降级

    @Test
    fun `任务面派发正臂——转派派发与 ghost 节点键白名单降级`() {
        val dispatcher = dispatcherOf(approvalChainIr())
        dispatcher.dispatch(FlowCommand.Start("BK-DISP", "proc-approval", "alice"))
        val task = inTx { store.loadInstance("BK-DISP") }!!.tasks.single()
        val svc = taskService(dispatcher)
        // 转派正臂（命令真实派发——内核 Transfer 语义；加签正臂需 MI 会签夹具，残差注记钉版）
        inTx { svc.transfer(TaskActionCommand(task.id, "alice", newAssignee = "bob")) }
        // ghost 节点键：node_key 不在 IR → ir.node null → 白名单空集降级臂 → rejectTarget 淘汰
        // → 退化投票命令正常完成（REJECT + 意见在案，无打回）
        rawUpdate("UPDATE kx_flow_task SET node_key = 'ghost' WHERE id = ${task.id}")
        val receipt =
            inTx { svc.complete(TaskActionCommand(task.id, "bob", vote = "REJECT", comment = "降级驳回", rejectTarget = "start")) }
        assertTrue(receipt.trigger.isNotEmpty(), "降级投票命令收讫（白名单空集降级臂已行使）")
    }

    // ------------------------------------------------------------ 调度器 TIMEOUT 派发臂与锁回收臂

    @Test
    fun `调度器 TIMEOUT 派发臂与锁过期回收臂`() {
        val dispatcher = dispatcherOf(approvalChainIr())
        dispatcher.dispatch(FlowCommand.Start("BK-SCHED", "proc-approval", "alice"))
        val job =
            dev.yidafu.kortex.flow.core.kernel.engine.JobRow(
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
                dev.yidafu.kortex.flow.core.kernel.engine
                    .AggregateChangeSet(insertJobs = listOf(job)),
            )
        }
        // 锁过期回收臂：旁路置 LOCKED + 过期锁 → reclaimExpired 命中（reclaimed > 0 日志臂）
        rawUpdate(
            "UPDATE kx_flow_job SET state = 'LOCKED', lock_owner = 'stale-owner', " +
                "lock_expires_at = now() - interval '1 hour' WHERE id = ${job.id}",
        )
        val outcome = schedulerOf(dispatcher).pollOnce()
        assertTrue(outcome.claimed >= 1, "到期作业已认领（回收 + 派发单轮完成）")
    }

    private fun schedulerOf(dispatcher: CommandDispatcher): dev.yidafu.kortex.flow.core.scheduler.FlowJobScheduler =
        dev.yidafu.kortex.flow.core.scheduler.FlowJobScheduler(
            FlowJobOpsRepository(FlowPgInfra.dataSource),
            dispatcher,
            ExposedTx,
            dev.yidafu.kortex.flow.core.scheduler
                .FlowSchedulerConfig(enabled = true, retryMax = 5, retryBaseDelayMs = 1),
        )

    // ------------------------------------------------------------ store 载荷编码 null 臂

    @Test
    fun `超时载荷编码 null 臂——taskId 与 nodeKey 缺席不落键`() {
        val encoded = inTx { store.encodePayloadForTest(TimeoutJobPayload(action = "X", taskId = null, nodeKey = null)) }
        assertTrue(encoded.toString().contains("action"), "action 键在案")
        assertTrue(!encoded.toString().contains("taskId"), "taskId null 不落键")
        assertTrue(!encoded.toString().contains("nodeKey"), "nodeKey null 不落键")
    }

    // ------------------------------------------------------------ 内部装配

    /** 节点 operations 覆写变体（JUMP 分支载体——IrNode 数据类 copy） */
    private fun withOperations(
        ir: ProcessIr,
        nodeKey: String,
        operations: OperationsIr,
    ): ProcessIr = ir.copy(nodes = ir.nodes.map { if (it.key == nodeKey) it.copy(operations = operations) else it })
}
