package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.api.ApprovalDecisionPort
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceSnapshot
import dev.yidafu.kortex.flow.core.kernel.ports.EventPublisherPort
import dev.yidafu.kortex.flow.core.kernel.ports.TaskFormHook
import dev.yidafu.kortex.flow.core.kernel.ports.TaskHookContext
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.GateStartApproval
import dev.yidafu.kortex.runtime.api.WorkOrderApprovalPort
import dev.yidafu.kortex.runtime.formdata.core.workorder.GateService
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/*
 * 审批闸装配桥（切片 D R11-f 基础上闸位化泛化，P0-1 批）：
 * - 正向（FlowApprovalAdapter）：WorkOrderApprovalPort → 引擎命令（START / RECALL，CommandDispatcher
 *   单写者 I6 无旁路；事务边界 = 调用方闸位编排事务，TransactionExecutor REQUIRED 桥接 I1）。
 *   defKey 解析职责上收 runtime GateService（声明键由调用方解析后传入）——适配器退**纯转发**
 *   engineKey 即引擎 businessKey（PRE = 工单 businessKey / 中后置
 *   `G::{gateId}` 合成键，多闸位并存合法）。
 * - 反向（FlowInstanceEventBridge → ApprovalDecisionPort = runtime GateService 实现）：实例终态
 *   事件命令事务内拦截直调 → 闸位行反查（approvalInstanceId）→ 结论映射总表路由；查无闸位行 =
 *   非闸位实例直连路径（既有 flow-forms 独立实例零回归）。旧 ApprovalDecisionBridge 随闸位化退役
 *   （结论路由唯一消费点 = GateService）。
 * - seed（GateTaskSeedHook）：R12-c E18 onTaskCreated——闸位行反查引擎键产 seed_json
 *   （businessKey/gate/gateId/submitDocVersion/defKey），审批任务呈现三读组合源。
 */

/** 正向桥：闸位审批端口 → 引擎 START / RECALL（纯转发——defKey/engineKey 由调用方 GateService 固化） */
@Component
class FlowApprovalAdapter(
    private val dispatcher: CommandDispatcher,
    private val releaseRepo: FlowFormReleaseRepository,
    private val orders: WorkOrderRepository,
) : WorkOrderApprovalPort {
    private val log = LoggerFactory.getLogger(FlowApprovalAdapter::class.java)

    override fun start(request: GateStartApproval) {
        // 审批定义缺位 = 引擎 40412 透出（声明键存在性已在发布校验 #20 Check20GateKeys 拦截——运行期
        // 缺位属定义被挂起/删除的漂移态，不静默跳过审批）
        dispatcher.dispatch(
            FlowCommand.Start(
                businessKey = request.engineKey,
                defKey = request.defKey,
                actor = request.initiator,
                releaseId = releaseIdOf(request),
            ),
        )
    }

    /**
     * 建单期联合发布钉版解析（R15-6——本点位是唯一同时握有 formKey + defKey 的装配点，故解析在此而非
     * 内核 StartHandler：内核零台账依赖保持纯函数纪律）。查无 = null 诚实可空：独立表单 / 纯审批流程 /
     * 存量定义无联合发布基线均属合法形态，fail-fast 会打死既有全链。
     */
    override fun releaseIdForNewOrder(
        formKey: String,
        defKey: String?,
    ): String? = defKey?.let { releaseRepo.findLatestByFormAndProcess(formKey, it)?.releaseId }

    /**
     * 闸位发起取版（一单一定案）：优先用工单行建单期落的钉版，中后置闸与前置闸因此同版——否则建单之后
     * 再发一次联合发布，同一张单的前后闸位就会读两套节点视图 / 两套字段权限。工单行查无或列为空
     * （存量单、非联合发布表单、直连 flow-forms 独立实例）= 回落最新发布，既有语义零回归。
     */
    private fun releaseIdOf(request: GateStartApproval): String? =
        orders.findByBusinessKey(request.businessKey)?.flowReleaseId
            ?: releaseIdForNewOrder(request.formKey, request.defKey)

    override fun withdrawGate(
        approvalInstanceId: String,
        actor: String,
    ) {
        runCatching {
            dispatcher.dispatch(
                FlowCommand.Recall(
                    businessKey = approvalInstanceId,
                    comment = WITHDRAW_COMMENT,
                    actor = actor,
                ),
            )
        }.onFailure { ex ->
            // 实例缺席 / 已终态 / 撤回未开放 = 幂等出口（审批未启动或已终局的历史单据 WITHDRAW 空转）
            log.info("flow approval withdraw no-op: approvalInstanceId={} reason={}", approvalInstanceId, ex.message)
            if (ex is KortexException &&
                ex.errorCode.code !in
                setOf(
                    FlowErrorCodes.INSTANCE_NOT_FOUND.code,
                    FlowErrorCodes.OPERATION_NOT_ALLOWED.code,
                )
            ) {
                throw ex
            }
        }
    }

    companion object {
        const val WITHDRAW_COMMENT = "申请人撤回（审批桥 WITHDRAW 联动）"
    }
}

