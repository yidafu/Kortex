package dev.yidafu.kortex.runtime.formdata.core.query

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.api.FlowViewResolutionApi
import dev.yidafu.kortex.flow.api.TaskViewRef
import dev.yidafu.kortex.flow.api.ViewBaseline
import dev.yidafu.kortex.runtime.api.FlowExecutionApi
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.SlaDocumentProjection
import dev.yidafu.kortex.runtime.api.SlaProjectionPort
import dev.yidafu.kortex.runtime.formdata.core.extension.parseApprovers
import dev.yidafu.kortex.runtime.formdata.core.workorder.GateService
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderStateMachine
import dev.yidafu.kortex.runtime.formdata.domain.repository.ExtensionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.FormDataVersionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.ExtensionRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 详情一次聚合（装配表 / 拼装序——顺序装配单 readOnly 事务；
 * 原仓 DetailAggregator 去流程化改造承接）：
 * order 首查（40490 即终止——防枚举与不存在同码）→ formData（E3 路由：接管路径异常原样透出不回落；
 * 默认组装失败 runCatching 段 null + warn 带栈；docVersion 携带 = 快照读不走接管）→ renderPackage
 * （解耦各自降级）→ deadline（投影端口缺位降级）→ operations（三键 guard 实时）→ flow（可选段，
 * 端口缺位/异常/无实例 = 段省略）。timeline/字段变更/消息/分派四 tab 不经聚合（前端直调各域端点）。
 */

