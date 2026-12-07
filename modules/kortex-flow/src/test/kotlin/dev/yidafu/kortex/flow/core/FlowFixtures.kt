package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.flow.core.definition.ir.ConditionIr
import dev.yidafu.kortex.flow.core.definition.ir.IrEdge
import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.TimeoutJobPayload
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.KernelConfig
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.core.kernel.engine.ActivityInstRow
import dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceSnapshot
import dev.yidafu.kortex.flow.core.kernel.engine.JobRow
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.flow.core.kernel.engine.OptimisticConflictException
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeType
import dev.yidafu.kortex.flow.core.kernel.engine.TaskRow
import dev.yidafu.kortex.flow.core.kernel.ports.AssignmentPort
import dev.yidafu.kortex.flow.core.kernel.ports.AssignmentQuery
import dev.yidafu.kortex.flow.core.kernel.ports.ConditionEvaluatorPort
import dev.yidafu.kortex.flow.core.kernel.ports.DefinitionSnapshotPort
import dev.yidafu.kortex.flow.core.kernel.ports.EventPublisherPort
import dev.yidafu.kortex.flow.core.kernel.ports.FlowClock
import dev.yidafu.kortex.flow.core.kernel.ports.PublishedDefinition
import dev.yidafu.kortex.flow.core.kernel.ports.RowIdSequence
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskRequest
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskResult
import dev.yidafu.kortex.flow.core.kernel.ports.SnapshotProjectionPort
import dev.yidafu.kortex.intake.api.IdempotencyBegin
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.intake.api.IdempotencyScope
import dev.yidafu.kortex.message.api.KEvent
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 固定测试钟（确定性执行迹——差分钉钟口径） */
val TEST_NOW: Instant = Instant.parse("2026-01-01T00:00:00Z")

val FIXED_CLOCK: FlowClock = FlowClock { TEST_NOW }

/** 行主键计数器 */
class TestRowIds : RowIdSequence {
    private var n = 0L

    override fun next(): Long = ++n
}

/** 条件求值替身：表达式含 "true" 判真（UEL 翻译后的比较子集直读） */
val TEST_EVALUATOR: ConditionEvaluatorPort =
    ConditionEvaluatorPort { source, _ -> source == "true" || source.contains("== true") || source.contains("==true") }

/** 投影替身：businessKey → 单字段视图（fieldA = true） */
val TEST_SNAPSHOT_PORT: SnapshotProjectionPort =
    SnapshotProjectionPort { key ->
        if (key.isEmpty()) {
            null
        } else {
            buildJsonObject {
                put("fieldA", true)
                put("businessKey", key)
            }
        }
    }

/** IR 构图 DSL */
fun irOf(
    key: String = "proc",
    nodes: List<IrNode>,
    edges: List<IrEdge>,
): ProcessIr = ProcessIr(ProcessIr.CURRENT_VERSION, key, nodes, edges)

fun nodeOf(
    key: String,
    type: NodeType,
    parentKey: String? = null,
    name: String? = key,
    modify: IrNode.() -> IrNode = { this },
): IrNode = IrNode(key = key, type = type, parentKey = parentKey, name = name).modify()

fun edgeOf(
    key: String,
    from: String,
    to: String,
    condition: ConditionIr? = null,
    isDefault: Boolean = false,
): IrEdge = IrEdge(key = key, source = from, target = to, condition = condition, isDefault = isDefault)

fun conditionOf(source: String): ConditionIr = ConditionIr(source = source)

/** 线性图：start → t1 → end */
fun linearIr(): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("t1", NodeType.USER_TASK),
                nodeOf("end", NodeType.END),
            ),
        edges = listOf(edgeOf("e1", "start", "t1"), edgeOf("e2", "t1", "end")),
    )

/** 双任务图：start → t1 → t2 → end */
fun twoTaskIr(): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("t1", NodeType.USER_TASK),
                nodeOf("t2", NodeType.USER_TASK),
                nodeOf("end", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e1", "start", "t1"),
                edgeOf("e2", "t1", "t2"),
                edgeOf("e3", "t2", "end"),
            ),
    )

