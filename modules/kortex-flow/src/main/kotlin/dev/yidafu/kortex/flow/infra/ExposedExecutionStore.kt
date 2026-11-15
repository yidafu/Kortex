package dev.yidafu.kortex.flow.infra

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.JobState
import dev.yidafu.kortex.flow.core.kernel.JobType
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.TimeoutJobPayload
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.engine.ActivityInstRow
import dev.yidafu.kortex.flow.core.kernel.engine.AggregateChangeSet
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.core.kernel.engine.HiActivityRow
import dev.yidafu.kortex.flow.core.kernel.engine.HiJobRow
import dev.yidafu.kortex.flow.core.kernel.engine.HiTaskRow
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceBinding
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceSnapshot
import dev.yidafu.kortex.flow.core.kernel.engine.JobRow
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.flow.core.kernel.engine.OptimisticConflictException
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeType
import dev.yidafu.kortex.flow.core.kernel.engine.TaskRow
import dev.yidafu.kortex.flow.core.kernel.engine.TransitionLogRow
import dev.yidafu.kortex.flow.domain.table.FlowActivityInstTable
import dev.yidafu.kortex.flow.domain.table.FlowExecutionTable
import dev.yidafu.kortex.flow.domain.table.FlowHiActivityTable
import dev.yidafu.kortex.flow.domain.table.FlowHiJobTable
import dev.yidafu.kortex.flow.domain.table.FlowHiTaskTable
import dev.yidafu.kortex.flow.domain.table.FlowJobTable
import dev.yidafu.kortex.flow.domain.table.FlowTaskTable
import dev.yidafu.kortex.flow.domain.table.FlowTransitionLogTable
import java.sql.SQLException
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/*
 * ExecutionStore Exposed 实现（§2.5.6 持久化落位——F2 批）：
 * - 重载 = 平面 SELECT 无 FOR UPDATE（乐观锁语义 FL3）；行快照 expectedRev = 落库 rev；
 * - 规范写序 = §2.5.6 固定表序 kx_flow_activity_inst → execution → task → job（表内 id 升序——
 *   变更集 ordered() 已排）；CAS 失配 / 唯一约束冲突（join 记账并发首达双插 23505 /
 *   business_key 重复 START）同通道抛 [OptimisticConflictException] 进有界重试；
 * - 历史（hi 三表）随载随写：聚合 flush 每次携全量历史行（已持久化前缀 + 新增尾段）——本实现以
 *   载入时行数（ThreadLocal 快照；loadInstance → apply 同命令事务内成对消费）截尾增量 INSERT；
 * - 根执行行 = 实例头：def_key / process_version / ir_json 三列承载实例钉版 IR（规则 3 在途钉快照；
 *   START 由 InstanceBinding 随根执行行 INSERT 落库；MIGRATE 换钉仅更新 ir_json——def_key 保持，
 *   目标版本列回填随 F7 迁移批挂账）；release_id 第四列 = 联合发布快照钉版（R15-6 §9.2，MIGRATE 不动
 *   ——快照隔离语义，受控迁移 §9.4 另行）；
 * - done_at / created_at：调度器直写面（FL4 认领/完成置时戳）；内核侧 job DONE 经 hi_job.outcome
 *   记账 executed_at 为权威审计时点，本实现不造值。
 */
class ExposedExecutionStore : ExecutionStore {
    // ---- 重载 ----

