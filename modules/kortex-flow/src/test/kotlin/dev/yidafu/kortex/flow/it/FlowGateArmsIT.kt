package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.VOTE_EVALUATOR
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionSnapshotPort
import dev.yidafu.kortex.flow.core.definition.PublishBindingValidator
import dev.yidafu.kortex.flow.core.definition.ir.BlockRefIr
import dev.yidafu.kortex.flow.core.definition.ir.FormBindingIr
import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.definition.ir.VersionPolicyIr
import dev.yidafu.kortex.flow.core.kernel.TimeoutJobPayload
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.scheduler.FlowJobScheduler
import dev.yidafu.kortex.flow.core.scheduler.FlowSchedulerConfig
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.core.task.TaskActionCommand
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import java.time.OffsetDateTime
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * 覆盖收口补充 IT（kover 追逐第二波——负路径可达臂）：
 * 定义快照端口缺位双臂 / 定义状态 CAS 冲突 / 发布载荷双源（update 与 insert 锚）/ 超时载荷编解码
 * 全臂 / 载荷缺 action 降级 / 变更集实例锚链尾臂 / 视图解析缺席族 / 调度器生命周期门臂 /
 * vote 值域外卫语句 / 旁路孤儿任务反查臂。
 */
class FlowGateArmsIT {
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
                definitions =
                    dev.yidafu.kortex.flow.core
                        .FakeDefinitions("proc-approval", ir),
                clock = FIXED_CLOCK,
                evaluator = VOTE_EVALUATOR,
                assignment = FakeAssignment(),
                snapshotPort = dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT,
                publisher = RecordingPublisher(),
                ids = SeqRowIds,
                idempotency = FakeIdempotency(),
                tx = ExposedTx,
            ),
        )

    private fun definitionService(directory: FlowGateDirectoryAdapter = FlowGateDirectoryAdapter()): FlowDefinitionService =
        FlowDefinitionService(defRepo, BpmnCompiler, directory, PublishBindingValidator(directory), FIXED_CLOCK, ExposedTx)

    // ------------------------------------------------------------ 定义快照端口缺位双臂

    @Test
    fun `定义快照端口——未知 defKey 与未发布定义双臂 null`() {
        val svc = definitionService()
        inTx { svc.createDefinition("proc-snap", "快照端口", null, "CUSTOM", "tester") }
        val port = FlowDefinitionSnapshotPort(defRepo, FlowFormReleaseRepository())
        assertNull(inTx { port.latestPublished("proc-snap") }, "定义在场但零版本行 = null")
        assertNull(inTx { port.latestPublished("proc-missing") }, "定义缺席 = null")
    }

    // ------------------------------------------------------------ 定义状态 CAS 双臂（仓缝直测）

    @Test
    fun `定义状态 CAS——失配 miss 臂与命中 hit 臂与服务层 happy path`() {
        val svc = definitionService()
        inTx { svc.createDefinition("proc-cas", "CAS 冲突", null, "CUSTOM", "tester") }
        val fresh = inTx { defRepo.findDef("proc-cas") }!!
        // miss 臂：expected version_no 漂移 → false（并发变更判据）
        val stamp = OffsetDateTime.parse("2026-01-01T00:00:00Z")
        assertEquals(false, inTx { defRepo.casStatus("proc-cas", fresh.versionNo + 5, "SUSPENDED", "tester", stamp) })
        // hit 臂：现值 CAS 命中 → true 且 version_no 自增
        assertEquals(true, inTx { defRepo.casStatus("proc-cas", fresh.versionNo, "SUSPENDED", "tester", stamp) })
        // 服务层 happy path：requireDef 现读现传恒命中（40901 冲突臂 = 单事务内不可达防御残差，挂账钉版注记）
        inTx { svc.changeStatus("proc-cas", "ACTIVE", "tester") }
    }

    // ------------------------------------------------------------ MIGRATE 换钉载荷双源臂

    @Test
    fun `MIGRATE 换钉——update 锚与 insert 锚双源与无根执行防御臂`() {
        val harnessIr = approvalChainIr()
        val dispatcher = dispatcherOf(harnessIr)
        dispatcher.dispatch(FlowCommand.Start("BK-MIG-A", "proc-approval", "alice"))
        val targetIr = approvalChainIr(approveCondition = "\${task.votes[0] == 'REJECT'}")
        // update 锚：变更集携根执行行 update（businessKey 在场）→ 原位换钉
        val snapshotA = inTx { store.loadInstance("BK-MIG-A") }!!
        inTx {
            store.apply(
                dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet(
                    updateExecutions = listOf(snapshotA.root()),
                    migratedIr = targetIr,
                ),
            )
        }
        assertEquals(targetIr, inTx { store.loadInstance("BK-MIG-A") }!!.ir)
        // insert 锚：变更集携新根执行行（businessKey 在场——第二 elvis 臂，ExposedExecutionStore.kt:177）。
        // 子执行行 business_key 恒 null（uk_flow_business_key 全列 UNIQUE——同键双根走 23505 冲突通道，
        // 锚不可达），锚载体 = 换根迁移场景的根形行（instanceId/businessKey 双新键，parent null）
        val reRootId = inTx { SeqRowIds.next() }
        val reRoot =
            dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow(
                id = reRootId,
                instanceId = "BK-MIG-B",
                parentExecutionId = null,
                businessKey = "BK-MIG-B",
                activityId = null,
                scope = dev.yidafu.kortex.flow.core.kernel.engine.ScopeType.PROCESS,
                state = dev.yidafu.kortex.flow.core.kernel.ExecutionState.RUNNING,
                isActive = true,
                startedAt = dev.yidafu.kortex.flow.core.TEST_NOW,
                startedBy = "tester",
            )
        inTx {
            store.apply(
                dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet(
                    insertExecutions = listOf(reRoot),
                    migratedIr = harnessIr,
                ),
            )
        }
        assertEquals(harnessIr, inTx { store.loadInstance("BK-MIG-B") }!!.ir)
        // 无根执行行防御臂：仅活动实例变更 + migratedIr → 冲突异常
        val ex =
            assertFailsWith<dev.yidafu.kortex.flow.core.kernel.engine.OptimisticConflictException> {
                inTx {
                    store.apply(
                        dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet(
                            updateActivityInsts = listOf(snapshotA.activityInsts.first()),
                            migratedIr = targetIr,
                        ),
                    )
                }
            }
        assertTrue(ex.message!!.contains("MIGRATE 换钉缺根执行行"))
    }

    // ------------------------------------------------------------ 超时载荷编解码全臂

    @Test
    fun `超时载荷——编解码回环与缺 action 降级与非对象降级`() {
        val full = TimeoutJobPayload(action = "ESCALATE", taskId = 7L, nodeKey = "t1")
        val fullJson = inTx { store.encodePayloadForTest(full) }
        assertEquals(full, inTx { store.decodePayloadForTest(fullJson) })
        // 缺 action → null
        val noAction =
            kotlinx.serialization.json.buildJsonObject {
                put("taskId", kotlinx.serialization.json.JsonPrimitive(7L))
            }
        assertNull(inTx { store.decodePayloadForTest(noAction) })
        // 非对象载荷 → null
        assertNull(
            inTx { store.decodePayloadForTest(kotlinx.serialization.json.JsonPrimitive("not-an-object")) },
        )
    }

    // ------------------------------------------------------------ 变更集实例锚链尾臂

    @Test
    fun `changeBusinessKey 链尾臂——仅活动实例变更与仅任务变更`() {
        val dispatcher = dispatcherOf(approvalChainIr())
        dispatcher.dispatch(FlowCommand.Start("BK-ANCHOR", "proc-approval", "alice"))
        val snapshot = inTx { store.loadInstance("BK-ANCHOR") }!!
        // 仅活动实例 update（activityInst 链臂——businessKey 反查走 instanceId 同值）
        inTx {
            store.apply(
                dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet(
                    updateActivityInsts = listOf(snapshot.activityInsts.first()),
                ),
            )
        }
        // 仅任务 update（task 链尾臂）
        inTx {
            store.apply(
                dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet(
                    updateTasks = listOf(snapshot.tasks.first()),
                ),
            )
        }
        // 两臂走通 = 无异常即锚解析成功（守恒断言）
        assertEquals(1, inTx { store.loadInstance("BK-ANCHOR") }!!.activityInsts.size)
    }

    // ------------------------------------------------------------ 旁路孤儿任务反查臂

    @Test
    fun `rejectTargetsOf 孤儿臂——实例缺席与节点键缺席降级投票`() {
        val dispatcher = dispatcherOf(approvalChainIr())
        dispatcher.dispatch(FlowCommand.Start("BK-ORPHAN", "proc-approval", "alice"))
        val snapshot = inTx { store.loadInstance("BK-ORPHAN") }!!
        val task = snapshot.tasks.single()
        // 阳性对照（2026-11-15 审查修复）：注入前后用 DB 真值取证，证明故障注入确实生效、
        // 且降级路径（实例缺席 / 任务行仍在）真实进入，而不是「SQL 没删到 / 恰好同码」。
        assertTrue(countOf("kx_flow_execution", "business_key", "BK-ORPHAN") >= 1, "注入前实例头执行行必须在场")
        assertTrue(countOf("kx_flow_task", "business_key", "BK-ORPHAN") >= 1, "注入前任务行必须在场")
        // 旁路抹掉执行行族（task 行在场、实例缺席）→ rejectTargetsOf 内 loadInstance null →
        // 白名单 emptySet 降级臂（FlowTaskService.kt:162）→ rejectTarget 淘汰 → 退化投票命令
        // → 命令上下文构造 loadInstance null → 40413 INSTANCE_NOT_FOUND（降级臂与命令侧 40413
        // 共享同一旁路态，外显同码——覆盖目标 = 降级分支行）
        // activity_inst 以 instance_id 寻址（无 business_key 列——FlowTables.kt:126）
        rawUpdate("DELETE FROM kx_flow_activity_inst WHERE instance_id = 'BK-ORPHAN'")
        rawUpdate("DELETE FROM kx_flow_execution WHERE business_key = 'BK-ORPHAN'")
        assertEquals(0, countOf("kx_flow_execution", "business_key", "BK-ORPHAN"), "执行行必须被真的删掉（阳性对照）")
        assertEquals(1, countOf("kx_flow_task", "business_key", "BK-ORPHAN"), "任务行仍在场 = 孤儿态成立（阳性对照）")
        assertNull(inTx { store.loadInstance("BK-ORPHAN") }, "loadInstance 必须落到 null 降级臂（阳性对照）")
        val svc = FlowTaskService(dispatcher, FlowTaskQueryRepository(), store, ExposedTx)
        val ex =
            assertFailsWith<KortexException> {
                inTx { svc.complete(TaskActionCommand(task.id, "alice", vote = "REJECT", comment = "x", rejectTarget = "t1")) }
            }
        assertEquals(40413, ex.errorCode.code)
    }

    // ------------------------------------------------------------ vote 值域外卫语句

    @Test
    fun `complete vote 值域外——40001 卫语句臂`() {
        val dispatcher = dispatcherOf(approvalChainIr())
        dispatcher.dispatch(FlowCommand.Start("BK-VOTE", "proc-approval", "alice"))
        val task = inTx { store.loadInstance("BK-VOTE") }!!.tasks.single()
        val svc = FlowTaskService(dispatcher, FlowTaskQueryRepository(), store, ExposedTx)
        val ex =
            assertFailsWith<KortexException> {
                inTx { svc.complete(TaskActionCommand(task.id, "alice", vote = "ABSTAIN")) }
            }
        assertEquals(40001, ex.errorCode.code)
    }

    // ------------------------------------------------------------ 视图解析缺席族

    @Test
    fun `视图解析——rel 缺席与结构缺席与 assignee 只读三臂`() {
        val rels = DocumentRelApiStub()
        val directory = FormDirectoryStub()
        directory.register(
            "seed-approval-sheet",
            blocks = listOf("apply-info", "approval-opinion"),
            fieldsByBlock = mapOf("apply-info" to listOf("apply-title"), "approval-opinion" to listOf("approval-opinion")),
        )
        val svc =
            dev.yidafu.kortex.flow.core.task.FlowViewResolutionService(
                store,
                rels,
                directory,
                dev.yidafu.kortex.flow.domain.repository
                    .FlowFormReleaseRepository(),
            )
        // rel 缺席 → null
        assertNull(inTx { svc.resolve("BK-NOREL", "t1", "alice") })
        // 结构缺席（目录无该版本）→ null
        rels.register("BK-NOSTRUCT", "seed-approval-sheet", 99)
        assertNull(inTx { svc.resolve("BK-NOSTRUCT", "t1", "alice") })
        // assignee null = 只读态（实例缺席链 binding null → 整表退化展示）
        rels.register("BK-RO", "seed-approval-sheet", 1)
        val view = inTx { svc.resolve("BK-RO", "t1", null) }!!
        assertEquals(listOf("apply-title", "approval-opinion"), view.displayFieldKeys)
        assertTrue(view.editableFieldKeys.isEmpty())
    }

    // ------------------------------------------------------------ 调度器生命周期门臂

    @Test
    fun `调度器生命周期——禁用门与重复启动与停止幂等`() {
        val repo = FlowJobOpsRepository(FlowPgInfra.dataSource)
        // 缺省 config 构造臂（默认参合成构造体——kover 合成物消解）
        val defaulted = FlowJobScheduler(repo, dispatcherOf(approvalChainIr()), ExposedTx)
        assertFalse(defaulted.isRunning(), "构造后应为未启动态，不得擅自起轮询线程")

        val scheduler =
            FlowJobScheduler(repo, dispatcherOf(approvalChainIr()), ExposedTx, FlowSchedulerConfig(enabled = false))
        scheduler.start() // enabled=false 门臂——不启动线程
        assertFalse(scheduler.isRunning(), "enabled=false 必须拦住 start()")
        scheduler.stop()
        assertFalse(scheduler.isRunning(), "禁用态 stop 后仍为非运行态")

        val live =
            FlowJobScheduler(repo, dispatcherOf(approvalChainIr()), ExposedTx, FlowSchedulerConfig(pollIntervalMs = 60_000))
        live.start()
        assertTrue(live.isRunning(), "start() 置运行态")
        live.start() // running=true 重复启动门臂
        assertTrue(live.isRunning(), "重复 start() 幂等——不重置、不二次起线程")
        live.stop()
        assertFalse(live.isRunning(), "stop() 退出运行态")
        live.stop() // 停止幂等
        assertFalse(live.isRunning(), "重复 stop() 幂等")
    }

    // ------------------------------------------------------------ 发布校验 FIXED 缺版本防御臂

    @Test
    fun `V2 绑定校验——FIXED 缺 fixedVersion 防御跳过臂`() {
        val directory = FlowGateDirectoryAdapter()
        val validator = PublishBindingValidator(directory)
        val ir =
            ProcessIr(
                ProcessIr.CURRENT_VERSION,
                "proc-fixed-bare",
                listOf(
                    IrNode(
                        key = "start",
                        type = NodeType.START,
                        formBinding =
                            FormBindingIr(
                                formKey = "seed-approval-sheet",
                                formVersion = null,
                                versionPolicy = VersionPolicyIr.FIXED,
                                fixedVersion = null,
                                blocks = listOf(BlockRefIr("apply-info")),
                            ),
                    ),
                    IrNode(key = "end", type = NodeType.END),
                ),
                listOf(
                    dev.yidafu.kortex.flow.core.definition.ir
                        .IrEdge("e0", "start", "end"),
                ),
            )
        val issues = validator.validate(ir)
        assertTrue(issues.none { it.level == dev.yidafu.kortex.flow.core.definition.CompileIssueLevel.ERROR })
    }
}

/** FlowGateArmsIT 侧目录替身（V2 校验面） */
private class FlowGateDirectoryAdapter : dev.yidafu.kortex.flow.api.FlowFormDirectoryPort {
    override fun resolve(formKey: String): dev.yidafu.kortex.flow.api.FormDirectoryRef? =
        dev.yidafu.kortex.flow.api
            .FormDirectoryRef(formKey, 1, false, listOf("apply-info"), emptyMap())

    override fun blocksOf(
        formKey: String,
        version: Int,
    ): List<String>? = if (version == 1) listOf("apply-info") else null

    override fun structureOf(
        formKey: String,
        version: Int,
    ): dev.yidafu.kortex.flow.api.FormVersionStructure? = null
}
