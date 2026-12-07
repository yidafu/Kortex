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
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow
import dev.yidafu.kortex.flow.core.kernel.engine.HiActivityRow
import dev.yidafu.kortex.flow.core.kernel.engine.HiJobRow
import dev.yidafu.kortex.flow.core.kernel.engine.HiTaskRow
import dev.yidafu.kortex.flow.core.kernel.engine.JobRow
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.flow.core.kernel.engine.ScopeType
import dev.yidafu.kortex.flow.core.kernel.engine.TaskRow
import dev.yidafu.kortex.flow.domain.table.FlowActivityInstTable
import dev.yidafu.kortex.flow.domain.table.FlowExecutionTable
import dev.yidafu.kortex.flow.domain.table.FlowHiActivityTable
import dev.yidafu.kortex.flow.domain.table.FlowHiJobTable
import dev.yidafu.kortex.flow.domain.table.FlowHiTaskTable
import dev.yidafu.kortex.flow.domain.table.FlowJobTable
import dev.yidafu.kortex.flow.domain.table.FlowTaskTable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll

/*
 * 执行树行映射与历史读原语（2026-12-06 行数预算拆分批自 ExposedExecutionStore 拆出——
 * 「行映射（唯一持久化接触点 = 行伴生同位面）」+ hi 三表查询原语，store 同包直呼零涟漪；
 * 行为面覆盖随 store IT 真库链路不变）。
 */

internal fun toExecutionRow(r: ResultRow): ExecutionRow =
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

internal fun toActivityInstRow(r: ResultRow): ActivityInstRow =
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
        miRemainingAssignees = r[FlowActivityInstTable.miRemainingAssignees],
        enteredAt = r[FlowActivityInstTable.enteredAt].toKotlinInstant(),
        completedAt = r[FlowActivityInstTable.completedAt]?.toKotlinInstant(),
        rev = r[FlowActivityInstTable.rev],
    ).also { it.expectedRev = it.rev }

internal fun toTaskRow(r: ResultRow): TaskRow =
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

internal fun toJobRow(r: ResultRow): JobRow =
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

internal fun decodeIr(raw: JsonElement): ProcessIr = KJson.default.decodeFromJsonElement(ProcessIr.serializer(), raw)

internal fun decodeTimeoutPayload(raw: JsonElement): TimeoutJobPayload? =
    runCatching {
        val obj = raw as? JsonObject ?: return null
        TimeoutJobPayload(
            action = obj["action"]?.jsonPrimitive?.content ?: return null,
            taskId = (obj["taskId"] as? JsonPrimitive)?.content?.toLongOrNull(),
            nodeKey = (obj["nodeKey"] as? JsonPrimitive)?.content,
        )
    }.getOrNull()

/** 超时动作作业载荷手写投影（TimeoutJobPayload 非 @Serializable——kx_flow_job.payload jsonb 形态） */
internal fun encodeTimeoutPayload(payload: TimeoutJobPayload): JsonElement =
    buildJsonObject {
        put("action", payload.action)
        payload.taskId?.let { put("taskId", it) }
        payload.nodeKey?.let { put("nodeKey", it) }
    }

// ---- 历史读侧（hi 三表查询原语——store 同命令事务内直呼） ----

internal fun loadHiActivities(businessKey: String): List<HiActivityRow> =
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

internal fun loadHiTasks(businessKey: String): List<HiTaskRow> =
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

internal fun loadHiJobs(businessKey: String): List<HiJobRow> =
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

internal fun countHi(
    table: Table,
    column: Column<String>,
    value: String,
): Int =
    table
        .selectAll()
        .where { column eq value }
        .count()
        .toInt()