/** fork/join 图：start → fork → (a | b) → join → end */
fun forkJoinIr(): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("fork", NodeType.PARALLEL_GATEWAY),
                nodeOf("a", NodeType.USER_TASK),
                nodeOf("b", NodeType.USER_TASK),
                nodeOf("join", NodeType.PARALLEL_GATEWAY),
                nodeOf("end", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e1", "start", "fork"),
                edgeOf("e2", "fork", "a"),
                edgeOf("e3", "fork", "b"),
                edgeOf("e4", "a", "join"),
                edgeOf("e5", "b", "join"),
                edgeOf("e6", "join", "end"),
            ),
    )

/** MI 会签图：start → mi(并行 ALL) → end */
fun miIr(approval: dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("mi", NodeType.MI_TASK, name = "会签") { copy(approval = approval) },
                nodeOf("end", NodeType.END),
            ),
        edges = listOf(edgeOf("e1", "start", "mi"), edgeOf("e2", "mi", "end")),
    )

/** 子流程图：start → sp(内部 start → endIn) → end */
fun subprocessIr(): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("sp", NodeType.SUBPROCESS),
                nodeOf("spStart", NodeType.START, parentKey = "sp"),
                nodeOf("spEnd", NodeType.END, parentKey = "sp"),
                nodeOf("end", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e1", "start", "sp"),
                edgeOf("se1", "spStart", "spEnd"),
                edgeOf("e2", "sp", "end"),
            ),
    )

/** 服务任务图：start → svc → t1 → end（svcEndDirect = svc 直连 end——实例完成传播用） */
fun serviceTaskIr(
    config: dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr =
        dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr(
            dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr.SPI,
            spiTypeKey = "noop",
        ),
    svcEndDirect: Boolean = false,
): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("svc", NodeType.SERVICE_TASK) { copy(serviceTask = config) },
                nodeOf("t1", NodeType.USER_TASK),
                nodeOf("end", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e1", "start", "svc"),
                if (svcEndDirect) edgeOf("e2", "svc", "end") else edgeOf("e2", "svc", "t1"),
                edgeOf("e3", "t1", "end"),
            ),
    )

/** 服务任务执行器替身：请求记录 + 结果回放（多结果 = 按序消费，单结果 = 恒返） */
class FakeServiceTaskExecutor(
    private val results: List<ServiceTaskResult> = listOf(ServiceTaskResult.NOOP_SUCCESS),
) : ServiceTaskExecutorPort {
    val requests = mutableListOf<ServiceTaskRequest>()

    override fun execute(request: ServiceTaskRequest): ServiceTaskResult {
        requests += request
        return if (results.size > 1) results[requestCount++ % results.size] else results.first()
    }

    private var requestCount: Int = 0
}

/** 边界定时图：start → t1（挂中断边界 + 超时动作）→ end */
fun boundaryIr(cancelActivity: Boolean = true): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("t1", NodeType.USER_TASK) {
                    copy(
                        timeout =
                            dev.yidafu.kortex.flow.core.definition.ir.TimeoutIr(
                                actions = listOf(dev.yidafu.kortex.flow.core.definition.ir.TimeoutActionIr.REMIND),
                            ),
                        timer =
                            dev.yidafu.kortex.flow.core.definition.ir
                                .TimerIr("PT1H"),
                    )
                },
                nodeOf("bd", NodeType.BOUNDARY_TIMER) {
                    copy(
                        attachedTo = "t1",
                        cancelActivity = cancelActivity,
                        timer =
                            dev.yidafu.kortex.flow.core.definition.ir
                                .TimerIr("PT2H"),
                    )
                },
                nodeOf("end", NodeType.END),
                nodeOf("bdEnd", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e1", "start", "t1"),
                edgeOf("e2", "t1", "end"),
                edgeOf("be1", "bd", "bdEnd"),
            ),
    )

/** 排他网关图：start → gw →(cond true) tA / (default) tB → end */
fun gatewayIr(conditionSource: String = "\${fieldA == true}"): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("gw", NodeType.EXCLUSIVE_GATEWAY),
                nodeOf("tA", NodeType.USER_TASK),
                nodeOf("tB", NodeType.USER_TASK),
                nodeOf("end", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e1", "start", "gw"),
                edgeOf("e2", "gw", "tA", condition = conditionOf(conditionSource)),
                edgeOf("e3", "gw", "tB", isDefault = true),
                edgeOf("e4", "tA", "end"),
                edgeOf("e5", "tB", "end"),
            ),
    )

