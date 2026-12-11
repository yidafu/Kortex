package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.api.FormDirectoryRef
import dev.yidafu.kortex.flow.api.FormVersionStructure
import dev.yidafu.kortex.flow.api.ViewBaseline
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
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionSnapshotPort
import dev.yidafu.kortex.flow.core.definition.PublishBindingValidator
import dev.yidafu.kortex.flow.core.definition.ir.BlockRefIr
import dev.yidafu.kortex.flow.core.definition.ir.FormBindingIr
import dev.yidafu.kortex.flow.core.definition.ir.IrEdge
import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.definition.ir.VersionPolicyIr
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.TimeoutJobPayload
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow
import dev.yidafu.kortex.flow.core.kernel.engine.HiWatermark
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
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/*
 * 覆盖收口补充 IT（kover 追逐第二波——负路径可达臂）：
 * 定义快照端口缺位双臂 / 定义状态 CAS 冲突 / 发布载荷双源（update 与 insert 锚）/ 超时载荷编解码
 * 全臂 / 载荷缺 action 降级 / 变更集实例锚链尾臂 / 视图解析缺席族 / 调度器生命周期门臂 /
 * vote 值域外卫语句 / 旁路孤儿任务反查臂。
 */
class FlowGateArmsIT :
    FunSpec({
        val store = PgHarness.boot()
        val defRepo = ProcessDefinitionRepository()

        beforeTest {
            truncateFlowTables()
        }

        afterTest {
            truncateFlowTables()
        }

        fun dispatcherOf(ir: ProcessIr): CommandDispatcher =
            CommandDispatcher(
                KernelDeps(
                    store = store,
                    definitions =
                        FakeDefinitions("proc-approval", ir),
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

        fun definitionService(directory: FlowGateDirectoryAdapter = FlowGateDirectoryAdapter()): FlowDefinitionService =
            FlowDefinitionService(defRepo, BpmnCompiler, directory, PublishBindingValidator(directory), FIXED_CLOCK, ExposedTx)

        // ------------------------------------------------------------ 定义快照端口缺位双臂

        test("定义快照端口——未知 defKey 与未发布定义双臂 null") {
            val svc = definitionService()
            inTx { svc.createDefinition("proc-snap", "快照端口", null, "CUSTOM", "tester") }
            val port = FlowDefinitionSnapshotPort(defRepo, FlowFormReleaseRepository())
            withClue("定义在场但零版本行 = null") { inTx { port.latestPublished("proc-snap") }.shouldBeNull() }
            withClue("定义缺席 = null") { inTx { port.latestPublished("proc-missing") }.shouldBeNull() }
        }

        // ------------------------------------------------------------ 定义状态 CAS 双臂（仓缝直测）

        test("定义状态 CAS——失配 miss 臂与命中 hit 臂与服务层 happy path") {
            val svc = definitionService()
            inTx { svc.createDefinition("proc-cas", "CAS 冲突", null, "CUSTOM", "tester") }
            val fresh = inTx { defRepo.findDef("proc-cas") }!!
            // miss 臂：expected version_no 漂移 → false（并发变更判据）
            val stamp = OffsetDateTime.parse("2026-01-01T00:00:00Z")
            inTx { defRepo.casStatus("proc-cas", fresh.versionNo + 5, "SUSPENDED", "tester", stamp) } shouldBe false
            // hit 臂：现值 CAS 命中 → true 且 version_no 自增
            inTx { defRepo.casStatus("proc-cas", fresh.versionNo, "SUSPENDED", "tester", stamp) } shouldBe true
            // 服务层 happy path：requireDef 现读现传恒命中（40901 冲突臂 = 单事务内不可达防御残差，挂账钉版注记）
            inTx { svc.changeStatus("proc-cas", "ACTIVE", "tester") }
            // 原写法此处零断言——「走通」不等于「落库」。落库面单点：casStatus 原样写 status 列 +
            // version_no 自增（ProcessDefinitionRepository.kt:113-120；toStatus 无值域校验，
            // 常量集 EDITING/PUBLISHED/SUSPENDED/DELETED 见 ProcessDefRow :40-43，"ACTIVE" 属表外值原样落列），
            // 服务层以现读 version_no 参与 CAS（FlowDefinitionService.kt:199-202）→ hit 臂 + 服务层 = 累计 +2。
            val after = inTx { defRepo.findDef("proc-cas") }!!
            after.status shouldBe "ACTIVE"
            withClue("hit 臂与服务层各推进一次 version_no") { after.versionNo shouldBe fresh.versionNo + 2 }
        }

        // ------------------------------------------------------------ MIGRATE 换钉载荷双源臂

        test("MIGRATE 换钉——update 锚与 insert 锚双源与无根执行防御臂") {
            val harnessIr = approvalChainIr()
            val dispatcher = dispatcherOf(harnessIr)
            dispatcher.dispatch(FlowCommand.Start("BK-MIG-A", "proc-approval", "alice"))
            val targetIr = approvalChainIr(approveCondition = "\${task.votes[0] == 'REJECT'}")
            // update 锚：变更集携根执行行 update（businessKey 在场）→ 原位换钉
            val snapshotA = inTx { store.loadInstance("BK-MIG-A") }!!
            inTx {
                store.apply(
                    AggregateChangeSet(
                        updateExecutions = listOf(snapshotA.root()),
                        migratedIr = targetIr,
                    ),
                )
            }
            inTx { store.loadInstance("BK-MIG-A") }!!.ir shouldBe targetIr
            // insert 锚：变更集携新根执行行（businessKey 在场——第二 elvis 臂，ExposedExecutionStore.kt:177）。
            // 子执行行 business_key 恒 null（uk_flow_business_key 全列 UNIQUE——同键双根走 23505 冲突通道，
            // 锚不可达），锚载体 = 换根迁移场景的根形行（instanceId/businessKey 双新键，parent null）
            val reRootId = inTx { SeqRowIds.next() }
            val reRoot =
                ExecutionRow(
                    id = reRootId,
                    instanceId = "BK-MIG-B",
                    parentExecutionId = null,
                    businessKey = "BK-MIG-B",
                    activityId = null,
                    scope = ScopeType.PROCESS,
                    state = ExecutionState.RUNNING,
                    isActive = true,
                    startedAt = TEST_NOW,
                    startedBy = "tester",
                )
            inTx {
                store.apply(
                    AggregateChangeSet(
                        insertExecutions = listOf(reRoot),
                        migratedIr = harnessIr,
                    ),
                )
            }
            inTx { store.loadInstance("BK-MIG-B") }!!.ir shouldBe harnessIr
            // 无根执行行防御臂：仅活动实例变更 + migratedIr → 冲突异常
            val ex =
                shouldThrow<OptimisticConflictException> {
                    inTx {
                        store.apply(
                            AggregateChangeSet(
                                updateActivityInsts = listOf(snapshotA.activityInsts.first()),
                                migratedIr = targetIr,
                            ),
                        )
                    }
                }
            ex.message!!.shouldContain("MIGRATE 换钉缺根执行行")
        }

        // ------------------------------------------------------------ 超时载荷编解码全臂

        test("超时载荷——编解码回环与缺 action 降级与非对象降级") {
            val full = TimeoutJobPayload(action = "ESCALATE", taskId = 7L, nodeKey = "t1")
            val fullJson = inTx { store.encodePayloadForTest(full) }
            inTx { store.decodePayloadForTest(fullJson) } shouldBe full
            // 缺 action → null
            val noAction =
                buildJsonObject {
                    put("taskId", JsonPrimitive(7L))
                }
            inTx { store.decodePayloadForTest(noAction) }.shouldBeNull()
            // 非对象载荷 → null
            inTx { store.decodePayloadForTest(JsonPrimitive("not-an-object")) }.shouldBeNull()
        }

        // ------------------------------------------------------------ 历史截尾水位两臂

        test("历史截尾水位——仅任务变更的变更集同样不重播历史，零水位才全量侧写") {
            val dispatcher = dispatcherOf(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-ANCHOR", "proc-approval", "alice"))
            // 前提：START 的活动实例完成写历史行（ExecutionAggregate.kt:413），同 IR 同命令的既有先例
            // = 恰好 1 行（FlowStoreIT.kt:57）；此处作阳性对照，防前提静默失真。
            val hiBefore = countOf("kx_flow_hi_activity", "instance_id", "BK-ANCHOR")
            withClue("前提：START 已写活动历史行（阳性对照）") { (hiBefore >= 1) shouldBe true }
            val snap = inTx { store.loadInstance("BK-ANCHOR") }!!
            val hiRow = snap.hiActivities.first()
            // 命中臂：水位 = 装载快照的历史行数（聚合侧算好随变更集交付），截尾与「变更集里出现
            // 哪一类行」无关——仅 updateTasks 的变更集（签收 / 转办形态）同样 drop 掉已持久化前缀。
            // 历史表只有非唯一索引，重插不报错，故截尾必须在行数上钉死。
            inTx {
                store.apply(
                    AggregateChangeSet(
                        updateTasks = listOf(snap.tasks.first()),
                        hiActivities = listOf(hiRow),
                        hiWatermark = HiWatermark(activities = 1),
                    ),
                )
            }
            withClue("水位截尾生效 ⇒ 历史行零重复") {
                countOf("kx_flow_hi_activity", "instance_id", "BK-ANCHOR") shouldBe hiBefore
            }
            withClue("任务 CAS 落库 rev+1（ExposedExecutionStore.kt:casUpdateTask）") {
                inTx { store.loadInstance("BK-ANCHOR") }!!.tasks.first().rev shouldBe snap.tasks.first().rev + 1
            }
            // 零水位臂 = 新实例语义（装载时无历史）：不截尾，携来的历史行如实全量侧写一次。
            val snapB = inTx { store.loadInstance("BK-ANCHOR") }!!
            inTx {
                store.apply(
                    AggregateChangeSet(
                        updateTasks = listOf(snapB.tasks.first()),
                        hiActivities = listOf(hiRow),
                    ),
                )
            }
            withClue("零水位（新实例语义）⇒ 全量侧写一次") {
                countOf("kx_flow_hi_activity", "instance_id", "BK-ANCHOR") shouldBe hiBefore + 1
            }
        }

        // ------------------------------------------------------------ 旁路孤儿任务反查臂

        test("rejectTargetsOf 孤儿臂——实例缺席与节点键缺席降级投票") {
            val dispatcher = dispatcherOf(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-ORPHAN", "proc-approval", "alice"))
            val snapshot = inTx { store.loadInstance("BK-ORPHAN") }!!
            val task = snapshot.tasks.single()
            // 阳性对照（2026-11-15 审查修复）：注入前后用 DB 真值取证，证明故障注入确实生效、
            // 且降级路径（实例缺席 / 任务行仍在）真实进入，而不是「SQL 没删到 / 恰好同码」。
            withClue("注入前实例头执行行必须在场") { (countOf("kx_flow_execution", "business_key", "BK-ORPHAN") >= 1) shouldBe true }
            withClue("注入前任务行必须在场") { (countOf("kx_flow_task", "business_key", "BK-ORPHAN") >= 1) shouldBe true }
            // 旁路抹掉执行行族（task 行在场、实例缺席）→ rejectTargetsOf 内 loadInstance null →
            // 白名单 emptySet 降级臂（FlowTaskService.kt:162）→ rejectTarget 淘汰 → 退化投票命令
            // → 命令上下文构造 loadInstance null → 40413 INSTANCE_NOT_FOUND（降级臂与命令侧 40413
            // 共享同一旁路态，外显同码——覆盖目标 = 降级分支行）
            // activity_inst 以 instance_id 寻址（无 business_key 列——FlowTables.kt:126）
            rawUpdate("DELETE FROM kx_flow_activity_inst WHERE instance_id = 'BK-ORPHAN'")
            rawUpdate("DELETE FROM kx_flow_execution WHERE business_key = 'BK-ORPHAN'")
            withClue("执行行必须被真的删掉（阳性对照）") { countOf("kx_flow_execution", "business_key", "BK-ORPHAN") shouldBe 0 }
            withClue("任务行仍在场 = 孤儿态成立（阳性对照）") { countOf("kx_flow_task", "business_key", "BK-ORPHAN") shouldBe 1 }
            withClue("loadInstance 必须落到 null 降级臂（阳性对照）") { inTx { store.loadInstance("BK-ORPHAN") }.shouldBeNull() }
            val svc = FlowTaskService(dispatcher, FlowTaskQueryRepository(), store, ExposedTx, AdminOpsAccess)
            val ex =
                shouldThrow<KortexException> {
                    inTx { svc.complete(TaskActionCommand(task.id, "alice", vote = "REJECT", comment = "x", rejectTarget = "t1")) }
                }
            ex.errorCode.code shouldBe 40413
        }

        // ------------------------------------------------------------ vote 值域外卫语句

        test("complete vote 值域外——40001 卫语句臂") {
            val dispatcher = dispatcherOf(approvalChainIr())
            dispatcher.dispatch(FlowCommand.Start("BK-VOTE", "proc-approval", "alice"))
            val task = inTx { store.loadInstance("BK-VOTE") }!!.tasks.single()
            val svc = FlowTaskService(dispatcher, FlowTaskQueryRepository(), store, ExposedTx, AdminOpsAccess)
            val ex =
                shouldThrow<KortexException> {
                    inTx { svc.complete(TaskActionCommand(task.id, "alice", vote = "ABSTAIN")) }
                }
            ex.errorCode.code shouldBe 40001
        }

        // ------------------------------------------------------------ 视图解析缺席族

        test("视图解析——rel 缺席与结构缺席与 actor 只读三臂") {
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
            // rel 缺席 → null
            inTx { svc.resolve("BK-NOREL", "t1", "alice") }.shouldBeNull()
            // 结构缺席（目录无该版本）= 数据异常档：不给 null 也不冒充整表单——空块集 + UNRESOLVABLE，
            // 消费侧据档保原样（呈现）/ 收紧（写入），不把「查不到结构」偷换成「全量可编辑」
            rels.register("BK-NOSTRUCT", "seed-approval-sheet", 99)
            val unresolvable = checkNotNull(inTx { svc.resolve("BK-NOSTRUCT", "t1", "alice") })
            unresolvable.baseline shouldBe ViewBaseline.UNRESOLVABLE
            unresolvable.displayBlocks.shouldBeEmpty()
            unresolvable.editableBlocks.shouldBeEmpty()
            // actor null = 只读态（实例缺席链 binding null → 整表退化展示）
            rels.register("BK-RO", "seed-approval-sheet", 1)
            val view = inTx { svc.resolve("BK-RO", "t1", null) }!!
            view.displayFieldKeys shouldBe listOf("apply-title", "approval-opinion")
            view.editableFieldKeys.shouldBeEmpty()
        }

        // ------------------------------------------------------------ 调度器生命周期门臂

        test("调度器生命周期——禁用门与重复启动与停止幂等") {
            val repo = FlowJobOpsRepository(FlowPgInfra.dataSource)
            // 缺省 config 构造臂（默认参合成构造体——kover 合成物消解）
            val defaulted = FlowJobScheduler(repo, dispatcherOf(approvalChainIr()), ExposedTx)
            withClue("构造后应为未启动态，不得擅自起轮询线程") { defaulted.isRunning() shouldBe false }

            val scheduler =
                FlowJobScheduler(repo, dispatcherOf(approvalChainIr()), ExposedTx, FlowSchedulerConfig(enabled = false))
            scheduler.start() // enabled=false 门臂——不启动线程
            withClue("enabled=false 必须拦住 start()") { scheduler.isRunning() shouldBe false }
            scheduler.stop()
            withClue("禁用态 stop 后仍为非运行态") { scheduler.isRunning() shouldBe false }

            val live =
                FlowJobScheduler(repo, dispatcherOf(approvalChainIr()), ExposedTx, FlowSchedulerConfig(pollIntervalMs = 60_000))
            live.start()
            withClue("start() 置运行态") { live.isRunning() shouldBe true }
            live.start() // running=true 重复启动门臂
            withClue("重复 start() 幂等——不重置、不二次起线程") { live.isRunning() shouldBe true }
            live.stop()
            withClue("stop() 退出运行态") { live.isRunning() shouldBe false }
            live.stop() // 停止幂等
            withClue("重复 stop() 幂等") { live.isRunning() shouldBe false }
        }

        // ------------------------------------------------------------ 发布校验 FIXED 缺版本防御臂

        test("V2 绑定校验——FIXED 缺 fixedVersion 防御跳过臂") {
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
                        IrEdge("e0", "start", "end"),
                    ),
                )
            val issues = validator.validate(ir)
            issues.none { it.level == CompileIssueLevel.ERROR } shouldBe true
        }
    })

/** FlowGateArmsIT 侧目录替身（V2 校验面） */
private class FlowGateDirectoryAdapter : FlowFormDirectoryPort {
    override fun resolve(formKey: String): FormDirectoryRef? = FormDirectoryRef(formKey, 1, false, listOf("apply-info"), emptyMap())

    override fun blocksOf(
        formKey: String,
        version: Int,
    ): List<String>? = if (version == 1) listOf("apply-info") else null

    override fun structureOf(
        formKey: String,
        version: Int,
    ): FormVersionStructure? = null
}