    override fun loadInstance(businessKey: String): InstanceSnapshot? {
        loadedHiCounts.remove() // 残留计数防御（load-only 不 apply 的调用面——截尾计数恒成对消费）
        val executions =
            FlowExecutionTable
                .selectAll()
                .where { FlowExecutionTable.instanceId eq businessKey }
                .orderBy(FlowExecutionTable.id)
                .map(::toExecutionRow)
        val root = executions.firstOrNull { it.isRoot } ?: return null
        val ir = root.irJson ?: throw OptimisticConflictException("实例头 ir_json 缺失（防御）：$businessKey")
        val rootDef =
            FlowExecutionTable
                .selectAll()
                .where { FlowExecutionTable.id eq root.id }
                .firstOrNull()
        loadedHiCounts.set(
            LoadedHiCounts(
                businessKey,
                countHi(FlowHiActivityTable, FlowHiActivityTable.instanceId, businessKey),
                countHi(FlowHiTaskTable, FlowHiTaskTable.instanceId, businessKey),
                countHi(FlowHiJobTable, FlowHiJobTable.instanceId, businessKey),
            ),
        )
        return InstanceSnapshot(
            ir = ir,
            defKey = rootDef?.get(FlowExecutionTable.defKey).orEmpty(),
            version = rootDef?.get(FlowExecutionTable.processVersion) ?: 0,
            releaseId = rootDef?.get(FlowExecutionTable.releaseId),
            executions = executions,
            activityInsts =
                FlowActivityInstTable
                    .selectAll()
                    .where { FlowActivityInstTable.instanceId eq businessKey }
                    .orderBy(FlowActivityInstTable.id)
                    .map(::toActivityInstRow),
            tasks =
                FlowTaskTable
                    .selectAll()
                    .where { FlowTaskTable.instanceId eq businessKey }
                    .orderBy(FlowTaskTable.id)
                    .map(::toTaskRow),
            jobs =
                FlowJobTable
                    .selectAll()
                    .where { FlowJobTable.instanceId eq businessKey }
                    .orderBy(FlowJobTable.id)
                    .map(::toJobRow),
            hiActivities = loadHiActivities(businessKey),
            hiTasks = loadHiTasks(businessKey),
            hiJobs = loadHiJobs(businessKey),
        )
    }

    // ---- 落库（规范写序）----

    override fun apply(change: AggregateChangeSet) {
        val captured = loadedHiCounts.get()
        loadedHiCounts.remove()
        // 截尾计数成对校验：计数必须属同一实例（load → apply 同命令事务内成对；
        // 不匹配 = 未按纪律装载——全量 INSERT 侧写，历史行重复由调用方纪律保证）
        val counts =
            captured
                ?.takeIf { it.businessKey == changeBusinessKey(change) }
                ?: LoadedHiCounts("", 0, 0, 0)

        // ① activity_inst（串行化点行——join 记账 / MI 计数——恒最先）
        change.insertActivityInsts.forEach { guardUnique("activity_inst") { insertActivityInst(it) } }
        change.updateActivityInsts.forEach(::casUpdateActivityInst)
        // ② execution（根执行行随 InstanceBinding 携实例头三列）
        change.insertExecutions.forEach { guardUnique("execution") { insertExecution(it, change.newInstanceBinding) } }
        change.updateExecutions.forEach(::casUpdateExecution)
        // ③ task
        change.insertTasks.forEach { guardUnique("task") { insertTask(it) } }
        change.updateTasks.forEach(::casUpdateTask)
        // ④ job
        change.insertJobs.forEach { guardUnique("job") { insertJob(it) } }
        change.updateJobs.forEach(::casUpdateJob)
        // ⑤ 历史 / 日志（INSERT-only，无行锁序无关）
        change.transitionLogs.forEach(::insertTransitionLog)
        change.hiActivities.drop(counts.activities).forEach(::insertHiActivity)
        change.hiTasks.drop(counts.tasks).forEach(::insertHiTask)
        change.hiJobs.drop(counts.jobs).forEach(::insertHiJob)
        // ⑥ MIGRATE 换钉（ir_json 原位更新——目标 def_key/process_version 列随 F7 挂账）
        change.migratedIr?.let { ir -> updateInstanceIr(change, ir) }
    }

    /**
     * 唯一约束冲突 → 冲突重试通道（§2.5.6 重载纪律：join 记账并发首达双插 23505 / business_key
     * 重复 START 与 CAS 失配同通道抛 [OptimisticConflictException]——重载后前置校验自然消化）。
     */
    private inline fun guardUnique(
        table: String,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (ex: Exception) {
            val root = generateSequence(ex as Throwable?) { it.cause }.filterIsInstance<SQLException>().firstOrNull()
            if (root?.sqlState != SQLSTATE_UNIQUE_VIOLATION) throw ex
            throw OptimisticConflictException("唯一约束冲突（$table）——重载重试收敛：${ex.message}", ex)
        }
    }