/** 定时捕获图：start → wait → end */
fun timerIr(): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("wait", NodeType.INTERMEDIATE_TIMER) {
                    copy(
                        timer =
                            dev.yidafu.kortex.flow.core.definition.ir
                                .TimerIr("PT10M"),
                    )
                },
                nodeOf("end", NodeType.END),
            ),
        edges = listOf(edgeOf("e1", "start", "wait"), edgeOf("e2", "wait", "end")),
    )

/** 内存聚合存储替身（CAS 校验 + 唯一约束冲突同通道 + 可注入冲突失败） */
class FakeStore : ExecutionStore {
    class State(
        var ir: ProcessIr,
        var defKey: String = "proc",
        var version: Int = 1,
        val executions: LinkedHashMap<Long, ExecutionRow> = LinkedHashMap(),
        val activityInsts: LinkedHashMap<Long, ActivityInstRow> = LinkedHashMap(),
        val tasks: LinkedHashMap<Long, TaskRow> = LinkedHashMap(),
        val jobs: LinkedHashMap<Long, JobRow> = LinkedHashMap(),
        val transitionLogs: MutableList<dev.yidafu.kortex.flow.core.kernel.engine.TransitionLogRow> = mutableListOf(),
        val hiActivities: MutableList<dev.yidafu.kortex.flow.core.kernel.engine.HiActivityRow> = mutableListOf(),
        val hiTasks: MutableList<dev.yidafu.kortex.flow.core.kernel.engine.HiTaskRow> = mutableListOf(),
        val hiJobs: MutableList<dev.yidafu.kortex.flow.core.kernel.engine.HiJobRow> = mutableListOf(),
    )

    val states = LinkedHashMap<String, State>()
    val appliedChanges = mutableListOf<AggregateChangeSet>()

    /** 前 N 次 apply 抛冲突（乐观锁重试模拟） */
    var failNextApplies: Int = 0

    override fun loadInstance(businessKey: String): InstanceSnapshot? {
        val st = states[businessKey] ?: return null
        // 快照行 expectedRev 对齐已提交 rev（聚合重载即乐观锁预期——FL3 重载纪律）
        return InstanceSnapshot(
            ir = st.ir,
            defKey = st.defKey,
            version = st.version,
            executions = st.executions.values.map { it.copy(expectedRev = it.rev) },
            activityInsts = st.activityInsts.values.map { it.copy(expectedRev = it.rev) },
            tasks = st.tasks.values.map { it.copy(expectedRev = it.rev) },
            jobs = st.jobs.values.map { it.copy(expectedRev = it.rev) },
            hiActivities = st.hiActivities.toList(),
            hiTasks = st.hiTasks.toList(),
            hiJobs = st.hiJobs.toList(),
        )
    }

