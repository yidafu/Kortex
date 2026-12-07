package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.api.DispatchPipelineApi
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchOutcome
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchPort
import dev.yidafu.kortex.dispatch.geo.core.GeoMatcher
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionOrgMappingRepository
import dev.yidafu.kortex.dispatch.geo.domain.table.MappingTargetType
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionType
import org.springframework.stereotype.Component

/*
 * R11 工单族出口（§2.4.8⑦；表单域 §4.11.6 契约——WorkOrderDispatchPort 本域实现）：
 * resolveForWorkOrder = resolve 复用（步骤 1–8 与 ⑥b 决策行照写；WO 族 ⑥a 任务写回不发生）
 * + poolKey 派生。池行存在性核对通道起步 = 免核（§7-16 待裁定——本域只读不写 kx_wo_pool，
 * 存在性核对随裁定接入）；池成员派生仅 ORG/ROLE/SKILL 三轴（表单域 §4.11.6）——网格员
 * 主形态 = 组织的根因（§2.4.4）。
 */

@Component
class WorkOrderDispatchAdapter(
    private val facade: DispatchPipelineApi,
    private val geoMatcher: GeoMatcher,
    private val mappingRepository: RegionOrgMappingRepository,
    private val transactions: dev.yidafu.kortex.dispatch.infra.DispatchTransactions,
) : WorkOrderDispatchPort {
    override fun resolveForWorkOrder(trigger: DispatchTrigger): WorkOrderDispatchOutcome {
        val outcome = facade.resolve(trigger)
        return WorkOrderDispatchOutcome(
            decisionId = outcome.decisionId,
            // 唯一候选 = 指派形态（「处置人唯一时派单即接单」的业务前提，60100 §一.3）；
            // 多候选 = 认领模型，保持空 assignee 落池待抢单（§2.4-4）。
            assigneeKey = outcome.candidates.singleOrNull()?.username,
            poolKey = derivePoolKey(outcome.matchedRegionKey, outcome.gridMode),
            candidates = outcome.candidates,
            degraded = outcome.abnormal != null,
            fallbackLevel = outcome.fallbackLevel,
        )
    }

    /** poolKey 派生：命中网格（GRID_MEMBER 缺省）= 网格映射首个组织型目标；DISTRICT_CREW = 片区映射 */
    internal fun derivePoolKey(
        matchedRegionKey: String?,
        gridMode: String?,
    ): String? {
        if (matchedRegionKey == null) return null // 网格未命中（非 geo 规则/非 GRID 命中）= 无池派生
        val scopeKey =
            if (gridMode == null || gridMode == GRID_MEMBER) {
                matchedRegionKey // 命中网格键（GRID 步骤已保证 GRID 型命中）
            } else {
                geoMatcher.nearestAncestorOfType(matchedRegionKey, RegionType.JURISDICTION.name)?.regionKey ?: return null
            }
        return transactions
            .readOnly { mappingRepository.findByRegion(scopeKey) }
            .firstOrNull { it.targetType == MappingTargetType.ORG || it.targetType == MappingTargetType.CREW }
            ?.targetKey // 首个组织型目标——池键 = 组织键（PERSON 无派生池，个例）
    }

    companion object {
        const val GRID_MEMBER = "GRID_MEMBER"
    }
}