    private fun updateInstanceIr(
        change: AggregateChangeSet,
        ir: ProcessIr,
    ) {
        val businessKey =
            change.updateExecutions.firstOrNull { it.businessKey != null }?.businessKey
                ?: change.insertExecutions.firstOrNull { it.businessKey != null }?.businessKey
                ?: throw OptimisticConflictException("MIGRATE 换钉缺根执行行（防御）")
        FlowExecutionTable.update({ FlowExecutionTable.businessKey eq businessKey }) {
            it[FlowExecutionTable.irJson] = KJson.default.encodeToJsonElement(ProcessIr.serializer(), ir)
        }
    }

    // ---- 反查 ----

    override fun taskBusinessKey(taskId: Long): String? =
        FlowTaskTable
            .selectAll()
            .where { FlowTaskTable.id eq taskId }
            .firstOrNull()
            ?.get(FlowTaskTable.businessKey)

    override fun jobBusinessKey(jobId: Long): String? =
        FlowJobTable
            .selectAll()
            .where { FlowJobTable.id eq jobId }
            .firstOrNull()
            ?.get(FlowJobTable.businessKey)

    override fun activityInstBusinessKey(activityInstId: Long): String? =
        FlowActivityInstTable
            .selectAll()
            .where { FlowActivityInstTable.id eq activityInstId }
            .firstOrNull()
            ?.get(FlowActivityInstTable.instanceId)

    // ---- 行映射（唯一持久化接触点 = 行伴生同位面）----

    private fun toExecutionRow(r: ResultRow): ExecutionRow =
        ExecutionRow(
            id = r[FlowExecutionTable.id],
            instanceId = r[FlowExecutionTable.instanceId],
            parentExecutionId = r[FlowExecutionTable.parentExecutionId],
            businessKey = r[FlowExecutionTable.businessKey],
            activityId = r[FlowExecutionTable.activityId],
            scope = ScopeType.valueOf(r[FlowExecutionTable.scope]),
            state = ExecutionState.valueOf(r[FlowExecutionTable.state]),
            isActive = r[FlowExecutionTable.isActive],
            startedAt = r[FlowExecutionTable.startedAt].toKotlinInstant(),
            endedAt = r[FlowExecutionTable.endedAt]?.toKotlinInstant(),
            rev = r[FlowExecutionTable.rev],
            startedBy = r[FlowExecutionTable.startedBy],
            irJson = r[FlowExecutionTable.irJson]?.let { decodeIr(it) },
        ).also { it.expectedRev = it.rev }

    private fun toActivityInstRow(r: ResultRow): ActivityInstRow =
        ActivityInstRow(
            id = r[FlowActivityInstTable.id],
            instanceId = r[FlowActivityInstTable.instanceId],
            executionId = r[FlowActivityInstTable.executionId],
            activityId = r[FlowActivityInstTable.activityId],
            parentInstId = r[FlowActivityInstTable.parentInstId],
            miRole = r[FlowActivityInstTable.miRole]?.let(MiRole::valueOf),
            miIndex = r[FlowActivityInstTable.miIndex],
            state = ActivityInstState.valueOf(r[FlowActivityInstTable.state]),
            forkBase = r[FlowActivityInstTable.forkBase],
            arrivedCount = r[FlowActivityInstTable.arrivedCount],
            miTotal = r[FlowActivityInstTable.miTotal],
            miActive = r[FlowActivityInstTable.miActive],
            miCompleted = r[FlowActivityInstTable.miCompleted],
            miReject = r[FlowActivityInstTable.miReject],
            enteredAt = r[FlowActivityInstTable.enteredAt].toKotlinInstant(),
            completedAt = r[FlowActivityInstTable.completedAt]?.toKotlinInstant(),
            rev = r[FlowActivityInstTable.rev],
        ).also { it.expectedRev = it.rev }

