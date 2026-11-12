package dev.yidafu.kortex.dispatch.pipeline.web

import dev.yidafu.kortex.dispatch.api.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchPort
import dev.yidafu.kortex.dispatch.api.model.DispatchResolveRequest
import dev.yidafu.kortex.dispatch.api.model.DispatchResolveResult
import dev.yidafu.kortex.dispatch.api.rest.DispatchPipelineApi as DispatchPipelineRestApi
import dev.yidafu.kortex.dispatch.geo.web.RegionListController
import kotlinx.serialization.json.JsonObject
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 分派解析通用入口 HTTP 镜像（§7-4 已裁定随 D2 落码增补——/dispatch/resolve）：触发方编排层
 * 组装 DispatchTrigger 直调的联调/通用通道；工单域走进程内 WorkOrderDispatchPort。决策行照写。
 */

@RestController
class DispatchResolveController(
    private val workOrderDispatchPort: WorkOrderDispatchPort,
) : DispatchPipelineRestApi {
    override fun resolveDispatch(dispatchResolveRequest: DispatchResolveRequest): ResponseEntity<DispatchResolveResult> {
        val trigger =
            DispatchTrigger(
                triggerType = DispatchTriggerType.valueOf(dispatchResolveRequest.triggerType.name),
                defKey = "adhoc",
                instanceId = dispatchResolveRequest.businessKey ?: "adhoc-${System.nanoTime()}",
                nodeKey = "adhoc",
                businessKey = dispatchResolveRequest.businessKey,
                role = DispatchRole.HANDLER,
                initiator = ActorSnapshot(username = RegionListController.actor()),
                ruleKeys = dispatchResolveRequest.ruleKeys.orEmpty(),
                ruleInputs = (dispatchResolveRequest.variables as? JsonObject) ?: JsonObject(emptyMap()),
                coordinate =
                    dispatchResolveRequest.coordinate?.let { c ->
                        GeoPoint(lon = c.longitude ?: 0.0, lat = c.latitude ?: 0.0)
                    },
            )
        val outcome = workOrderDispatchPort.resolveForWorkOrder(trigger)
        return ResponseEntity.ok(
            DispatchResolveResult(
                decisionId = outcome.decisionId ?: 0,
                degraded = outcome.degraded,
                assigneeKey = outcome.assigneeKey,
                poolKey = outcome.poolKey,
                candidates = outcome.candidates.map { it.username },
                fallbackLevel =
                    outcome.fallbackLevel?.let { level ->
                        DispatchResolveResult.FallbackLevel.entries.firstOrNull { it.value == level }
                    },
                fallbackReason = null,
            ),
        )
    }
}
