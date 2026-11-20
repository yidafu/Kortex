package dev.yidafu.kortex.dispatch.config.web

import dev.yidafu.kortex.dispatch.api.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.dispatch.api.model.DispatchOutcome
import dev.yidafu.kortex.dispatch.api.model.DispatchRedispatchRequest
import dev.yidafu.kortex.dispatch.api.model.DispatchRedispatchResult
import dev.yidafu.kortex.dispatch.api.model.DispatchRole as WireDispatchRole
import dev.yidafu.kortex.dispatch.api.model.DispatchRuleStatus as WireRuleStatus
import dev.yidafu.kortex.dispatch.api.model.DispatchScoredTarget
import dev.yidafu.kortex.dispatch.api.model.DispatchTaskAssignRequest
import dev.yidafu.kortex.dispatch.api.model.DispatchTaskAssignResult
import dev.yidafu.kortex.dispatch.api.model.DispatcherCatalogItem
import dev.yidafu.kortex.dispatch.api.model.DispatcherDetail
import dev.yidafu.kortex.dispatch.api.model.DispatcherFamily as WireDispatcherFamily
import dev.yidafu.kortex.dispatch.api.model.DispatcherRuleRef
import dev.yidafu.kortex.dispatch.api.model.DispatcherTypeStatusResult
import dev.yidafu.kortex.dispatch.api.model.RuleInputDataType as WireInputDataType
import dev.yidafu.kortex.dispatch.api.model.RuleInputVar
import dev.yidafu.kortex.dispatch.api.model.SandboxDryRunRequest
import dev.yidafu.kortex.dispatch.api.model.SandboxReport
import dev.yidafu.kortex.dispatch.api.model.SandboxReportFallback
import dev.yidafu.kortex.dispatch.api.model.StepOp as WireStepOp
import dev.yidafu.kortex.dispatch.api.model.UpdateDispatcherTypeStatusRequest
import dev.yidafu.kortex.dispatch.api.rest.DispatchOperationsApi
import dev.yidafu.kortex.dispatch.api.rest.DispatchersApi
import dev.yidafu.kortex.dispatch.config.core.DispatchAdminService
import dev.yidafu.kortex.dispatch.config.core.DispatchSandboxService
import dev.yidafu.kortex.dispatch.config.core.DispatcherCatalogDetail
import dev.yidafu.kortex.dispatch.config.core.DispatcherCatalogEntry
import dev.yidafu.kortex.dispatch.config.core.DispatcherCatalogService
import dev.yidafu.kortex.dispatch.config.core.DispatcherStateService
import dev.yidafu.kortex.dispatch.config.core.RedispatchCommand
import dev.yidafu.kortex.dispatch.config.core.SandboxDryRunCommand
import dev.yidafu.kortex.dispatch.decision.core.CorrectionCommand
import dev.yidafu.kortex.dispatch.decision.core.ManualCorrectionService
import dev.yidafu.kortex.dispatch.decision.domain.table.DecisionTriggerType
import dev.yidafu.kortex.dispatch.geo.web.RegionListController
import kotlinx.serialization.json.JsonObject
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 启停 + 沙箱 + 重派控制器（§2.4.5 config/web 其余两接口）。沙箱 = dryRun 全管道隔离
 * （决策表零行 + 端口零调用三断言）；重派 = MANUAL_REDISPATCH 触发 + 已签收守卫。
 */

@RestController
class DispatcherStateController(
    private val dispatcherStateService: DispatcherStateService,
    private val catalogService: DispatcherCatalogService,
) : DispatchersApi {
    override fun updateDispatcherTypeStatus(
        typeKey: String,
        updateDispatcherTypeStatusRequest: UpdateDispatcherTypeStatusRequest,
        idempotencyKey: String?,
    ): ResponseEntity<DispatcherTypeStatusResult> {
        val enabled = updateDispatcherTypeStatusRequest.enabled
        val (normalized, affected) = dispatcherStateService.updateStatus(typeKey, enabled, RegionListController.actor())
        return ResponseEntity.ok(DispatcherTypeStatusResult(typeKey = normalized, enabled = enabled, affectedRules = affected))
    }

    /** 清单（注册表全量含停用——前端零硬编码源，分派器目录页 2026-11-15） */
    override fun listDispatchers(): ResponseEntity<List<DispatcherCatalogItem>> =
        ResponseEntity.ok(catalogService.catalog().map { it.toWire() })

    /** 详情（主区四块：概览 + 声明入参 + 字段级 configSchema + 引用规则） */
    override fun getDispatcher(typeKey: String): ResponseEntity<DispatcherDetail> =
        ResponseEntity.ok(catalogService.detail(typeKey).toWire())

    private fun DispatcherCatalogEntry.toWire(): DispatcherCatalogItem =
        DispatcherCatalogItem(
            typeKey = typeKey,
            title = title,
            family = WireDispatcherFamily.valueOf(family.name),
            enabled = enabled,
            supportedRoles = supportedRoles.map { role -> WireDispatchRole.valueOf(role.name) },
            supportedOps = supportedOps.map { op -> WireStepOp.valueOf(op.name) },
            inputVarCount = inputVarCount,
            referencedRules = referencedRules,
        )

    private fun DispatcherCatalogDetail.toWire(): DispatcherDetail =
        DispatcherDetail(
            typeKey = entry.typeKey,
            title = entry.title,
            family = WireDispatcherFamily.valueOf(entry.family.name),
            enabled = entry.enabled,
            supportedRoles = entry.supportedRoles.map { role -> WireDispatchRole.valueOf(role.name) },
            supportedOps = entry.supportedOps.map { op -> WireStepOp.valueOf(op.name) },
            inputVars =
                inputVars.map { decl ->
                    RuleInputVar(
                        varKey = decl.varKey,
                        name = decl.name,
                        dataType = WireInputDataType.valueOf(decl.dataType.name),
                        dictKey = decl.dictKey,
                        required = decl.required,
                        defaultValue = decl.defaultValue,
                        description = decl.description,
                    )
                },
            configSchema = configSchema,
            mappableKeys = mappableKeys,
            referencedRules =
                referencedRules.map { ref ->
                    DispatcherRuleRef(
                        ruleKey = ref.ruleKey,
                        name = ref.name,
                        version = ref.version,
                        status = WireRuleStatus.valueOf(ref.status.name),
                        stepIndex = ref.stepIndex,
                    )
                },
            recentDecisions7d = recentDecisions7d,
        )
}

