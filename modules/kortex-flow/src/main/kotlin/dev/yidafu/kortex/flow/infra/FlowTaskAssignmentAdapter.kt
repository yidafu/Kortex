package dev.yidafu.kortex.flow.infra

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.dispatch.api.TaskSnapshot
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.domain.table.FlowTaskTable
import dev.yidafu.kortex.flow.domain.table.FlowVariableTable
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert

/*
 * TaskAssignmentPort 生产适配器（D2 写回真实化——分派域核心设计 §2.1 七方法 / §2.4-6 写回四通道：
 * ①流程变量 = kx_flow_variable ②候选 = kx_flow_task.candidate_users/groups ③④出箱 = DispatchOutboxBridge
 * 〔app 装配〕；§7-8 裁定实现绑定 kx_flow_task = 流程域任务面唯一表，kortex-flow 为任务面所有方）。
 *
 * 事务口径（§2.4-6 ⑥a 归调用方事务，实现自理）：调用方有事务（分派管道调用方命令事务 /
 * ManualCorrectionService @Transactional）则原样加入——Exposed Spring 桥同连接语义；无事务上下文
 * （独立 HTTP 触发）自开短事务自动提交，失败走写回失败语义。写回失败不重试不阻塞（管道
 * WRITE_BACK_FAILED 注记侧收口，本适配器只如实抛出）。
 *
 * 原子守卫（对齐内核 CAS 形）：addCandidatesIfUnclaimed 单语句条件 UPDATE——
 * `WHERE id = ? AND state = 'CREATED' AND assignee IS NULL`，守卫在 UPDATE 执行期按最新已提交行
 * 判定（READ COMMITTED EvalPlanQual：并发 CLAIM 持行锁则等待、提交后守卫重判）。0 行 = 读后窗口
 * 内并发签收 → false（TASK_CLAIMED 守卫语义：claimedSkip 注记 + 通道跳过，不抛错不阻塞）；任务
 * 缺位 / 标识非法 → 40414（真写回失败）。候选写 = 权威替换（管道 finalKeys 即完整候选集——收窄步
 * 语义，重解析覆盖旧候选）；rev 随写 SQL 侧递增（内核命令 CAS 失配自然进重载重试通道）。
 */

class FlowTaskAssignmentAdapter : TaskAssignmentPort {
    /** ①流程变量：实例作用域 upsert 覆盖写（kx_flow_variable——值面 JSONB 通用载体） */
    override fun setVariables(
        instanceId: String,
        variables: Map<String, Any?>,
    ): Unit =
        inTx {
            for ((key, value) in variables) {
                FlowVariableTable.upsert(FlowVariableTable.instanceId, FlowVariableTable.varKey) {
                    it[FlowVariableTable.instanceId] = instanceId
                    it[FlowVariableTable.varKey] = key
                    it[FlowVariableTable.varValue] = variableElementOf(value)
                    it[updatedAt] = OffsetDateTime.now(ZoneOffset.UTC)
                }
            }
        }

    /** ②候选写回（管道唯一任务写回命令）：原子「未签收校验 + 权威候选集替换」——已签收返回 false */
    override fun addCandidatesIfUnclaimed(
        taskId: String,
        users: List<String>,
        groupKey: String?,
    ): Boolean =
        inTx {
            val id = requireTaskId(taskId)
            val row = requireTaskRow(id, taskId)
            if (row[FlowTaskTable.assignee] != null || TaskState.valueOf(row[FlowTaskTable.state]).isFinal) {
                // 已签收 / 已终局（committed 单调态——读行即判，不进写通道）
                false
            } else {
                // 守卫在 UPDATE 执行期按最新已提交行重判（并发签收窗口 → 0 行 = TASK_CLAIMED 同语义）
                val affected =
                    FlowTaskTable.update({ unclaimedOf(id) }) {
                        it[candidateUsers] = users.distinct()
                        it[candidateGroups] = listOfNotNull(groupKey).distinct()
                        it[rev] = FlowTaskTable.rev + 1
                    }
                affected > 0
            }
        }

    /** 直写候选·单用户（追加去重；任务缺位 40414——无未签收守卫，原语通道） */
    override fun addCandidateUser(
        taskId: String,
        username: String,
    ): Unit =
        inTx {
            mutateCandidates(taskId) { users, _ -> users += username }
        }

    /** 直写候选·单组（追加去重；组内新人实时可见 M-4） */
    override fun addCandidateGroup(
        taskId: String,
        groupKey: String,
    ): Unit =
        inTx {
            mutateCandidates(taskId) { _, groups -> groups += groupKey }
        }

    /** 收口旧候选（转单 / 交接 / 离职重派）：幂等静默——无此候选 / 任务缺位均不报错（§2.4-6） */
    override fun removeCandidateUser(
        taskId: String,
        username: String,
    ): Unit =
        inTx {
            val id = taskId.toLongOrNull() ?: return@inTx
            val row = readTaskRow(id) ?: return@inTx
            val users = row[FlowTaskTable.candidateUsers]
            if (username !in users) return@inTx
            FlowTaskTable.update({ FlowTaskTable.id eq id }) {
                it[candidateUsers] = users - username
                it[rev] = FlowTaskTable.rev + 1
            }
        }