/** 实例终态事件拦截桥（EventPublisherPort 装配实现——outbox 归一 + 反向接线单点；事务内直调） */
class FlowInstanceEventBridge(
    private val outbox: OutboxPublisher,
    private val store: ExecutionStore,
    private val decisions: ApprovalDecisionPort,
    private val orderRepo: WorkOrderRepository,
) : EventPublisherPort {
    private val log = LoggerFactory.getLogger(FlowInstanceEventBridge::class.java)

    override fun publish(event: KEvent) {
        // ① outbox 归一（同事务 INSERT kx_outbox_event——事务外投递归平台 N1）
        outbox.publish(event)
        // ② 实例终态拦截（命令事务内同事务驱动结论路由——负载实例 id 发射位为反查稳锚；
        // 同 businessKey 多闸位下 businessKey+defKey 反查有歧义——scope.businessKey = 引擎键恒同值兜底）
        val approvalInstanceId = instanceIdOf(event) ?: event.scope.businessKey.orEmpty()
        when (event.eventType) {
            FlowEventTypes.INSTANCE_COMPLETED ->
                resolveCompleted(event, approvalInstanceId)

            // 终止 ≠ 通过：AUTO_REJECT / FORCE_TERMINATE / REJECT·TERMINATE / terminate end 全走本臂。
            // 无 REJECT 票的终止（超时自动驳回、管理员强终）必须映射为驳回，绝不可回落 onApproved——
            // 否则「终止审批实例」会变相放行工单（P0 修复：原实现两事件同臂且只查 REJECT 票）。
            FlowEventTypes.INSTANCE_TERMINATED ->
                resolveTerminated(event, approvalInstanceId)

            FlowEventTypes.INSTANCE_RECALLED ->
                decisions.onWithdrawn(approvalInstanceId, event.scope.businessKey.orEmpty(), initiatorOf(event))

            else -> Unit
        }
    }

    /** 正常收尾只消费内核产出的结论，不从历史任务重新投票。 */
    private fun resolveCompleted(
        event: KEvent,
        approvalInstanceId: String,
    ) {
        val engineKey = event.scope.businessKey.orEmpty()
        val actor = payloadText(event, "decidedBy") ?: initiatorOf(event)
        when (payloadText(event, "approvalConclusion")) {
            "REJECTED" -> decisions.onRejected(approvalInstanceId, engineKey, actor, payloadText(event, "decisionComment"))
            "APPROVED" -> decisions.onApproved(approvalInstanceId, engineKey, actor)
            else -> error("流程完成事件缺少有效审批结论")
        }
    }

    /** 终止态：恒按驳回收口（REJECT 票优先取其意见；无票 = AUTO_REJECT/强终，携带终止原因） */
    private fun resolveTerminated(
        event: KEvent,
        approvalInstanceId: String,
    ) {
        val engineKey = event.scope.businessKey.orEmpty()
        val snapshot = loadSnapshot(engineKey)
        val rejectTask = snapshot?.tasks?.firstOrNull { it.vote == Vote.REJECT }
        val actor =
            rejectTask?.assignee
                ?: snapshot?.tasks?.lastOrNull { it.vote != null }?.assignee
                ?: initiatorOf(event)
        val comment = rejectTask?.comment ?: "审批实例终止（${terminateReasonOf(event)}）"
        decisions.onRejected(approvalInstanceId, engineKey, actor, comment)
    }

    private fun loadSnapshot(engineKey: String): InstanceSnapshot? =
        store.loadInstance(engineKey) ?: run {
            log.warn("instance terminal event without snapshot: engineKey={}", engineKey)
            null
        }

    private fun payloadText(
        event: KEvent,
        key: String,
    ): String? = (event.payload?.get(key) as? JsonPrimitive)?.content

    private fun terminateReasonOf(event: KEvent): String = payloadText(event, "reason") ?: "TERMINATED"

    private fun instanceIdOf(event: KEvent): String? = (event.payload?.get("instanceId") as? JsonPrimitive)?.content

    /** 结论 actor 兜底（无投票任务终态——工单 startedBy 反查 → sys:flow；decided_by 精确值由结论路由承载） */
    private fun initiatorOf(event: KEvent): String = orderRepo.findByBusinessKey(event.scope.businessKey.orEmpty())?.startedBy ?: "sys:flow"
}

/**
 * R12-c E18 任务生命周期钩子（闸位化 seed 供给——：seed = businessKey + gate +
 * submitDocVersion 经 onTaskCreated 落 kx_flow_task.seed_json，任务详情三读组合呈现源；
 * 引擎键反查闸位行，查无 = null 诚实可空〔flow-forms 独立实例零挂点〕）。onTaskSubmit veto 不启用
 * （任务级拦截语义随二开 Plugin 预留）。
 */
@Component
class GateTaskSeedHook(
    private val gates: GateService,
) : TaskFormHook {
    override fun onTaskCreated(ctx: TaskHookContext) = gates.seedOf(ctx.businessKey)
}