    private fun toTaskRow(r: ResultRow): TaskRow =
        TaskRow(
            id = r[FlowTaskTable.id],
            instanceId = r[FlowTaskTable.instanceId],
            activityInstId = r[FlowTaskTable.activityInstId],
            businessKey = r[FlowTaskTable.businessKey],
            nodeKey = r[FlowTaskTable.nodeKey],
            nodeName = r[FlowTaskTable.nodeName],
            assignee = r[FlowTaskTable.assignee],
            candidateUsers = r[FlowTaskTable.candidateUsers],
            candidateGroups = r[FlowTaskTable.candidateGroups],
            state = TaskState.valueOf(r[FlowTaskTable.state]),
            vote = r[FlowTaskTable.vote]?.let(Vote::valueOf),
            comment = r[FlowTaskTable.comment],
            miInstId = r[FlowTaskTable.miInstId],
            claimAt = r[FlowTaskTable.claimAt]?.toKotlinInstant(),
            completeAt = r[FlowTaskTable.completeAt]?.toKotlinInstant(),
            idempotencyKey = r[FlowTaskTable.idempotencyKey],
            seedJson = r[FlowTaskTable.seedJson],
            rev = r[FlowTaskTable.rev],
        ).also { it.expectedRev = it.rev }

    private fun toJobRow(r: ResultRow): JobRow =
        JobRow(
            id = r[FlowJobTable.id],
            instanceId = r[FlowJobTable.instanceId],
            type = JobType.valueOf(r[FlowJobTable.jobType]),
            nodeKey = r[FlowJobTable.nodeKey],
            attachedToKey = r[FlowJobTable.attachedToKey],
            taskId = r[FlowJobTable.taskId],
            dueAt = r[FlowJobTable.dueAt].toKotlinInstant(),
            cancelActivity = r[FlowJobTable.cancelActivity],
            payload = r[FlowJobTable.payload]?.let(::decodeTimeoutPayload),
            state = JobState.valueOf(r[FlowJobTable.state]),
            lockOwner = r[FlowJobTable.lockOwner],
            retryCount = r[FlowJobTable.retryCount],
            rev = r[FlowJobTable.rev],
        ).also { it.expectedRev = it.rev }

    private fun decodeIr(raw: JsonElement): ProcessIr = KJson.default.decodeFromJsonElement(ProcessIr.serializer(), raw)

    private fun decodeTimeoutPayload(raw: JsonElement): TimeoutJobPayload? =
        runCatching {
            val obj = raw as? JsonObject ?: return null
            TimeoutJobPayload(
                action = obj["action"]?.jsonPrimitive?.content ?: return null,
                taskId = (obj["taskId"] as? JsonPrimitive)?.content?.toLongOrNull(),
                nodeKey = (obj["nodeKey"] as? JsonPrimitive)?.content,
            )
        }.getOrNull()

    /** 超时动作作业载荷手写投影（TimeoutJobPayload 非 @Serializable——kx_flow_job.payload jsonb 形态） */
    private fun encodeTimeoutPayload(payload: TimeoutJobPayload): JsonElement =
        buildJsonObject {
            put("action", payload.action)
            payload.taskId?.let { put("taskId", it) }
            payload.nodeKey?.let { put("nodeKey", it) }
        }

    // ---- 测试面（kover 全臂收口——payload jsonb 编解码直调锚） ----

    internal fun encodePayloadForTest(payload: TimeoutJobPayload): JsonElement = encodeTimeoutPayload(payload)

    internal fun decodePayloadForTest(raw: JsonElement): TimeoutJobPayload? = decodeTimeoutPayload(raw)

    // ---- 写侧 ----

