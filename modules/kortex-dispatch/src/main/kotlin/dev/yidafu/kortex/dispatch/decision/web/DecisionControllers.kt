package dev.yidafu.kortex.dispatch.decision.web

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.dispatch.api.model.DispatchDecision
import dev.yidafu.kortex.dispatch.api.model.DispatchDecisionCandidatesInner
import dev.yidafu.kortex.dispatch.api.model.DispatchDecisionFilterTraceInner
import dev.yidafu.kortex.dispatch.api.model.DispatchDecisionFilterTraceInnerRemovedInner
import dev.yidafu.kortex.dispatch.api.model.DispatchDecisionOutcome
import dev.yidafu.kortex.dispatch.api.model.DispatchDecisionPage
import dev.yidafu.kortex.dispatch.api.model.DispatchDecisionRuleHitChainInner
import dev.yidafu.kortex.dispatch.api.model.DispatchDecisionStats
import dev.yidafu.kortex.dispatch.api.model.DispatchDecisionStatsFallbackReasonCountsInner
import dev.yidafu.kortex.dispatch.api.model.DispatchRole
import dev.yidafu.kortex.dispatch.api.model.DispatchTriggerType
import dev.yidafu.kortex.dispatch.api.rest.DispatchCenterApi
import dev.yidafu.kortex.dispatch.api.rest.DispatchDecisionsApi
import dev.yidafu.kortex.dispatch.core.DispatchErrorCodes
import dev.yidafu.kortex.dispatch.decision.core.DecisionPageQuery
import dev.yidafu.kortex.dispatch.decision.core.DecisionQueryService
import dev.yidafu.kortex.dispatch.decision.domain.table.DispatchDecisionRow
import dev.yidafu.kortex.dispatch.decision.domain.table.WriteBackRecord
import kotlinx.datetime.Instant
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 决策查询两控制器（§2.4.5 decision/web——#13/#14/#15/#16 四端点 + stats；outcome 端点随批
 * 携带但 AI 批前恒 404 如实暴露，§2.3.3 差异②）。wire 投影内联（域面窄）。
 */

@RestController
class DispatchDecisionController(
    private val queryService: DecisionQueryService,
) : DispatchDecisionsApi {
    override fun getDispatchDecision(id: Long): ResponseEntity<DispatchDecision> = ResponseEntity.ok(queryService.detail(id).toWire())

    override fun getDispatchDecisionOutcome(id: Long): ResponseEntity<DispatchDecisionOutcome> =
        throw KortexException(DispatchErrorCodes.DISPATCH_DECISION_NOT_FOUND, "决策 outcome 未落（AI 批供给）：$id") // §2.3.3 差异②：AI 批前如实暴露

    override fun listDispatchDecisions(
        page: Int,
        size: Int,
        businessKey: String?,
        taskId: String?,
        instanceId: String?,
        nodeKey: String?,
        ruleKey: String?,
        assigneeKey: String?,
        triggerType: DispatchTriggerType?,
        from: Instant?,
        to: Instant?,
    ): ResponseEntity<DispatchDecisionPage> {
        val (rows, total) =
            queryService.page(
                DecisionPageQuery(
                    instanceId = instanceId,
                    taskId = taskId,
                    businessKey = businessKey,
                    traceId = null,
                    assigneeKey = assigneeKey,
                    page = page,
                    size = size,
                ),
            )
        return ResponseEntity.ok(
            DispatchDecisionPage(
                items = rows.map { it.toWire() },
                page = page,
                propertySize = size,
                total = total,
                totalPages = if (total == 0L) 0 else ((total + size - 1) / size).toInt(),
            ),
        )
    }

    companion object {
        fun DispatchDecisionRow.toWire(): DispatchDecision =
            DispatchDecision(
                decisionId = id,
                processDefKey = processDefKey,
                processVersion = processVersion,
                processInstanceId = processInstanceId,
                nodeKey = nodeKey,
                dispatchRole = DispatchRole.valueOf(dispatchRole),
                triggerType =
                    DispatchTriggerType.valueOf(
                        DispatchTriggerType.entries.firstOrNull { it.value == triggerType }?.name ?: DispatchTriggerType.TASK_CREATED.name,
                    ),
                actorId = actorId ?: "SYSTEM",
                traceId = traceId,
                taskId = taskId,
                businessKey = businessKey,
                parentDecisionId = parentDecisionId,
                manualReason = manualReason,
                actorName = actorName,
                inputSnapshot = inputSnapshot,
                matchedRegionKey = matchedRegionKey,
                matchedRegionLevel = matchedRegionLevel,
                geoIndexVersion = geoIndexVersion,
                strategyType = strategyType,
                applyMode = applyMode,
                combineMode = combineMode,
                ruleHitChain =
                    ruleHitChain.map { trace ->
                        DispatchDecisionRuleHitChainInner(
                            ruleKey = trace.ruleKey,
                            version = trace.version,
                            conditionMet = trace.conditionMet,
                            resultKeys = trace.resultKeys,
                        )
                    },
                primaryRuleKey = primaryRuleKey,
                primaryRuleVersion = primaryRuleVersion,
                candidates =
                    candidates.map { profile ->
                        DispatchDecisionCandidatesInner(
                            username = profile.username,
                            name = profile.name,
                            orgKey = profile.orgKey,
                            skills = profile.skills,
                            workload = profile.workload,
                            onDuty = profile.onDuty,
                            serviceRegionKeys = profile.serviceRegionKeys,
                        )
                    },
                filterTrace =
                    filterTrace.map { step ->
                        DispatchDecisionFilterTraceInner(
                            dimension = step.dimension,
                            removed =
                                step.removed.map { removed ->
                                    DispatchDecisionFilterTraceInnerRemovedInner(username = removed.username, reason = removed.reason)
                                },
                            keptCount = step.keptCount,
                            note = step.note,
                        )
                    },
                finalAssigneeKeys = finalAssignees,
                multiPersonStrategy = multiPersonStrategy,
                writeBack =
                    writeBack?.let {
                        KJson.default.parseToJsonElement(
                            KJson.default.encodeToString(WriteBackRecord.serializer(), it),
                        )
                    },
                fallbackReason = fallbackReason,
                fallbackLevel = fallbackLevel,
                durationMs = durationMs,
                createTime = kotlinx.datetime.Instant.fromEpochMilliseconds(createTime.toInstant().toEpochMilli()),
            )
    }
}

@RestController
class DispatchCenterController(
    private val queryService: DecisionQueryService,
) : DispatchCenterApi {
    override fun getDispatchDecisionStats(
        from: Instant?,
        to: Instant?,
    ): ResponseEntity<DispatchDecisionStats> {
        val (total, fallbackTotal, counts) = queryService.stats(null)
        return ResponseEntity.ok(
            DispatchDecisionStats(
                totalDecisions = total,
                fallbackTotal = fallbackTotal,
                fallbackReasonCounts =
                    counts.map { (reason, count) ->
                        DispatchDecisionStatsFallbackReasonCountsInner(reason = reason, count = count.toLong())
                    },
            ),
        )
    }
}
