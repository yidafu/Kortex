package dev.yidafu.kortex.assembly

import dev.yidafu.kortex.dispatch.api.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchOutcome
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchPort as PipelineWorkOrderDispatchPort
import dev.yidafu.kortex.flow.api.FlowDispatchBindingPort
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchTrigger
import dev.yidafu.kortex.runtime.formdata.domain.repository.FormDataVersionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/*
 * 工单族派单端口桥（切片 C9 R11-c 收尾——app 装配层编排）：runtime.api.WorkOrderDispatchPort（工单
 * 执行器消费面，§4.11.6）→ dispatch.api.WorkOrderDispatchPort（分派域 WorkOrderDispatchAdapter
 * 实现——resolve 管道复用 + poolKey 派生）。两侧接口各自钉住消费域触发器形态（模块解耦裁定——
 * runtime 不依赖 dispatch，经本桥在装配层换型），装配后 RuntimePortDefaults 分派 stub
 * @ConditionalOnMissingBean 让位。
 *
 * 换型映射：defKey = formKey（WO 族绑定锚 = 发布快照键）；instanceId = businessKey（工单无流程
 * 实例——单据键即上下文锚，决策行留痕）；nodeKey = "dispatch" 固定语义位（工单无节点——决策行
 * 可读性占位）；有钉版时读取持久化主字段与规则版本，旧单保留调用方直带形态。
 */

@Component
class WorkOrderDispatchBridge(
    private val pipelinePort: PipelineWorkOrderDispatchPort,
    private val bindings: FlowDispatchBindingPort,
    private val snapshots: FormSnapshotApi,
    private val orders: WorkOrderRepository,
    private val versions: FormDataVersionRepository,
    transactionManager: PlatformTransactionManager,
) : WorkOrderDispatchPort {
    private val readTx = TransactionTemplate(transactionManager).apply { isReadOnly = true }
    private val log = LoggerFactory.getLogger(javaClass)

    override fun releaseIdAtCreation(snapshot: PublishedSnapshot): String? =
        snapshot.publishConfig.approvalKey?.let { bindings.workOrderReleaseId(snapshot.formKey, it, snapshot.version) }

    override fun resolveForWorkOrder(trigger: WorkOrderDispatchTrigger): WorkOrderDispatchOutcome {
        val actor = ActorSnapshot(username = trigger.actor)
        val pinned =
            trigger.dispatchReleaseId?.let { releaseId ->
                readTx.execute {
                    val ref = bindings.workOrderRef(releaseId)
                    if (ref == null) {
                        log.warn("Work-order dispatch pin not found: businessKey={} releaseId={}", trigger.businessKey, releaseId)
                        return@execute null
                    }
                    val order = orders.requireByBusinessKey(trigger.businessKey)
                    val snapshot = snapshots.snapshotOf(order.businessKey)
                    val data = versions.findByBusinessKeyAndVersion(order.businessKey, order.docVersion)?.payload as? JsonObject
                    Triple(ref, order, projectInputs(snapshot, order, data))
                }
            }
        val ref = pinned?.first
        val order = pinned?.second
        return pipelinePort.resolveForWorkOrder(
            DispatchTrigger(
                triggerType = trigger.triggerType,
                defKey = trigger.formKey,
                instanceId = trigger.businessKey,
                nodeKey = NODE_KEY_DISPATCH,
                businessKey = trigger.businessKey,
                initiator = order?.let { ActorSnapshot(username = it.startedBy) } ?: actor,
                actor = actor,
                ruleKeys = ref?.let { listOf(it.ruleKey) }.orEmpty(),
                ruleVersionPins = ref?.let { mapOf(it.ruleKey to it.ruleVersion) }.orEmpty(),
                ruleInputs = pinned?.third ?: trigger.ruleInputs,
                coordinate = trigger.coordinate,
                multiPersonStrategyOverride = ref?.multiPersonStrategy?.let { if (it == "RR") "ROUND_ROBIN" else it },
                fallbackChain = ref?.fallbackChain.orEmpty(),
            ),
        )
    }

    private fun projectInputs(
        snapshot: PublishedSnapshot,
        order: WorkOrderRow,
        data: JsonObject?,
    ): JsonObject =
        buildJsonObject {
            for (field in snapshot.fields) {
                if (field.parentFieldKey == null && !field.dataType.equals("subtable", ignoreCase = true)) {
                    data?.get(field.fieldKey)?.let { put(field.fieldKey, it) }
                }
            }
            put("title", order.title?.let(::JsonPrimitive) ?: JsonNull)
            put("priority", order.priority)
            put("deadlineAt", order.deadlineAt?.toString()?.let(::JsonPrimitive) ?: JsonNull)
            put("woTypeCode", order.woTypeCode)
        }

    companion object {
        /** 工单族固定节点语义位（无节点本体——决策行 node_key 留痕占位，DispatchDomainIT 同值） */
        const val NODE_KEY_DISPATCH = "dispatch"
    }
}
