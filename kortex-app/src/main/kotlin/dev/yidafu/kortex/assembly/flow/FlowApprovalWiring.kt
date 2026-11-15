package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.api.ApprovalDecisionPort
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.core.kernel.ports.EventPublisherPort
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.WorkOrderApprovalPort
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommand
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/*
 * R11-f 审批桥（切片 D——app 装配层双向桥，流程域核心设计 §2.13；装配后 RuntimePortDefaults
 * absentApprovalPort @ConditionalOnMissingBean 让位）：
 * - 正向（FlowApprovalAdapter）：WorkOrderApprovalPort → 引擎命令（START / RECALL，CommandDispatcher
 *   单写者 I6 无旁路；事务边界 = 调用方建单/WITHDRAW 事务，TransactionExecutor REQUIRED 桥接 I1）；
 * - 反向（ApprovalDecisionBridge + FlowInstanceEventBridge）：实例终态事件命令事务内拦截直调 →
 *   工单状态机迁移（APPROVE/REJECT/WITHDRAW，任务完成时点驱动表单域 §4.1 + §2.13 幂等消费）。
 */

/** 正向桥：审批前置段端口 → 引擎 START / RECALL */
@Component
class FlowApprovalAdapter(
    private val dispatcher: CommandDispatcher,
    private val snapshotApi: FormSnapshotApi,
    private val orderRepo: WorkOrderRepository,
    private val releaseRepo: FlowFormReleaseRepository,
) : WorkOrderApprovalPort {
    private val log = LoggerFactory.getLogger(FlowApprovalAdapter::class.java)

    override fun start(
        businessKey: String,
        formKey: String,
        formVersion: Int,
    ) {
        // defKey = 审批键（publishConfig.approvalKey 声明值——流程定义键）；声明缺位 = fail-fast
        // 阻塞建单（审批绑定指向缺失属配置错误，不静默跳过审批）；审批定义缺位 = 引擎 40412 透出
        val defKey =
            snapshotApi
                .publishedSnapshot(formKey)
                .publishConfig
                .approvalKey
                ?.takeIf { it.isNotBlank() }
                ?: throw KortexException(FlowErrorCodes.DEF_NOT_FOUND, "审批绑定声明缺失（publishConfig.approvalKey）：$formKey")
        dispatcher.dispatch(
            FlowCommand.Start(
                businessKey = businessKey,
                defKey = defKey,
                actor = initiatorOf(businessKey),
                releaseId = releaseIdOf(formKey, defKey),
            ),
        )
    }

    /**
     * 联合发布钉版解析（R15-6 §9.2——本点位是唯一同时握有 formKey + defKey 的装配点，故解析在此而非
     * 内核 StartHandler：内核零台账依赖保持纯函数纪律）。查无 = null 诚实可空：独立表单 / 纯审批流程 /
     * 存量定义无联合发布基线均属合法形态，fail-fast 会打死既有全链。
     */
    private fun releaseIdOf(
        formKey: String,
        defKey: String,
    ): String? = releaseRepo.findLatestByFormAndProcess(formKey, defKey)?.releaseId

    override fun withdraw(businessKey: String) {
        runCatching {
            dispatcher.dispatch(
                FlowCommand.Recall(
                    businessKey = businessKey,
                    comment = WITHDRAW_COMMENT,
                    actor = initiatorOf(businessKey),
                ),
            )
        }.onFailure { ex ->
            // 实例缺席 / 已终态 / 撤回未开放 = 幂等出口（审批未启动或已终局的历史单据 WITHDRAW 空转）
            log.info("flow approval withdraw no-op: businessKey={} reason={}", businessKey, ex.message)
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

    /** 申请人 = 工单 startedBy（建单命令发起人——RECALL 发起人守卫同源） */
    private fun initiatorOf(businessKey: String): String = orderRepo.findByBusinessKey(businessKey)?.startedBy ?: businessKey

    companion object {
        const val WITHDRAW_COMMENT = "申请人撤回（审批桥 WITHDRAW 联动）"
    }
}

/** 反向桥：实例终态决策 → 工单状态机命令（同事务 REQUIRED——非法迁移 40901 幂等收口） */
@Component
class ApprovalDecisionBridge(
    // @Lazy 断环：WorkOrderCommandService → approvalPort(FlowApprovalAdapter) → dispatcher →
    // eventBridge → 本桥 → WorkOrderCommandService 构造环——决议桥在命令执行期（运行时）才触达
    // 工单命令服务，代理延迟解析语义无损
    @org.springframework.context.annotation.Lazy private val workOrderCommands: WorkOrderCommandService,
) : ApprovalDecisionPort {
    private val log = LoggerFactory.getLogger(ApprovalDecisionBridge::class.java)

    override fun onApproved(
        businessKey: String,
        actor: String,
    ) {
        execute(businessKey, actor, WoAction.APPROVE, null)
    }

    override fun onRejected(
        businessKey: String,
        actor: String,
        comment: String?,
    ) {
        execute(businessKey, actor, WoAction.REJECT, comment ?: "审批驳回")
    }

    override fun onWithdrawn(
        businessKey: String,
        actor: String,
    ) {
        execute(businessKey, actor, WoAction.WITHDRAW, null)
    }

    private fun execute(
        businessKey: String,
        actor: String,
        action: WoAction,
        reason: String?,
    ) {
        runCatching {
            workOrderCommands.execute(
                WorkOrderCommand(
                    businessKey = businessKey,
                    action = action,
                    actor = ActorInfo(actor),
                    reason = reason,
                ),
            )
        }.onSuccess { result ->
            log.info("approval decision applied: businessKey={} {} -> {}", businessKey, result.fromStatus, result.toStatus)
            // 审批通过 → 自动派单补位（approvalBound 建单跳过面；分派异常吸收——PRD 硬约束 3）
            if (action == WoAction.APPROVE) dispatchQuietly(businessKey, actor)
        }.onFailure { ex ->
            if (ex is KortexException && ex.errorCode.code == 40901) {
                // 迁移表外（终态重入/状态漂移）= 幂等出口（§2.13「幂等消费并转一次迁移」）
                log.info("approval decision idempotent skip: businessKey={} action={}", businessKey, action)
                return
            }
            throw ex
        }
    }

    private fun dispatchQuietly(
        businessKey: String,
        actor: String,
    ) {
        runCatching {
            workOrderCommands.dispatchForWorkOrder(
                WorkOrderCommand(
                    businessKey = businessKey,
                    action = WoAction.DISPATCH,
                    actor = ActorInfo(actor),
                ),
            )
        }.onFailure { log.info("post-approval dispatch degraded: businessKey={} reason={}", businessKey, it.message) }
    }
}

/** 实例终态事件拦截桥（EventPublisherPort 装配实现——outbox 归一 + 反向接线单点；事务内直调） */
class FlowInstanceEventBridge(
    private val outbox: OutboxPublisher,
    private val store: ExecutionStore,
    private val orderRepo: WorkOrderRepository,
    private val decisions: ApprovalDecisionPort,
) : EventPublisherPort {
    private val log = LoggerFactory.getLogger(FlowInstanceEventBridge::class.java)

    override fun publish(event: KEvent) {
        // ① outbox 归一（同事务 INSERT kx_outbox_event——事务外投递归平台 N1）
        outbox.publish(event)
        // ② 实例终态拦截（命令事务内同事务驱动工单迁移——任务完成时点驱动 §4.1 / §2.13）
        when (event.eventType) {
            dev.yidafu.kortex.flow.core.kernel.FlowEventTypes.INSTANCE_COMPLETED,
            dev.yidafu.kortex.flow.core.kernel.FlowEventTypes.INSTANCE_TERMINATED,
            -> resolve(event)

            dev.yidafu.kortex.flow.core.kernel.FlowEventTypes.INSTANCE_RECALLED ->
                decisions.onWithdrawn(event.scope.businessKey.orEmpty(), initiatorOf(event))

            else -> Unit
        }
    }

    private fun resolve(event: KEvent) {
        val businessKey = event.scope.businessKey.orEmpty()
        val snapshot =
            store.loadInstance(businessKey) ?: run {
                log.warn("instance terminal event without snapshot: businessKey={}", businessKey)
                return
            }
        val rejected = snapshot.tasks.any { it.vote == Vote.REJECT }
        val actor = snapshot.tasks.lastOrNull { it.vote != null }?.assignee ?: initiatorOf(event)
        if (rejected) {
            decisions.onRejected(businessKey, actor, snapshot.tasks.firstOrNull { it.vote == Vote.REJECT }?.comment)
        } else {
            decisions.onApproved(businessKey, actor)
        }
    }

    private fun initiatorOf(event: KEvent): String = orderRepo.findByBusinessKey(event.scope.businessKey.orEmpty())?.startedBy ?: "sys:flow"
}
