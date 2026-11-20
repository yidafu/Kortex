package dev.yidafu.kortex.dispatch.decision.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.dispatch.api.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.dispatch.core.DispatchErrorCodes
import dev.yidafu.kortex.dispatch.decision.domain.repository.DispatchDecisionRepository
import dev.yidafu.kortex.dispatch.decision.domain.table.DecisionTriggerType
import dev.yidafu.kortex.dispatch.decision.domain.table.DispatchDecisionRow
import dev.yidafu.kortex.dispatch.decision.domain.table.WriteBackChannels
import dev.yidafu.kortex.dispatch.decision.domain.table.WriteBackRecord
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonObject
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 决策分页查询参数对象 */
data class DecisionPageQuery(
    val instanceId: String?,
    val taskId: String?,
    val businessKey: String?,
    val traceId: String?,
    val assigneeKey: String?,
    val page: Int,
    val size: Int,
)

/** 人工指派命令（setAssignee + 候选收口 + MANUAL_* 决策行单事务收编 §2.4-4） */
data class CorrectionCommand(
    val taskId: String,
    val instanceId: String,
    val defKey: String,
    val nodeKey: String,
    val businessKey: String?,
    val targetUsername: String,
    val reason: String,
    val actor: ActorSnapshot,
    val parentDecisionId: Long?,
    /** 人工决策词表（MANUAL_TRANSFER 未签收转单 / MANUAL_ASSIGN 调度中心指派 / MANUAL_REASSIGN 已签收重派） */
    val triggerType: DecisionTriggerType,
)

/*
 * 决策查询 + 人工纠偏（§2.4.5 decision/core 其余两服务）：
 * - DecisionQueryService：page/detail/stats/outcome（scope MINE/ALL 可见性判定 §2.7.1 裁定段
 *   ——decisionVisible 开关 = #13/#14 scope=ALL 放行前提；outcome 端点随批携带但 AI 批前恒
 *   404 如实暴露不补造数据，§2.3.3 差异②）；
 * - ManualCorrectionService：assign = setAssignee + 候选收口 + MANUAL_* 决策行**单事务**收编
 *   （§2.4-4 指派写回收编域内）；record = 补写通道。
 */

@Service
class DecisionQueryService(
    private val decisionRepository: DispatchDecisionRepository,
) {
    @Transactional(readOnly = true)
    fun page(query: DecisionPageQuery): Pair<List<DispatchDecisionRow>, Long> {
        val predicate =
            DispatchDecisionRepository.predicateOf(query.instanceId, query.taskId, query.businessKey, query.traceId, query.assigneeKey)
        return decisionRepository.page(predicate, query.page.coerceAtLeast(1), query.size.coerceIn(1, 200))
    }

    @Transactional(readOnly = true)
    fun detail(id: Long): DispatchDecisionRow =
        decisionRepository.findById(id)
            ?: throw KortexException(DispatchErrorCodes.DISPATCH_DECISION_NOT_FOUND, "分派决策不存在：$id")

    /** outcome 端点（AI 批 §6-14 前恒 404——伴生表未落，如实暴露） */
    fun outcome(id: Long): Nothing = throw KortexException(DispatchErrorCodes.DISPATCH_DECISION_NOT_FOUND, "决策 outcome 未落（AI 批供给）：$id")

    @Transactional(readOnly = true)
    fun stats(instanceId: String?): Triple<Long, Long, Map<String, Int>> {
        val predicate =
            instanceId?.let { DispatchDecisionRepository.predicateOf(it, null, null, null, null) } ?: org.jetbrains.exposed.v1.core.Op.TRUE
        val total = decisionRepository.count(predicate)
        val counts = decisionRepository.fallbackReasonCounts(predicate)
        val fallbackTotal = counts.values.sum().toLong()
        return Triple(total, fallbackTotal, counts)
    }
}

@Service
class ManualCorrectionService(
    private val taskAssignment: TaskAssignmentPort,
    private val decisionRepository: DispatchDecisionRepository,
) {
    /**
     * 指派收编（§2.4-4）：setAssignee + removeCandidateUser 收口旧候选 + MANUAL_* 决策行
     * （triggerType = 命令携带——D2 操作面词表 MANUAL_TRANSFER/MANUAL_ASSIGN/MANUAL_REASSIGN）
     * ——单事务（REQUIRED 加入调用方操作事务，转办回滚则决策行同生共死，原仓 2026-10-19 P2 语义）。
     */
    @Transactional
    fun assign(command: CorrectionCommand): Long {
        val taskId = command.taskId
        val instanceId = command.instanceId
        val defKey = command.defKey
        val nodeKey = command.nodeKey
        val businessKey = command.businessKey
        val targetUsername = command.targetUsername
        val reason = command.reason
        val actor = command.actor
        val parentDecisionId = command.parentDecisionId
        // 未签收转单先收口旧候选（幂等静默）
        taskAssignment.getTask(taskId)?.candidateUsers?.forEach { candidate ->
            if (candidate != targetUsername) taskAssignment.removeCandidateUser(taskId, candidate)
        }
        taskAssignment.setAssignee(taskId, targetUsername)
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        return decisionRepository.insert(
            DispatchDecisionRow(
                id = 0,
                traceId = null,
                processDefKey = defKey,
                processVersion = 0,
                processInstanceId = instanceId,
                nodeKey = nodeKey,
                taskId = taskId,
                businessKey = businessKey,
                parentDecisionId = parentDecisionId, // 纠偏链回指（D18）
                dispatchRole = "HANDLER",
                triggerType = command.triggerType.name,
                manualReason = reason.take(512),
                actorId = actor.username,
                actorName = actor.name,
                inputSnapshot = JsonObject(emptyMap()),
                matchedRegionKey = null,
                matchedRegionLevel = null,
                geoIndexVersion = null,
                strategyType = "RULE",
                applyMode = "MANUAL", // 人工行（§2.4-4 决策行区分）
                combineMode = null,
                ruleHitChain = emptyList(),
                primaryRuleKey = null,
                primaryRuleVersion = null,
                candidates = emptyList(),
                filterTrace = emptyList(),
                finalAssignees = listOf(targetUsername),
                finalAssigneeKeys = targetUsername,
                multiPersonStrategy = null,
                writeBack = WriteBackRecord(plan = listOf(WriteBackChannels.ASSIGNEE)),
                fallbackReason = null,
                fallbackLevel = null,
                durationMs = null,
                createBy = actor.username,
                createTime = now,
            ),
        )
    }

    /** 补写通道（MANUAL_ASSIGN——编排方已执行写回、仅补决策行） */
    @Transactional
    fun record(command: CorrectionCommand): Long = assign(command)
}