    private fun insertExecution(
        row: ExecutionRow,
        binding: InstanceBinding?,
    ) {
        val instanceHead = binding?.takeIf { row.businessKey != null }
        FlowExecutionTable.insert {
            it[FlowExecutionTable.id] = row.id
            it[instanceId] = row.instanceId
            it[parentExecutionId] = row.parentExecutionId
            it[businessKey] = row.businessKey
            it[activityId] = row.activityId
            it[scope] = row.scope.name
            it[state] = row.state.name
            it[isActive] = row.isActive
            it[startedAt] = row.startedAt.toOffsetDateTime()
            it[endedAt] = row.endedAt?.toOffsetDateTime()
            it[rev] = 1
            it[startedBy] = row.startedBy
            it[defKey] = instanceHead?.defKey
            it[processVersion] = instanceHead?.version
            it[releaseId] = instanceHead?.releaseId
            it[irJson] = instanceHead?.ir?.let { processIr -> KJson.default.encodeToJsonElement(ProcessIr.serializer(), processIr) }
        }
    }

    private fun casUpdateExecution(row: ExecutionRow) {
        val updated =
            FlowExecutionTable.update({ (FlowExecutionTable.id eq row.id) and (FlowExecutionTable.rev eq row.expectedRev) }) {
                it[activityId] = row.activityId
                it[scope] = row.scope.name
                it[state] = row.state.name
                it[isActive] = row.isActive
                it[endedAt] = row.endedAt?.toOffsetDateTime()
                it[rev] = row.expectedRev + 1
            }
        if (updated == 0) throw OptimisticConflictException("execution CAS 失配：${row.id}")
    }

    private fun insertActivityInst(row: ActivityInstRow) {
        FlowActivityInstTable.insert {
            it[FlowActivityInstTable.id] = row.id
            it[instanceId] = row.instanceId
            it[executionId] = row.executionId
            it[activityId] = row.activityId
            it[parentInstId] = row.parentInstId
            it[miRole] = row.miRole?.name
            it[miIndex] = row.miIndex
            it[state] = row.state.name
            it[forkBase] = row.forkBase
            it[arrivedCount] = row.arrivedCount
            it[miTotal] = row.miTotal
            it[miActive] = row.miActive
            it[miCompleted] = row.miCompleted
            it[miReject] = row.miReject
            it[enteredAt] = row.enteredAt.toOffsetDateTime()
            it[completedAt] = row.completedAt?.toOffsetDateTime()
            it[rev] = 1
        }
    }

    private fun casUpdateActivityInst(row: ActivityInstRow) {
        val updated =
            FlowActivityInstTable.update({ (FlowActivityInstTable.id eq row.id) and (FlowActivityInstTable.rev eq row.expectedRev) }) {
                it[executionId] = row.executionId
                it[state] = row.state.name
                it[arrivedCount] = row.arrivedCount
                it[miTotal] = row.miTotal
                it[miActive] = row.miActive
                it[miCompleted] = row.miCompleted
                it[miReject] = row.miReject
                it[completedAt] = row.completedAt?.toOffsetDateTime()
                it[rev] = row.expectedRev + 1
            }
        if (updated == 0) throw OptimisticConflictException("activity_inst CAS 失配：${row.id}")
    }

    private fun insertTask(row: TaskRow) {
        FlowTaskTable.insert {
            it[FlowTaskTable.id] = row.id
            it[instanceId] = row.instanceId
            it[activityInstId] = row.activityInstId
            it[businessKey] = row.businessKey
            it[nodeKey] = row.nodeKey
            it[nodeName] = row.nodeName
            it[assignee] = row.assignee
            it[candidateUsers] = row.candidateUsers
            it[candidateGroups] = row.candidateGroups
            it[state] = row.state.name
            it[vote] = row.vote?.name
            it[comment] = row.comment
            it[miInstId] = row.miInstId
            it[claimAt] = row.claimAt?.toOffsetDateTime()
            it[completeAt] = row.completeAt?.toOffsetDateTime()
            it[idempotencyKey] = row.idempotencyKey
            it[seedJson] = row.seedJson
            it[rev] = 1
        }
    }