    /** 指派模型原语（转单 / 交接班重派 / AI 改派例外通道，§2.4-4）：纯 assignee 写（状态机归内核命令） */
    override fun setAssignee(
        taskId: String,
        username: String,
    ): Unit =
        inTx {
            val id = requireTaskId(taskId)
            val row = requireTaskRow(id, taskId)
            if (TaskState.valueOf(row[FlowTaskTable.state]).isFinal) {
                throw KortexException(FlowErrorCodes.TASK_NOT_ACTIVE, "任务已终局，指派拒（40966）：$taskId")
            }
            FlowTaskTable.update({ FlowTaskTable.id eq id }) {
                it[FlowTaskTable.assignee] = username
                it[rev] = FlowTaskTable.rev + 1
            }
        }

    /** 复核读（已签收守卫判定源 + 纠偏候选收口源）：缺位 / 标识非法 = null（诚实可空契约） */
    override fun getTask(taskId: String): TaskSnapshot? =
        inTx {
            val id = taskId.toLongOrNull() ?: return@inTx null
            readTaskRow(id)?.let(::snapshotOf)
        }

    // ------------------------------------------------------------ 内部装配

    /** 未签收守卫谓词（state = CREATED ∧ assignee 空——TaskSnapshot.claimed 判定同源） */
    private fun unclaimedOf(id: Long) =
        (FlowTaskTable.id eq id) and
            (FlowTaskTable.state eq TaskState.CREATED.name) and
            FlowTaskTable.assignee.isNull()

    /** 任务行读（事务上下文由 [inTx] 收口） */
    private fun readTaskRow(id: Long) = FlowTaskTable.selectAll().where { FlowTaskTable.id eq id }.firstOrNull()

    /** 缺位即抛 40414（写回失败通道——不静默） */
    private fun requireTaskRow(
        id: Long,
        taskId: String,
    ) = readTaskRow(id) ?: throw KortexException(FlowErrorCodes.TASK_NOT_FOUND, "任务不存在：$taskId")

    /** 标识解析（非数字 = 无此任务——40414 同通道） */
    private fun requireTaskId(taskId: String): Long =
        taskId.toLongOrNull() ?: throw KortexException(FlowErrorCodes.TASK_NOT_FOUND, "任务标识非法（须为 kx_flow_task 行 id）：$taskId")

    /** 候选读改写公共体（mutate 直改候选列表——追加 / 去重 / rev SQL 侧递增单点） */
    private inline fun mutateCandidates(
        taskId: String,
        crossinline mutate: (MutableList<String>, MutableList<String>) -> Unit,
    ): Unit =
        inTx {
            val id = requireTaskId(taskId)
            val row = requireTaskRow(id, taskId)
            val users = row[FlowTaskTable.candidateUsers].toMutableList()
            val groups = row[FlowTaskTable.candidateGroups].toMutableList()
            mutate(users, groups)
            FlowTaskTable.update({ FlowTaskTable.id eq id }) {
                it[candidateUsers] = users.distinct()
                it[candidateGroups] = groups.distinct()
                it[rev] = FlowTaskTable.rev + 1
            }
        }

    private fun snapshotOf(row: ResultRow): TaskSnapshot =
        TaskSnapshot(
            taskId = row[FlowTaskTable.id].toString(),
            instanceId = row[FlowTaskTable.instanceId],
            nodeKey = row[FlowTaskTable.nodeKey],
            assignee = row[FlowTaskTable.assignee],
            candidateUsers = row[FlowTaskTable.candidateUsers],
            candidateGroups = row[FlowTaskTable.candidateGroups],
        )

    /** 变量值 → JSON 元素（标量 / List / Map / Enum 通用投影——List<String> 主形态） */
    private fun variableElementOf(value: Any?): JsonElement =
        when (value) {
            null -> JsonNull
            is JsonElement -> value
            is String -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is Boolean -> JsonPrimitive(value)
            is Enum<*> -> JsonPrimitive(value.name)
            is List<*> -> buildJsonArray { value.forEach { add(variableElementOf(it)) } }
            is Map<*, *> -> buildJsonObject { value.forEach { (k, v) -> put(k.toString(), variableElementOf(v)) } }
            else -> JsonPrimitive(value.toString())
        }

    /**
     * 事务口径收口（§2.4-6 ⑥a 调用方事务 + 实现自理）：有活动事务原样执行（Exposed Spring 桥
     * 同连接）；无事务自开短事务（独立 HTTP 触发自动提交语义）。
     */
    private fun <T> inTx(block: () -> T): T = if (TransactionManager.currentOrNull() == null) transaction { block() } else block()
}