@RestController
class DispatchOperationsController(
    private val sandboxService: DispatchSandboxService,
    private val adminService: DispatchAdminService,
    private val correctionService: ManualCorrectionService,
    private val taskAssignment: TaskAssignmentPort,
) : DispatchOperationsApi {
    override fun dispatchSandboxDryRun(sandboxDryRunRequest: SandboxDryRunRequest): ResponseEntity<SandboxReport> {
        val sample = sandboxDryRunRequest.sample
        val report =
            sandboxService.dryRun(
                SandboxDryRunCommand(
                    ruleKey = sandboxDryRunRequest.ruleKey,
                    role = DispatchRole.valueOf(sample.role.name),
                    ruleInputs = sample.ruleInputs as? JsonObject ?: JsonObject(emptyMap()),
                    variables = sample.variables as? JsonObject,
                    coordinate = sample.coordinate?.let { c -> GeoPoint(lon = c.lon ?: 0.0, lat = c.lat ?: 0.0) },
                    dispatchTime = sample.dispatchTime,
                ),
            )
        return ResponseEntity.ok(
            SandboxReport(
                outcome =
                    DispatchOutcome(
                        targets = report.candidates.map { username -> DispatchScoredTarget(username = username) },
                        reason = "sandbox:${report.ruleKey}",
                    ),
                ruleHitChain = emptyList(),
                filterTrace = emptyList(),
                writeBackPlan = report.writeBackPlan,
                fallback = SandboxReportFallback(level = report.fallbackLevel, reason = report.fallbackReason),
            ),
        )
    }

    override fun redispatchTask(
        dispatchRedispatchRequest: DispatchRedispatchRequest,
        idempotencyKey: String?,
    ): ResponseEntity<DispatchRedispatchResult> {
        val request: DispatchRedispatchRequest = dispatchRedispatchRequest
        val (decisionId, candidates) =
            adminService.redispatch(
                RedispatchCommand(
                    taskId = request.taskId,
                    instanceId = request.instanceId,
                    defKey = request.defKey,
                    processVersion = request.processVersion,
                    nodeKey = request.nodeKey,
                    businessKey = request.businessKey,
                    role = DispatchRole.valueOf((request.role ?: WireDispatchRole.HANDLER).name),
                    coordinate = request.coordinate?.let { c -> GeoPoint(lon = c.lon ?: 0.0, lat = c.lat ?: 0.0) },
                    actor = RegionListController.actor(),
                ),
            )
        return ResponseEntity.ok(
            DispatchRedispatchResult(
                outcome =
                    DispatchOutcome(
                        targets =
                            candidates.map { username ->
                                DispatchScoredTarget(username = username)
                            },
                        reason = "redispatch",
                    ),
                writeBackPlan = listOf("TASK_CANDIDATE", "CANDIDATE_GROUP", "VARIABLE"),
                decisionId = decisionId,
            ),
        )
    }

    /**
     * 人工指派/转单操作面（D2 批——§2.4-4 指派模型例外通道端点化）：setAssignee + 候选收口 +
     * MANUAL_* 决策行单事务（ManualCorrectionService.assign 收编）；任务行上下文（instanceId /
     * nodeKey）缺省自 getTask 反查，defKey 缺省 unknown（决策行留痕占位）。
     */
    override fun assignDispatchTask(
        taskId: String,
        dispatchTaskAssignRequest: DispatchTaskAssignRequest,
    ): ResponseEntity<DispatchTaskAssignResult> {
        val snapshot = taskAssignment.getTask(taskId)
        val decisionId =
            correctionService.assign(
                CorrectionCommand(
                    taskId = taskId,
                    instanceId = dispatchTaskAssignRequest.instanceId ?: snapshot?.instanceId ?: "unknown",
                    defKey = dispatchTaskAssignRequest.defKey ?: "unknown",
                    nodeKey = dispatchTaskAssignRequest.nodeKey ?: snapshot?.nodeKey ?: "unknown",
                    businessKey = dispatchTaskAssignRequest.businessKey,
                    targetUsername = dispatchTaskAssignRequest.targetUsername,
                    reason = dispatchTaskAssignRequest.reason,
                    actor = ActorSnapshot(username = RegionListController.actor()),
                    parentDecisionId = dispatchTaskAssignRequest.parentDecisionId,
                    triggerType =
                        dispatchTaskAssignRequest.triggerType?.let { DecisionTriggerType.valueOf(it.name) }
                            ?: DecisionTriggerType.MANUAL_TRANSFER,
                ),
            )
        return ResponseEntity.ok(
            DispatchTaskAssignResult(
                decisionId = decisionId,
                taskId = taskId,
                assignee = dispatchTaskAssignRequest.targetUsername,
            ),
        )
    }
}