    private fun casUpdateTask(row: TaskRow) {
        val updated =
            FlowTaskTable.update({ (FlowTaskTable.id eq row.id) and (FlowTaskTable.rev eq row.expectedRev) }) {
                it[assignee] = row.assignee
                it[candidateUsers] = row.candidateUsers
                it[candidateGroups] = row.candidateGroups
                it[state] = row.state.name
                it[vote] = row.vote?.name
                it[comment] = row.comment
                it[claimAt] = row.claimAt?.toOffsetDateTime()
                it[completeAt] = row.completeAt?.toOffsetDateTime()
                it[idempotencyKey] = row.idempotencyKey
                it[seedJson] = row.seedJson
                it[rev] = row.expectedRev + 1
            }
        if (updated == 0) throw OptimisticConflictException("task CAS 失配：${row.id}")
    }

    private fun insertJob(row: JobRow) {
        FlowJobTable.insert {
            it[FlowJobTable.id] = row.id
            it[jobType] = row.type.name
            it[instanceId] = row.instanceId
            it[businessKey] = row.instanceId
            it[nodeKey] = row.nodeKey
            it[attachedToKey] = row.attachedToKey
            it[taskId] = row.taskId
            it[dueAt] = row.dueAt.toOffsetDateTime()
            it[cancelActivity] = row.cancelActivity
            it[payload] = row.payload?.let(::encodeTimeoutPayload)
            it[state] = row.state.name
            it[lockOwner] = row.lockOwner
            it[rev] = 1
        }
    }

    private fun casUpdateJob(row: JobRow) {
        val updated =
            FlowJobTable.update({ (FlowJobTable.id eq row.id) and (FlowJobTable.rev eq row.expectedRev) }) {
                it[state] = row.state.name
                it[lockOwner] = row.lockOwner
                it[rev] = row.expectedRev + 1
            }
        if (updated == 0) throw OptimisticConflictException("job CAS 失配：${row.id}")
    }

    private fun insertTransitionLog(row: TransitionLogRow) {
        FlowTransitionLogTable.insert {
            it[instanceId] = row.instanceId
            it[businessKey] = row.businessKey
            it[trigger] = row.trigger.name
            it[fromRef] = row.fromRef
            it[toRef] = row.toRef
            it[detail] = row.detail
            it[at] = row.at.toOffsetDateTime()
        }
    }

    private fun insertHiActivity(row: HiActivityRow) {
        FlowHiActivityTable.insert {
            it[instanceId] = row.instanceId
            it[businessKey] = row.instanceId
            it[activityId] = row.activityId
            it[executionId] = row.executionId
            it[finalState] = row.finalState?.name
            it[enteredAt] = row.enteredAt.toOffsetDateTime()
            it[completedAt] = row.completedAt.toOffsetDateTime()
        }
    }

    private fun insertHiTask(row: HiTaskRow) {
        FlowHiTaskTable.insert {
            it[instanceId] = row.instanceId
            it[businessKey] = row.instanceId
            it[taskId] = row.taskId
            it[nodeKey] = row.nodeKey
            it[assignee] = row.assignee
            it[vote] = row.vote?.name
            it[comment] = row.comment
            it[completeAt] = row.completedAt.toOffsetDateTime()
            it[finishType] =
                when (row.vote) {
                    Vote.REJECT -> "REJECT"
                    else -> "COMPLETE"
                }
        }
    }

    private fun insertHiJob(row: HiJobRow) {
        FlowHiJobTable.insert {
            it[instanceId] = row.instanceId
            it[businessKey] = row.instanceId
            it[jobId] = row.jobId
            it[nodeKey] = row.nodeKey
            it[outcome] = row.outcome.take(OUTCOME_MAX)
            it[executedAt] = row.at.toOffsetDateTime()
        }
    }

    // ---- 历史读侧 ----