    override fun apply(change: AggregateChangeSet) {
        if (failNextApplies > 0) {
            failNextApplies--
            throw OptimisticConflictException("注入的乐观锁冲突")
        }
        appliedChanges.add(change)
        val binding = change.newInstanceBinding

        fun stateOf(instanceId: String): State =
            states.getOrPut(instanceId) {
                requireNotNull(binding) { "新实例 flush 必携 InstanceBinding：$instanceId" }
                State(ir = binding.ir, defKey = binding.defKey, version = binding.version)
            }
        change.insertActivityInsts.forEach { stateOf(it.instanceId).activityInsts[it.id] = it.copy(rev = 1) }
        change.updateActivityInsts.forEach { upd ->
            val cur = stateOf(upd.instanceId).activityInsts.getValue(upd.id)
            require(cur.rev == upd.expectedRev) { "activity_inst CAS 失配：${upd.id}" }
            stateOf(upd.instanceId).activityInsts[upd.id] = upd.copy(rev = cur.rev + 1, expectedRev = cur.rev)
        }
        change.insertExecutions.forEach { stateOf(it.instanceId).executions[it.id] = it.copy(rev = 1) }
        change.updateExecutions.forEach { upd ->
            val cur = stateOf(upd.instanceId).executions.getValue(upd.id)
            require(cur.rev == upd.expectedRev) { "execution CAS 失配：${upd.id}" }
            stateOf(upd.instanceId).executions[upd.id] = upd.copy(rev = cur.rev + 1, expectedRev = cur.rev)
        }
        change.insertTasks.forEach { stateOf(it.instanceId).tasks[it.id] = it.copy(rev = 1) }
        change.updateTasks.forEach { upd ->
            val cur = stateOf(upd.instanceId).tasks.getValue(upd.id)
            require(cur.rev == upd.expectedRev) { "task CAS 失配：${upd.id}" }
            stateOf(upd.instanceId).tasks[upd.id] = upd.copy(rev = cur.rev + 1, expectedRev = cur.rev)
        }
        change.insertJobs.forEach { stateOf(it.instanceId).jobs[it.id] = it.copy(rev = 1) }
        change.transitionLogs.forEach { stateOf(it.instanceId).transitionLogs.add(it) }
        change.hiActivities.forEach { stateOf(it.instanceId).hiActivities.add(it) }
        change.hiTasks.forEach { stateOf(it.instanceId).hiTasks.add(it) }
        change.hiJobs.forEach { stateOf(it.instanceId).hiJobs.add(it) }
        change.updateJobs.forEach { upd ->
            val cur = stateOf(upd.instanceId).jobs.getValue(upd.id)
            require(cur.rev == upd.expectedRev) { "job CAS 失配：${upd.id}" }
            stateOf(upd.instanceId).jobs[upd.id] = upd.copy(rev = cur.rev + 1, expectedRev = cur.rev)
        }
        // MIGRATE 换钉：实例 ir 原位更新（ExposedExecutionStore.updateInstanceIr 同语义——目标
        // def_key/process_version 列随 F7 挂账不在本面；根执行行缺位 = 冲突通道同真仓防御）
        change.migratedIr?.let { ir ->
            val businessKey =
                change.updateExecutions.firstOrNull { it.businessKey != null }?.businessKey
                    ?: change.insertExecutions.firstOrNull { it.businessKey != null }?.businessKey
                    ?: throw OptimisticConflictException("MIGRATE 换钉缺根执行行（防御）")
            stateOf(businessKey).ir = ir
        }
    }

    fun seed(state: State) {
        states[
            state.executions.values
                .first { it.isRoot }
                .businessKey!!,
        ] = state
    }

    fun instance(businessKey: String): State = states.getValue(businessKey)

    fun root(businessKey: String): ExecutionRow = instance(businessKey).executions.values.first { it.isRoot }

    fun tasksOf(businessKey: String): List<TaskRow> = instance(businessKey).tasks.values.toList()

    fun singleTask(businessKey: String): TaskRow = tasksOf(businessKey).single()

    fun jobsOf(businessKey: String): List<JobRow> = instance(businessKey).jobs.values.toList()

    fun instsOf(businessKey: String): List<ActivityInstRow> = instance(businessKey).activityInsts.values.toList()

    /** 调度器认领（READY → LOCKED） */
    fun lockJob(businessKey: String): JobRow {
        val job = jobsOf(businessKey).first { it.state == JobState.READY }
        job.state = JobState.LOCKED
        return job
    }

    override fun taskBusinessKey(taskId: Long): String? = states.entries.firstOrNull { it.value.tasks.containsKey(taskId) }?.key

    override fun jobBusinessKey(jobId: Long): String? = states.entries.firstOrNull { it.value.jobs.containsKey(jobId) }?.key

    override fun activityInstBusinessKey(instId: Long): String? =
        states.entries.firstOrNull { it.value.activityInsts.containsKey(instId) }?.key
}

/** 事件收集替身 */
class RecordingPublisher : EventPublisherPort {
    val events = mutableListOf<KEvent>()

    override fun publish(event: KEvent) {
        events.add(event)
    }

    fun types(): List<String> = events.map { it.eventType }
}

