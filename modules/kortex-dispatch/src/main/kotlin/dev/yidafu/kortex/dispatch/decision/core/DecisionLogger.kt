package dev.yidafu.kortex.dispatch.decision.core

import dev.yidafu.kortex.dispatch.api.DispatchEvent
import dev.yidafu.kortex.dispatch.api.DispatchEventPublisher
import dev.yidafu.kortex.dispatch.api.DispatchEvents
import dev.yidafu.kortex.dispatch.decision.domain.repository.DispatchDecisionRepository
import dev.yidafu.kortex.dispatch.decision.domain.table.DispatchDecisionRow
import dev.yidafu.kortex.dispatch.decision.domain.table.WriteBackRecord
import dev.yidafu.kortex.dispatch.infra.DispatchTransactions
import dev.yidafu.kortex.dispatch.pipeline.core.DispatchContext
import dev.yidafu.kortex.dispatch.pipeline.core.PipelineResult
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/*
 * 决策日志器（§2.4.8⑧——H-4）：脱敏先行（mask 键整键连值剥除）→ 六要素组装（命中链两层 /
 * 输入快照 / candidates / filter_trace / fallback / write_back）→ insert（REQUIRES_NEW
 * 独立短事务 3s）→ afterCommit 发布 dispatch.decision.created。insert 失败不回滚调用方
 * 事务（告警 + 降级应用日志含 traceId——可解释率口径 ≥99.9% 由表聚合兜底）。
 */

@Component
class DecisionLogger(
    private val repository: DispatchDecisionRepository,
    private val transactions: DispatchTransactions,
    private val eventPublisher: DispatchEventPublisher,
) {
    /** 程序行追加（⑥b）：候选直取 = 同事务且不吞错；其余 = 独立短事务且失败降级 */
    fun append(
        ctx: DispatchContext,
        result: PipelineResult,
    ): Long? =
        if (ctx.trigger.candidateOnly) {
            appendInCallerTx(ctx, result)
        } else {
            appendIsolated(ctx, result)
        }

    /**
     * 候选直取（任务族内核命令事务内）：同事务直插——零第二连接（单池死锁面），外层回滚决策行同亡
     * （无孤儿）；NESTED savepoint 已实证不可用（SpringTxNestedPropagationIT）。本分支**不吞错**：
     * PG 语句失败即事务中止，吞掉只会把真实原因推后成 commit 处的 UnexpectedRollbackException。
     * 事务外直调（单测/工具面）退化为自开 REQUIRED——生产路径恒在命令事务内。
     */
    private fun appendInCallerTx(
        ctx: DispatchContext,
        result: PipelineResult,
    ): Long {
        val row = rowOf(ctx, result)
        val id =
            if (TransactionManager.currentOrNull() != null) {
                repository.insert(row)
            } else {
                transactions.requiredTx { repository.insert(row) }
            }
        return id.also { publishEvent(it) }
    }

    /** 独立短事务（REQUIRES_NEW）：写失败降级 decisionId=null——人员结果照常返回，无孤儿行 */
    private fun appendIsolated(
        ctx: DispatchContext,
        result: PipelineResult,
    ): Long? =
        try {
            val id = transactions.shortTx { repository.insert(rowOf(ctx, result)) }
            id.also { publishEvent(it) }
        } catch (ex: Exception) {
            log.warn("决策日志写入失败（traceId={}）：{}", ctx.traceId, ex.message)
            null
        }

    private fun rowOf(
        ctx: DispatchContext,
        result: PipelineResult,
    ): DispatchDecisionRow = assembleRow(ctx, result, maskSnapshot(ctx))

    private fun publishEvent(decisionId: Long) {
        eventPublisher.publishAfterCommit(
            DispatchEvent(
                type = DispatchEvents.DECISION_CREATED,
                anchors = mapOf("decisionId" to decisionId.toString()),
            ),
        )
    }

    /** 输入快照脱敏（mask 键命中整键连值剥除——fail-safe 宁掩勿漏） */
    internal fun maskSnapshot(ctx: DispatchContext): JsonObject {
        val raw =
            buildJsonObject {
                putJsonObject("ruleInputs") { ctx.trigger.ruleInputs.forEach { (k, v) -> put(k, v) } }
                putJsonObject("variables") { ctx.trigger.variables.forEach { (k, v) -> put(k, v) } }
                ctx.trigger.businessKey?.let { put("businessKey", it) }
                ctx.coordinate?.let { put("coordinate", "${it.lon},${it.lat}") }
                put("dispatchTime", ctx.dispatchTime.toString())
                ctx.matchedRegionKey?.let { put("matchedRegion", it) }
                if (ctx.notes.isNotEmpty()) put("notes", ctx.notes.joinToString(";"))
            }
        val maskKeys = setOf("password", "phone", "idCard", "secret", "token")
        return JsonObject(raw.filterKeys { key -> maskKeys.none { key.contains(it, ignoreCase = true) } })
    }

    /** 六要素组装（决策行只追加） */
    internal fun assembleRow(
        ctx: DispatchContext,
        result: PipelineResult,
        snapshot: JsonObject,
    ): DispatchDecisionRow {
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val trigger = ctx.trigger
        val finalKeys = result.finalKeys.map { it.username }
        return DispatchDecisionRow(
            id = 0,
            traceId = ctx.traceId,
            processDefKey = trigger.defKey,
            processVersion = trigger.processVersion,
            processInstanceId = trigger.instanceId,
            nodeKey = trigger.nodeKey,
            taskId = trigger.taskId,
            businessKey = trigger.businessKey,
            parentDecisionId = null,
            dispatchRole = trigger.role.name,
            triggerType = trigger.triggerType.name,
            manualReason = null,
            actorId = trigger.actor.username,
            actorName = trigger.actor.name,
            inputSnapshot = snapshot,
            matchedRegionKey = ctx.matchedRegionKey,
            matchedRegionLevel = ctx.matchedRegionLevel,
            geoIndexVersion = null,
            strategyType = result.strategyType,
            applyMode = "RULE",
            combineMode = result.resolution.combineMode?.name,
            ruleHitChain = result.resolution.hitChain,
            primaryRuleKey =
                result.resolution.hitRules
                    .firstOrNull()
                    ?.ruleKey,
            primaryRuleVersion =
                result.resolution.hitRules
                    .firstOrNull()
                    ?.version,
            candidates = result.candidatesProfile,
            filterTrace = listOf(result.safetyTrace),
            finalAssignees = finalKeys,
            finalAssigneeKeys = finalKeys.joinToString(",").take(512).ifEmpty { null },
            multiPersonStrategy = result.multiPersonStrategy,
            writeBack =
                result.writeBack?.let { wb ->
                    WriteBackRecord(
                        plan = wb.plan,
                        failures = wb.failures,
                        claimedSkip = wb.claimedSkip,
                    )
                },
            fallbackReason = result.fallback.reason,
            fallbackLevel = result.fallback.level,
            durationMs = result.durationMs.toInt(),
            createBy = trigger.actor.username,
            createTime = now,
        )
    }

    companion object {
        private val log = LoggerFactory.getLogger(DecisionLogger::class.java)
    }
}