    private fun loadHiActivities(businessKey: String): List<HiActivityRow> =
        FlowHiActivityTable
            .selectAll()
            .where { FlowHiActivityTable.instanceId eq businessKey }
            .orderBy(FlowHiActivityTable.id)
            .map { r ->
                HiActivityRow(
                    instanceId = r[FlowHiActivityTable.instanceId],
                    activityId = r[FlowHiActivityTable.activityId],
                    executionId = r[FlowHiActivityTable.executionId],
                    enteredAt = r[FlowHiActivityTable.enteredAt].toKotlinInstant(),
                    completedAt = r[FlowHiActivityTable.completedAt].toKotlinInstant(),
                    finalState = r[FlowHiActivityTable.finalState]?.let(ActivityInstState::valueOf),
                )
            }

    private fun loadHiTasks(businessKey: String): List<HiTaskRow> =
        FlowHiTaskTable
            .selectAll()
            .where { FlowHiTaskTable.instanceId eq businessKey }
            .orderBy(FlowHiTaskTable.id)
            .map { r ->
                HiTaskRow(
                    instanceId = r[FlowHiTaskTable.instanceId],
                    nodeKey = r[FlowHiTaskTable.nodeKey],
                    taskId = r[FlowHiTaskTable.taskId],
                    assignee = r[FlowHiTaskTable.assignee],
                    vote = r[FlowHiTaskTable.vote]?.let(Vote::valueOf),
                    comment = r[FlowHiTaskTable.comment],
                    completedAt = r[FlowHiTaskTable.completeAt].toKotlinInstant(),
                )
            }

    private fun loadHiJobs(businessKey: String): List<HiJobRow> =
        FlowHiJobTable
            .selectAll()
            .where { FlowHiJobTable.instanceId eq businessKey }
            .orderBy(FlowHiJobTable.id)
            .map { r ->
                HiJobRow(
                    instanceId = r[FlowHiJobTable.instanceId],
                    jobId = r[FlowHiJobTable.jobId],
                    nodeKey = r[FlowHiJobTable.nodeKey],
                    outcome = r[FlowHiJobTable.outcome],
                    at = r[FlowHiJobTable.executedAt].toKotlinInstant(),
                )
            }

    private fun countHi(
        table: org.jetbrains.exposed.v1.core.Table,
        column: org.jetbrains.exposed.v1.core.Column<String>,
        value: String,
    ): Int =
        table
            .selectAll()
            .where { column eq value }
            .count()
            .toInt()

    /** 载入时已持久化历史行数（apply 截尾增量 INSERT 依据——同命令事务内成对，ThreadLocal 作用域） */
    private data class LoadedHiCounts(
        val businessKey: String,
        val activities: Int,
        val tasks: Int,
        val jobs: Int,
    )

    /** 变更集实例锚（根执行行 businessKey 优先；执行行 instanceId 即实例键——root = businessKey 同值） */
    private fun changeBusinessKey(change: AggregateChangeSet): String? =
        change.insertExecutions.firstOrNull { it.businessKey != null }?.businessKey
            ?: change.updateExecutions.firstOrNull { it.businessKey != null }?.businessKey
            ?: change.insertActivityInsts.firstOrNull()?.instanceId
            ?: change.updateActivityInsts.firstOrNull()?.instanceId
            ?: change.insertTasks.firstOrNull()?.businessKey

    private val loadedHiCounts = ThreadLocal<LoadedHiCounts?>()

    private companion object {
        const val OUTCOME_MAX = 32

        /** PG 唯一约束违反 SQLState（23505——join 记账并发首达 / business_key 重复 START） */
        const val SQLSTATE_UNIQUE_VIOLATION = "23505"
    }
}

/** timestamptz（OffsetDateTime 载体）→ kotlinx Instant（D42 全仓时间列定式换轨点，本文件单点） */
fun OffsetDateTime.toKotlinInstant(): Instant = Instant.fromEpochMilliseconds(toInstant().toEpochMilli())

/** kotlinx Instant → timestamptz 载体（UTC 锚——D42 差 8h 教训的写侧对称位） */
fun Instant.toOffsetDateTime(): OffsetDateTime =
    OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(toEpochMilliseconds()), ZoneOffset.UTC)