/** 幂等替身（begin 结果可编程；complete/abandon 记录——intake.api 三结果型契约） */
class FakeIdempotency : IdempotencyPort {
    var nextOutcome: (String) -> IdempotencyBegin = { IdempotencyBegin.FirstTime("fake-record-${it.hashCode()}") }
    val completed = mutableListOf<Pair<String, String>>()
    val abandoned = mutableListOf<String>()

    /** begin 收到的 request_hash——摘要形态不变量（sha256 hex 恰 64，kx_idempotency_record VARCHAR(64) 列宽锚） */
    val receivedRequestHashes = mutableListOf<String>()

    override fun begin(
        idemKey: String,
        actorId: String,
        scope: IdempotencyScope,
        requestHash: String,
    ): IdempotencyBegin {
        receivedRequestHashes += requestHash
        return nextOutcome(idemKey)
    }

    override fun complete(
        recordId: String,
        responseSnapshot: String,
        httpStatus: Int,
    ) {
        completed.add(recordId to responseSnapshot)
    }

    override fun abandon(recordId: String) {
        abandoned.add(recordId)
    }
}

/** 定义装载替身 */
class FakeDefinitions(
    private val defKey: String = "proc",
    private val ir: ProcessIr,
    var suspended: Boolean = false,
    var version: Int = 1,
) : DefinitionSnapshotPort {
    override fun latestPublished(key: String): PublishedDefinition? =
        if (key == defKey) PublishedDefinition(version, ir, suspended) else null
}

/** 候选集替身：按节点键给候选（缺省单候选 alice） */
class FakeAssignment(
    private val byNode: Map<String, List<String>> = emptyMap(),
    private val default: List<String> = listOf("alice"),
) : AssignmentPort {
    override fun resolve(query: AssignmentQuery): List<String> = byNode[query.node.key] ?: default
}

/** 命令运行面（dispatcher + 全 fake 端口组装） */
class Harness(
    val ir: ProcessIr,
    defKey: String = "proc",
    val store: FakeStore = FakeStore(),
    val config: KernelConfig = KernelConfig(),
    val publisher: RecordingPublisher = RecordingPublisher(),
    val idempotency: FakeIdempotency = FakeIdempotency(),
    assignment: AssignmentPort = FakeAssignment(),
    val taskHook: dev.yidafu.kortex.flow.core.kernel.ports.TaskFormHook? = null,
    evaluator: ConditionEvaluatorPort = TEST_EVALUATOR,
    serviceTaskExecutor: dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort = FakeServiceTaskExecutor(),
) {
    val definitions = FakeDefinitions(defKey, ir)

    val deps =
        KernelDeps(
            store = store,
            definitions = definitions,
            clock = FIXED_CLOCK,
            evaluator = evaluator,
            assignment = assignment,
            snapshotPort = TEST_SNAPSHOT_PORT,
            publisher = publisher,
            ids = TestRowIds(),
            idempotency = idempotency,
            tx =
                object : TransactionExecutor {
                    override fun <R> inTransaction(block: () -> R): R = block()
                },
            config = config,
            taskHook = taskHook,
            serviceTaskExecutor = serviceTaskExecutor,
        )

    val dispatcher = CommandDispatcher(deps)

    /** START 快捷入口 */
    fun start(
        businessKey: String = "BK-1",
        idemKey: String? = null,
    ) = dispatcher.dispatch(
        dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
            .Start(businessKey, "proc", ACTOR, idemKey),
    )

    companion object {
        const val ACTOR = "alice"
    }
}

/** 手工种子：给 fake store 灌入指定行集（直连 handler / 边界态测试用） */
fun seedInstance(
    store: FakeStore,
    ir: ProcessIr,
    defKey: String = "proc",
    version: Int = 1,
    executions: List<ExecutionRow>,
    insts: List<ActivityInstRow> = emptyList(),
    tasks: List<TaskRow> = emptyList(),
    jobs: List<JobRow> = emptyList(),
    startedBy: String? = Harness.ACTOR,
) {
    val state =
        FakeStore.State(ir = ir, defKey = defKey, version = version)
    executions.forEach { state.executions[it.id] = it.copy(startedBy = if (it.isRoot) startedBy else it.startedBy) }
    insts.forEach { state.activityInsts[it.id] = it }
    tasks.forEach { state.tasks[it.id] = it }
    jobs.forEach { state.jobs[it.id] = it }
    store.seed(state)
}

