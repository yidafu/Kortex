package dev.yidafu.kortex.dispatch.config.web

import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.api.model.DispatchOutcome
import dev.yidafu.kortex.dispatch.api.model.DispatchRedispatchRequest
import dev.yidafu.kortex.dispatch.api.model.DispatchRedispatchResult
import dev.yidafu.kortex.dispatch.api.model.DispatchRole as WireDispatchRole
import dev.yidafu.kortex.dispatch.api.model.DispatchScoredTarget
import dev.yidafu.kortex.dispatch.api.model.DispatcherTypeStatusResult
import dev.yidafu.kortex.dispatch.api.model.SandboxDryRunRequest
import dev.yidafu.kortex.dispatch.api.model.SandboxReport
import dev.yidafu.kortex.dispatch.api.model.SandboxReportFallback
import dev.yidafu.kortex.dispatch.api.model.UpdateDispatcherTypeStatusRequest
import dev.yidafu.kortex.dispatch.api.rest.DispatchOperationsApi
import dev.yidafu.kortex.dispatch.api.rest.DispatchersApi
import dev.yidafu.kortex.dispatch.config.core.DispatchAdminService
import dev.yidafu.kortex.dispatch.config.core.DispatchSandboxService
import dev.yidafu.kortex.dispatch.config.core.DispatcherStateService
import dev.yidafu.kortex.dispatch.config.core.RedispatchCommand
import dev.yidafu.kortex.dispatch.config.core.SandboxDryRunCommand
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
}

@RestController
class DispatchOperationsController(
    private val sandboxService: DispatchSandboxService,
    private val adminService: DispatchAdminService,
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
}