@Service
@Suppress("LongParameterList") // 详情六段装配面：段供给 bean 注入（仓×3 + 快照 + 读编排 + 渲染段）+ 两可选端口——参数对象化只切装配边界不降耦合
class DocumentDetailAggregator(
    private val orderRepo: WorkOrderRepository,
    private val versionRepo: FormDataVersionRepository,
    private val extensionRepo: ExtensionRepository,
    private val snapshotApi: FormSnapshotApi,
    private val queryService: DocumentQueryService,
    private val renderBuilder: RenderDataSegmentBuilder,
    @Autowired(required = false) private val slaPort: SlaProjectionPort? = null,
    @Autowired(required = false) private val flowApi: FlowExecutionApi? = null,
    @Autowired(required = false) private val flowViewApi: FlowViewResolutionApi? = null,
    private val gateService: GateService,
) {
    private val log = LoggerFactory.getLogger(DocumentDetailAggregator::class.java)

    /**
     * 详情聚合（拼装序单点；[docVersion] 携带 = HISTORY 快照读）。
     *
     * R15-6：[viewMode] 显式视角（START/TASK/HISTORY，缺省按 docVersion 推断既有 EDIT/HISTORY）；
     * [taskId] = 任务锚（TASK 视角按任务反查节点绑定；缺省由流程侧解析当前待办）。视角为 TASK 时
     * 结构段按节点绑定块裁剪；流程端口缺位 / 解析失败 = 裁剪零执行 + renderPackage.degraded（如实降级）。
     */
    @Transactional(readOnly = true)
    fun aggregate(
        businessKey: String,
        docVersion: Int?,
        actor: String,
        viewMode: String? = null,
        taskId: Long? = null,
    ): DetailAggregate {
        val order = orderRepo.requireByBusinessKey(businessKey) // 首查失败即终止（order 行）
        val history = docVersion != null
        val coreMode = viewModeOf(viewMode, history)
        val formData = formDataOf(order, docVersion, actor)
        val snapshot = snapshotApi.snapshotOf(businessKey)
        val projection = projectionOf(businessKey, actor, viewMode, taskId)
        val renderPackage =
            runCatching {
                renderBuilder
                    .build(snapshot, order, formData ?: JsonObject(emptyMap()), actor, coreMode, projection)
                    // 裁剪诉求（START/TASK）但投影缺席 = 流程端口缺位 / 解析失败 —— 如实降级标记
                    .let { if (coreMode != RenderDataSegmentBuilder.ViewMode.EDIT && projection == null) it.copy(degraded = true) else it }
            }.onFailure { log.warn("renderPackage 装配失败降级段 null businessKey={}", businessKey, it) }
                .getOrNull()
        val pending = extensionRepo.findPendingByBusinessKey(businessKey)
        val sla = slaProjectionOf(businessKey)
        return DetailAggregate(
            order = order,
            formData = formData,
            renderPackage = renderPackage,
            deadline =
                DeadlineData(
                    deadlineAt = order.deadlineAt,
                    sla = sla.projection?.let { SlaData(it.conclusion, it.escalated) },
                    pendingExtension = pendingExtensionOf(pending),
                    degraded = sla.degraded,
                ),
            operations = operationsOf(order, pending, actor),
            flow = flowSegmentOf(businessKey),
            gates = gatesSegmentOf(businessKey),
            slaDegraded = sla.degraded,
        )
    }

    /** formData 段（接管路径透出不回落；默认组装失败降级 null 可渲染）*/
    private fun formDataOf(
        order: WorkOrderRow,
        docVersion: Int?,
        actor: String,
    ): JsonObject? =
        if (docVersion != null) {
            versionRepo.findByBusinessKeyAndVersion(order.businessKey, docVersion)?.payload as? JsonObject
                ?: throw KortexException(ErrorCodes.WO_NOT_FOUND, "版本快照不存在：${order.businessKey}@$docVersion")
        } else {
            val readKey = snapshotApi.snapshotOf(order.businessKey).publishConfig.dataReadKey
            if (readKey != null) {
                // E3 接管路径：未备案 40959 / handler 异常原样透出不回落（表单域逐条承接）
                queryService.readTreeOf(order, actor)
            } else {
                runCatching { queryService.readTreeOf(order, actor) }
                    .onFailure { log.warn("formData 默认组装失败降级段 null businessKey={}", order.businessKey, it) }
                    .getOrNull()
            }
        }

    /** SLA 投影批装（单键页内批装同形；端口缺位/异常 = degraded + 不造值） */
    private fun slaProjectionOf(businessKey: String): SlaResolution {
        val port = slaPort
        if (port == null) return SlaResolution(null, true)
        val projection =
            runCatching { port.projectionsOf(listOf(businessKey))[businessKey] }.fold(
                onSuccess = { it },
                onFailure = {
                    log.warn("SLA 投影读取失败降级 businessKey={}：{}", businessKey, it.message)
                    null
                },
            )
        return SlaResolution(projection, projection == null)
    }

    /** 在途延期摘要（PENDING 一条——全量历史 = extensions 端点族单拉） */
    private fun pendingExtensionOf(pending: ExtensionRow?) =
        pending?.let {
            PendingExtensionData(
                appliedBy = it.applicant,
                appliedAt = it.createTime,
                proposedUntil = it.requestedDeadlineAt,
                reason = it.reason,
            )
        }

    /** operations 三键守卫（update 最小自持判定〔E8 收口挂账〕/ apply 两判据自持 / decide 固化审批人含我）。
     * 终态归零修正（WB5 操作批实证）：终态出边零（WorkOrderStateMachine.isTerminal——CLOSED/CANCELLED
     * 无 from 行），update/apply 双键随终态归零——呈现面不得为终态单据亮操作位 */
    private fun operationsOf(
        order: WorkOrderRow,
        pending: ExtensionRow?,
        actor: String,
    ): OperationsData {
        val inFlight = !WorkOrderStateMachine.isTerminal(WoState.valueOf(order.status))
        val update = inFlight && (actor == order.handlerActor || actor == order.startedBy)
        val apply = inFlight && order.deadlineAt != null && pending == null
        val decide = pending != null && actor in parseApprovers(pending.resolvedApprovers)
        return OperationsData(update, apply, decide)
    }

    /** flow 段（可选——端口缺位/异常/无实例 = null 段省略；runCatching 语义不阻断聚合） */
    private fun flowSegmentOf(businessKey: String): FlowData? =
        flowApi
            ?.let { api ->
                runCatching { api.resolveProgress(businessKey) }
                    .onFailure { log.warn("flow 段读取失败降级 null businessKey={}：{}", businessKey, it.message) }
                    .getOrNull()
            }?.let { progress ->
                FlowData(
                    instanceState = progress.instanceState,
                    defKey = progress.defKey,
                    defName = progress.defName,
                    activities =
                        progress.activities.map {
                            FlowActivityData(nodeName = it.nodeName, state = it.state, assignee = it.assignee)
                        },
                )
            }

    private fun viewModeOf(
        raw: String?,
        history: Boolean,
    ): RenderDataSegmentBuilder.ViewMode =
        when (raw) {
            VIEW_START -> RenderDataSegmentBuilder.ViewMode.START

            VIEW_TASK -> RenderDataSegmentBuilder.ViewMode.TASK

            VIEW_HISTORY -> RenderDataSegmentBuilder.ViewMode.HISTORY

            // 缺省/未知词 = 既有推断（docVersion 携带 = 快照读 HISTORY，否则 EDIT）
            else -> if (history) RenderDataSegmentBuilder.ViewMode.HISTORY else RenderDataSegmentBuilder.ViewMode.EDIT
        }

    /**
     * 块级投影（R15-6 ——流程域节点视图解析；端口缺位 / 解析异常 / 无 rel = null 裁剪零执行，
     * 详情端点不因流程域缺席而失败。结构版本行查无的 UNRESOLVABLE 档同样不裁剪——
     * 空块集在这里意味着「无从判定」，不是「什么都不给看」，据其裁剪会把详情裁成空表单）。
     */
    private fun projectionOf(
        businessKey: String,
        actor: String,
        viewMode: String?,
        taskId: Long?,
    ): RenderDataSegmentBuilder.BlockProjection? {
        if (viewMode != VIEW_START && viewMode != VIEW_TASK) return null
        val api = flowViewApi ?: return null
        val view =
            runCatching {
                api.resolve(
                    TaskViewRef(
                        businessKey = businessKey,
                        taskId = taskId,
                        actor = actor,
                        viewMode = viewMode,
                    ),
                )
            }.onFailure { log.warn("节点视图解析失败降级不裁剪 businessKey={}", businessKey, it) }
                .getOrNull() ?: return null
        if (view.baseline == ViewBaseline.UNRESOLVABLE) {
            log.warn(
                "节点视图结构不可解析（表单版本快照行查无）降级不裁剪 businessKey={} formKey={} formVersion={}",
                businessKey,
                view.formKey,
                view.formVersion,
            )
            return null
        }
        return RenderDataSegmentBuilder.BlockProjection(view.displayBlocks, view.editableBlocks)
    }

    /** 闸位段（读失败降级 null 如实呈现）*/
    private fun gatesSegmentOf(businessKey: String): List<GateData>? =
        runCatching { gateService.listGates(businessKey) }
            .onFailure { log.warn("gates 段装配失败降级 null businessKey={}", businessKey, it) }
            .getOrNull()
            ?.map {
                GateData(
                    gateId = it.id,
                    gate = it.gate.name,
                    defKey = it.defKey,
                    approvalInstanceId = it.approvalInstanceId,
                    submitDocVersion = it.submitDocVersion,
                    status = it.status.name,
                    decidedBy = it.decidedBy,
                    decidedAt = it.decidedAt,
                    comment = it.comment,
                )
            }

    private companion object {
        const val VIEW_START = "START"
        const val VIEW_TASK = "TASK"
        const val VIEW_HISTORY = "HISTORY"
    }

    /** 详情聚合 core 载体（web 层 FormDataDetail wire 投影源；段语义见装配表）*/
    data class DetailAggregate(
        val order: WorkOrderRow,
        val formData: JsonObject?,
        val renderPackage: RenderDataSegmentBuilder.RenderPackageData?,
        val deadline: DeadlineData,
        val operations: OperationsData,
        val flow: FlowData?,
        val gates: List<GateData>?,
        val slaDegraded: Boolean,
    )

    /** 闸位段成员（GateView wire 投影源）*/
    data class GateData(
        val gateId: String,
        val gate: String,
        val defKey: String,
        val approvalInstanceId: String,
        val submitDocVersion: Int,
        val status: String,
        val decidedBy: String?,
        val decidedAt: OffsetDateTime?,
        val comment: String?,
    )

    data class DeadlineData(
        val deadlineAt: OffsetDateTime?,
        val sla: SlaData?,
        val pendingExtension: PendingExtensionData?,
        val degraded: Boolean,
    )

    data class SlaData(
        val conclusion: String?,
        val escalated: Boolean,
    )

    data class PendingExtensionData(
        val appliedBy: String,
        val appliedAt: OffsetDateTime,
        val proposedUntil: OffsetDateTime,
        val reason: String,
    )

    data class OperationsData(
        val update: Boolean,
        val extensionApply: Boolean,
        val extensionDecide: Boolean,
    )

    data class FlowData(
        val instanceState: String,
        val defKey: String?,
        val defName: String?,
        val activities: List<FlowActivityData>,
    )

    data class FlowActivityData(
        val nodeName: String?,
        val state: String?,
        val assignee: String?,
    )

    private data class SlaResolution(
        val projection: SlaDocumentProjection?,
        val degraded: Boolean,
    )
}
