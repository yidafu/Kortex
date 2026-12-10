package dev.yidafu.kortex.flow.core.kernel.engine

import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.TimeoutJobPayload
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.ports.RowIdSequence
import kotlinx.datetime.Instant

/**
 * 执行树内存聚合（ExecutionAggregate）：execution/activity_inst/task/job 行对象树 +
 * 脏行追踪 + 规范序 flush。全部组件无状态——每命令新建聚合（线程安全可并发复用的前提）。
 *
 * 变更纪律：行字段就地变更后**必须**经 [markDirty] 登记（或走聚合变更助手——内部已登记）；
 * flush 按规范写序落库，CAS 失配 / 唯一约束冲突抛 [OptimisticConflictException]。
 */
class ExecutionAggregate(
    snapshot: InstanceSnapshot?,
    private val ids: RowIdSequence,
) {
    val executions = LinkedHashMap<Long, ExecutionRow>()
    val activityInsts = LinkedHashMap<Long, ActivityInstRow>()
    val tasks = LinkedHashMap<Long, TaskRow>()
    val jobs = LinkedHashMap<Long, JobRow>()

    val transitionLogs = mutableListOf<TransitionLogRow>()
    val hiActivities = mutableListOf<HiActivityRow>()
    val hiTasks = mutableListOf<HiTaskRow>()
    val hiJobs = mutableListOf<HiJobRow>()

    val isNewInstance: Boolean = snapshot == null

    /** 实例钉版联合发布快照 id（装载快照承继 ∥ START 绑定写入；存量实例 null 兼容）*/
    val releaseId: String?
        get() = instanceBinding?.releaseId ?: loadedReleaseId

    private val loadedReleaseId: String? = snapshot?.releaseId

    /**
     * 历史三表已持久化前缀长度 = 装载快照的历史行数（装载即已持久化）。随变更集交 store 截尾，
     * store 不反推实例锚——见 [HiWatermark]。新实例零水位。
     */
    val loadedHiWatermark: HiWatermark =
        HiWatermark(
            activities = snapshot?.hiActivities?.size ?: 0,
            tasks = snapshot?.hiTasks?.size ?: 0,
            jobs = snapshot?.hiJobs?.size ?: 0,
        )

    /** MIGRATE 命令换钉的目标版 IR（flush 随变更集落库——store 更新实例版本绑定） */
    var migratedIr: ProcessIr? = null

    /** START 命令的新实例绑定（handler 就位后置入，flush 随变更集落库） */
    var instanceBinding: InstanceBinding? = null

    // 脏/新行以 List 追加（行对象可变——禁用哈希集合，flush 时按 id 线性去重）
    private val newExecutions = mutableListOf<ExecutionRow>()
    private val newActivityInsts = mutableListOf<ActivityInstRow>()
    private val newTasks = mutableListOf<TaskRow>()
    private val newJobs = mutableListOf<JobRow>()
    private val dirtyExecutions = mutableListOf<ExecutionRow>()
    private val dirtyActivityInsts = mutableListOf<ActivityInstRow>()
    private val dirtyTasks = mutableListOf<TaskRow>()
    private val dirtyJobs = mutableListOf<JobRow>()

    init {
        snapshot?.let { snap ->
            snap.executions.forEach { executions[it.id] = it }
            snap.activityInsts.forEach { activityInsts[it.id] = it }
            snap.tasks.forEach { tasks[it.id] = it }
            snap.jobs.forEach { jobs[it.id] = it }
            // 历史随载（append-only 本身即重载态——passedNodeKeys / 审计面单源，FL5）
            hiActivities.addAll(snap.hiActivities)
            hiTasks.addAll(snap.hiTasks)
            hiJobs.addAll(snap.hiJobs)
        }
    }

    // ---- 行创建 ----

    /** 根执行创建（流程实例标识 = business_key，一单据一实例终身制）*/
    fun newRootExecution(
        businessKey: String,
        startedBy: String?,
        activityId: String?,
        now: Instant,
    ): ExecutionRow {
        val row =
            ExecutionRow(
                id = ids.next(),
                instanceId = businessKey,
                parentExecutionId = null,
                businessKey = businessKey,
                activityId = activityId,
                scope = ScopeType.PROCESS,
                state = ExecutionState.RUNNING,
                isActive = true,
                startedAt = now,
                startedBy = startedBy,
            )
        executions[row.id] = row
        newExecutions.add(row)
        return row
    }

    /** 子执行创建（fork 分支 / 边界非中断派生 / 子流程作用域执行——parent 链承载 I7 巡检） */
    fun newChildExecution(
        parent: ExecutionRow,
        scope: ScopeType,
        activityId: String?,
        now: Instant,
    ): ExecutionRow {
        val row =
            ExecutionRow(
                id = ids.next(),
                instanceId = parent.instanceId,
                parentExecutionId = parent.id,
                businessKey = null,
                activityId = activityId,
                scope = scope,
                state = ExecutionState.RUNNING,
                isActive = true,
                startedAt = now,
                startedBy = parent.startedBy,
            )
        executions[row.id] = row
        newExecutions.add(row)
        return row
    }

    /** 活动实例创建（join 记账 fork_base / MI 角色计数由调用方随创随设——新行免 CAS） */
    fun newActivityInst(
        execution: ExecutionRow,
        activityId: String,
        now: Instant,
    ): ActivityInstRow {
        val row =
            ActivityInstRow(
                id = ids.next(),
                instanceId = execution.instanceId,
                executionId = execution.id,
                activityId = activityId,
                enteredAt = now,
            )
        activityInsts[row.id] = row
        newActivityInsts.add(row)
        return row
    }

    /** 任务创建（businessKey = 实例标识单源；nodeKey = 挂接活动实例的活动键） */
    fun newTask(
        activityInst: ActivityInstRow,
        nodeName: String?,
        candidates: List<String>,
        miInstId: Long? = null,
    ): TaskRow {
        val row =
            TaskRow(
                id = ids.next(),
                instanceId = activityInst.instanceId,
                activityInstId = activityInst.id,
                businessKey = activityInst.instanceId,
                nodeKey = activityInst.activityId,
                nodeName = nodeName,
                candidateUsers = candidates,
                miInstId = miInstId,
                idempotencyKey = null,
            )
        tasks[row.id] = row
        newTasks.add(row)
        return row
    }

    /** 边界定时作业（宿主活动完结随宿主失活）*/
    fun newBoundaryJob(
        boundaryKey: String,
        hostKey: String,
        dueAt: Instant,
        taskId: Long?,
        cancelActivity: Boolean,
    ): JobRow =
        trackJob(
            JobRow(
                id = ids.next(),
                instanceId = root().instanceId,
                type = JobType.TIMER,
                nodeKey = boundaryKey,
                attachedToKey = hostKey,
                taskId = taskId,
                dueAt = dueAt,
                cancelActivity = cancelActivity,
            ),
        )

    /** 中间定时捕获作业 */
    fun newIntermediateJob(
        nodeKey: String,
        dueAt: Instant,
    ): JobRow =
        trackJob(
            JobRow(
                id = ids.next(),
                instanceId = root().instanceId,
                type = JobType.TIMER,
                nodeKey = nodeKey,
                attachedToKey = nodeKey,
                dueAt = dueAt,
            ),
        )

    /** M4③ 超时动作作业（payload 携 action——TIMEOUT_ACTION 命令读集） */
    fun newTimeoutActionJob(
        nodeKey: String,
        hostKey: String,
        dueAt: Instant,
        taskId: Long?,
        payload: TimeoutJobPayload,
    ): JobRow =
        trackJob(
            JobRow(
                id = ids.next(),
                instanceId = root().instanceId,
                type = JobType.TIMEOUT_ACTION,
                nodeKey = nodeKey,
                attachedToKey = hostKey,
                taskId = taskId,
                dueAt = dueAt,
                payload = payload,
            ),
        )

    private fun trackJob(row: JobRow): JobRow {
        jobs[row.id] = row
        newJobs.add(row)
        return row
    }

    // ---- 脏行登记与 flush（规范写序）----

    fun markDirty(row: ExecutionRow) {
        dirtyExecutions.add(row)
    }

    fun markDirty(row: ActivityInstRow) {
        dirtyActivityInsts.add(row)
    }

    fun markDirty(row: TaskRow) {
        dirtyTasks.add(row)
    }

    fun markDirty(row: JobRow) {
        dirtyJobs.add(row)
    }

    fun flush(store: ExecutionStore) {
        // 新建行只进 insert 侧（脏登记与新建登记可并存——flush 以 insert 优先）；按 id 线性去重
        val insertedExecs = newExecutions.distinctBy { it.id }
        val updatedExecs = dirtyExecutions.distinctBy { it.id }.filter { row -> newExecutions.none { it.id == row.id } }
        val insertedInsts = newActivityInsts.distinctBy { it.id }
        val updatedInsts = dirtyActivityInsts.distinctBy { it.id }.filter { row -> newActivityInsts.none { it.id == row.id } }
        val insertedTasks = newTasks.distinctBy { it.id }
        val newTaskIds = insertedTasks.map { it.id }.toSet()
        val updatedTasks = dirtyTasks.distinctBy { it.id }.filter { it.id !in newTaskIds }
        val insertedJobs = newJobs.distinctBy { it.id }
        val newJobIds = insertedJobs.map { it.id }.toSet()
        val updatedJobs = dirtyJobs.distinctBy { it.id }.filter { it.id !in newJobIds }
        val change =
            AggregateChangeSet(
                insertActivityInsts = insertedInsts,
                updateActivityInsts = updatedInsts,
                insertExecutions = insertedExecs,
                updateExecutions = updatedExecs,
                insertTasks = insertedTasks,
                updateTasks = updatedTasks,
                insertJobs = insertedJobs,
                updateJobs = updatedJobs,
                transitionLogs = transitionLogs.toList(),
                hiActivities = hiActivities.toList(),
                hiTasks = hiTasks.toList(),
                hiJobs = hiJobs.toList(),
                hiWatermark = loadedHiWatermark,
                newInstanceBinding = if (isNewInstance) instanceBinding else null,
                migratedIr = migratedIr,
            )
        if (!change.isEmpty) {
            store.apply(change.ordered())
            syncRevs(insertedExecs, RevDelta(updatedInsts, updatedExecs, updatedTasks, updatedJobs))
            insertedInsts.forEach { it.rev = 1L }
            insertedTasks.forEach { it.rev = 1L }
            insertedJobs.forEach { it.rev = 1L }
        }
    }

    /** 落库成功后镜像 CAS 新版本（新建行落库即 rev=1；更新行累加——行引用直改，零查表） */
    private fun syncRevs(
        insertedExecs: List<ExecutionRow>,
        revDelta: RevDelta,
    ) {
        insertedExecs.forEach { it.rev = 1L }
        revDelta.updatedExecs.forEach { it.rev += 1L }
        revDelta.updatedInsts.forEach { it.rev += 1L }
        revDelta.updatedTasks.forEach { it.rev += 1L }
        revDelta.updatedJobs.forEach { it.rev += 1L }
        newExecutions.clear()
        newActivityInsts.clear()
        newTasks.clear()
        newJobs.clear()
        dirtyExecutions.clear()
        dirtyActivityInsts.clear()
        dirtyTasks.clear()
        dirtyJobs.clear()
    }

    // ---- 查询面 ----

    fun rootOrNull(): ExecutionRow? = executions.values.firstOrNull { it.isRoot }

    fun root(): ExecutionRow = requireNotNull(rootOrNull()) { "实例必须存在根执行（I7）" }

    fun businessKey(): String = requireNotNull(root().businessKey) { "根执行必须持有 business_key" }

    fun execution(id: Long): ExecutionRow? = executions[id]

    fun activityInst(id: Long): ActivityInstRow? = activityInsts[id]

    fun task(id: Long): TaskRow? = tasks[id]

    fun job(id: Long): JobRow? = jobs[id]

    /** 停靠在某节点上的非终态执行（join 等待 / 任务等待） */
    fun runningExecutionsAt(nodeKey: String): List<ExecutionRow> = executions.values.filter { !it.isTerminal && it.activityId == nodeKey }

    /** shortcut: 结构化合流中，fork 原执行和它的直接子分支全部抵达同一 join；非结构化拓扑需独立激活标识。 */
    internal fun joinAnchor(
        arrived: List<ExecutionRow>,
        expected: Int,
    ): ExecutionRow? {
        if (arrived.size != expected) return null
        return arrived.firstOrNull { anchor -> arrived.all { it.id == anchor.id || it.parentExecutionId == anchor.id } }
    }

    /** 活动实例按节点键（含 join 记账行 / MI 父子行） */
    fun instsOfNode(nodeKey: String): List<ActivityInstRow> = activityInsts.values.filter { it.activityId == nodeKey }

    /** join 活跃记账行（uk_flow_join_active 语义：同 (instance, activity) 至多一行 ACTIVE 记账） */
    fun activeJoinRecord(nodeKey: String): ActivityInstRow? =
        activityInsts.values.firstOrNull {
            it.forkBase != null && it.state == ActivityInstState.ACTIVE && it.activityId == nodeKey
        }

    fun tasksOfInst(activityInstId: Long): List<TaskRow> = tasks.values.filter { it.activityInstId == activityInstId }

    fun activeTasksOfNode(nodeKey: String): List<TaskRow> = tasks.values.filter { it.nodeKey == nodeKey && !it.state.isFinal }

    /** 挂接在某活动上的活跃作业（边界定时 / 超时动作） */
    fun activeJobsAttachedTo(hostKey: String): List<JobRow> =
        jobs.values.filter { it.attachedToKey == hostKey && it.state != JobState.DONE && it.state != JobState.DEAD }

    /** 已经过节点集（打回合法性 ∩ 白名单——：历史完成 + 在途活动）*/
    fun passedNodeKeys(): Set<String> {
        val keys = mutableSetOf<String>()
        hiActivities.forEach { keys.add(it.activityId) }
        activityInsts.values.forEach { keys.add(it.activityId) }
        return keys
    }

    /** 执行子树（含自身——作用域取消 / 巡检按树断言） */
    fun executionsInSubtree(executionId: Long): List<ExecutionRow> {
        val byParent = executions.values.groupBy { it.parentExecutionId }
        val result = mutableListOf<ExecutionRow>()

        fun collect(id: Long) {
            executions[id]?.let { result.add(it) }
            byParent[id]?.forEach { collect(it.id) }
        }
        collect(executionId)
        return result
    }

    /** 作用域内活跃行全集（CancelSet：活动 / 任务 / MI 子行 / 嵌套子流程 / 挂接作业） */
    fun activeInScope(scopeExecutionId: Long): CancelSet {
        val subtree = executionsInSubtree(scopeExecutionId).filter { !it.isTerminal }
        val subtreeIds = subtree.map { it.id }.toSet()
        val insts = activityInsts.values.filter { it.executionId in subtreeIds && !it.state.isFinal }
        val instIds = insts.map { it.id }.toSet()
        val cancelledTasks = tasks.values.filter { it.activityInstId in instIds && !it.state.isFinal }
        val scopeJobs =
            jobs.values.filter {
                it.state != JobState.DONE &&
                    it.state != JobState.DEAD &&
                    insts.any { inst -> inst.activityId == it.attachedToKey }
            }
        return CancelSet(executions = subtree, activityInsts = insts, tasks = cancelledTasks, jobs = scopeJobs)
    }

    // ---- 变更助手（登记脏行；取消分码 / 终值 / 历史三表由调用面补）----

    /** 执行行终值（COMPLETED / TERMINATED） */
    fun endExecution(
        execution: ExecutionRow,
        state: ExecutionState,
        now: Instant,
    ) {
        execution.state = state
        execution.endedAt = now
        execution.isActive = false
        execution.activityId = null
        markDirty(execution)
    }

    /** 活动实例取消（分码由调用方给；连带任务取消同事务——打回写集；历史同步写 FL5）*/
    fun cancelActivityInst(
        inst: ActivityInstRow,
        taskCancelState: TaskState,
        now: Instant,
    ): List<TaskRow> {
        inst.state = cancelStateOf(taskCancelState)
        inst.completedAt = now
        markDirty(inst)
        hiActivities.add(HiActivityRow(inst.instanceId, inst.activityId, inst.executionId, inst.enteredAt, now, inst.state))
        val cancelled = tasksOfInst(inst.id).filter { !it.state.isFinal }
        cancelled.forEach {
            it.state = taskCancelState
            markDirty(it)
            hiTasks.add(HiTaskRow(it.instanceId, it.nodeKey, it.id, it.assignee, it.vote, it.comment, now))
        }
        return cancelled
    }

    /** 活动完成（COMPLETED；join 记账行放行同走此面；历史同步写 FL5） */
    fun completeActivityInst(
        inst: ActivityInstRow,
        now: Instant,
    ) {
        inst.state = ActivityInstState.COMPLETED
        inst.completedAt = now
        markDirty(inst)
        hiActivities.add(HiActivityRow(inst.instanceId, inst.activityId, inst.executionId, inst.enteredAt, now, inst.state))
    }

    /** 任务完成（vote / comment / 完成时刻 + 任务历史；完成命令与 AUTO_APPROVE 系统通道共用） */
    fun completeTask(
        task: TaskRow,
        vote: Vote,
        comment: String?,
        now: Instant,
    ) {
        task.state = TaskState.COMPLETED
        task.vote = vote
        task.comment = comment
        task.completeAt = now
        markDirty(task)
        hiTasks.add(HiTaskRow(task.instanceId, task.nodeKey, task.id, task.assignee, vote, comment, now))
    }

    /** 作业完成（单次语义——job DONE 即防重，调度器命令）*/
    fun doneJob(
        job: JobRow,
        outcome: String,
        now: Instant,
    ) {
        job.state = JobState.DONE
        markDirty(job)
        hiJobs.add(HiJobRow(job.instanceId, job.id, job.nodeKey, outcome, now))
    }

    private fun cancelStateOf(taskCancel: TaskState): ActivityInstState = ActivityInstState.entries.first { it.name == taskCancel.name }

    /** 更新行族（rev 累加载体——新建行单独 rev=1） */
    private data class RevDelta(
        val updatedInsts: List<ActivityInstRow>,
        val updatedExecs: List<ExecutionRow>,
        val updatedTasks: List<TaskRow>,
        val updatedJobs: List<JobRow>,
    )
}