/** 手工行构造（id 显式——种子行用 1000+ 段避开 TestRowIds 计数器） */
fun seedExecution(
    id: Long,
    businessKey: String,
    activityId: String?,
    scope: ScopeType = ScopeType.PROCESS,
    state: ExecutionState = ExecutionState.RUNNING,
    parentExecutionId: Long? = null,
    isActive: Boolean = true,
    startedBy: String? = Harness.ACTOR,
): ExecutionRow =
    ExecutionRow(
        id = id,
        instanceId = businessKey,
        parentExecutionId = parentExecutionId,
        businessKey = if (parentExecutionId == null) businessKey else null,
        activityId = activityId,
        scope = scope,
        state = state,
        isActive = isActive,
        startedAt = TEST_NOW,
        startedBy = startedBy,
    )

fun seedInst(
    id: Long,
    businessKey: String,
    executionId: Long,
    activityId: String,
    state: ActivityInstState = ActivityInstState.ACTIVE,
    parentInstId: Long? = null,
    miRole: MiRole? = null,
    miIndex: Int? = null,
    forkBase: Int? = null,
): ActivityInstRow =
    ActivityInstRow(
        id = id,
        instanceId = businessKey,
        executionId = executionId,
        activityId = activityId,
        parentInstId = parentInstId,
        miRole = miRole,
        miIndex = miIndex,
        state = state,
        forkBase = forkBase,
        enteredAt = TEST_NOW,
    )

fun seedTask(
    id: Long,
    businessKey: String,
    activityInstId: Long,
    nodeKey: String,
    assignee: String? = null,
    candidates: List<String> = listOf("alice"),
    state: TaskState = TaskState.CREATED,
    miInstId: Long? = null,
    idempotencyKey: String? = null,
): TaskRow =
    TaskRow(
        id = id,
        instanceId = businessKey,
        activityInstId = activityInstId,
        businessKey = businessKey,
        nodeKey = nodeKey,
        nodeName = nodeKey,
        assignee = assignee,
        candidateUsers = candidates,
        state = state,
        miInstId = miInstId,
        idempotencyKey = idempotencyKey,
    )

fun seedTimerJob(
    id: Long,
    businessKey: String,
    nodeKey: String,
    hostKey: String,
    taskId: Long? = null,
    cancelActivity: Boolean = true,
    state: JobState = JobState.READY,
): JobRow =
    JobRow(
        id = id,
        instanceId = businessKey,
        type = JobType.TIMER,
        nodeKey = nodeKey,
        attachedToKey = hostKey,
        taskId = taskId,
        dueAt = TEST_NOW,
        cancelActivity = cancelActivity,
        state = state,
    )

fun seedTimeoutJob(
    id: Long,
    businessKey: String,
    nodeKey: String,
    hostKey: String,
    taskId: Long?,
    action: String,
    state: JobState = JobState.READY,
): JobRow =
    JobRow(
        id = id,
        instanceId = businessKey,
        type = JobType.TIMEOUT_ACTION,
        nodeKey = nodeKey,
        attachedToKey = hostKey,
        taskId = taskId,
        dueAt = TEST_NOW,
        payload = TimeoutJobPayload(action, taskId, nodeKey),
        state = state,
    )

/** MI 会签 ApprovalIr 快捷构造 */
fun approvalAll() =
    dev.yidafu.kortex.flow.core.definition.ir
        .ApprovalIr(dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr.ALL)

fun approvalAny() =
    dev.yidafu.kortex.flow.core.definition.ir
        .ApprovalIr(dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr.ANY)

fun approvalM(m: Int) =
    dev.yidafu.kortex.flow.core.definition.ir
        .ApprovalIr(dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr.M_OF_N, m = m)

/** json 载体快捷 */
fun jsonObject(vararg pairs: Pair<String, String>): JsonObject = buildJsonObject { pairs.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }
