package dev.yidafu.kortex.assembly.sla

import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchOutcome
import dev.yidafu.kortex.dispatch.decision.domain.repository.DispatchDecisionRepository
import dev.yidafu.kortex.flow.domain.table.FlowTaskTable
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchTrigger
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommand
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import dev.yidafu.kortex.sla.api.DocumentDimensions
import dev.yidafu.kortex.sla.api.SlaActionOutcome
import dev.yidafu.kortex.sla.api.SlaDocumentActionPort
import dev.yidafu.kortex.sla.api.SlaDocumentReadPort
import dev.yidafu.kortex.sla.api.TaskQueryPort
import dev.yidafu.kortex.sla.api.TaskRef
import dev.yidafu.kortex.sla.api.UrgeRecipientPort
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/*
 * SLA 域装配桥（app 装配层——8b 批 S3/S4/S6 消费端口生产面；FlowInstanceEventBridge 读域仓 /
 * WorkOrderDispatchBridge 换型桥先例同款）：
 * - SlaDocumentReadAdapter：单据维度读（§7-15 裁定②页内批装 live 现值——startedAt/handler/title/
 *   startedBy；C4 挂账「③B DURATION 分支降级跳过」本批消偿 + 升级链 DOC 轮 dims / 催办守卫锚）
 * - UrgeRecipientAdapter：催办接收人缺省实现（§2.5.4 端口表——分派决策行 final_assignee_keys
 *   回查 + 内置回退工单 handler_actor）
 * - SlaActionBridge：升级链档位单据动作端口（工单族 WO_ESCALATION 执行器命令面——AUTO_ASSIGN
 *   = 管道解析 + 工单执行器 DISPATCH 命令应用；CHANGE_PRIORITY = 执行器非迁移动作直调）
 * - FlowTaskQueryAdapter：任务面查询（④ 段止表兜底活动任务集 + 活体复查；直查 kx_flow_task
 *   ——任务面读原语未在 flow web/api 面暴露，装配层桥接直查注记）
 */

/** 单据维度读生产适配器（kx_work_order 主表批查——R4 权威列集；行缺席 = 不入 map 降级跳过） */
@Component
class SlaDocumentReadAdapter(
    private val orderRepository: WorkOrderRepository,
    transactionManager: PlatformTransactionManager,
) : SlaDocumentReadPort {
    // 仓层查询须在事务上下文内执行（Exposed 无环境事务即抛）——调用方扫描器跑在调度线程，
    // REQUIRED 短读：外层有事务（IT）则加入保同事务语义，无事务则自立短读。
    private val readTx = TransactionTemplate(transactionManager)

    // execute 的 T 非空契约（Spring 7 JSpecify：块结果非空时成功即返回、失败即抛）——无 null 兜底臂
    override fun byBusinessKeys(businessKeys: Collection<String>): Map<String, DocumentDimensions> =
        readTx.execute { _ ->
            orderRepository
                .findByBusinessKeys(businessKeys)
                .associate { it.businessKey to it.toDimensions() }
        }
}

private fun WorkOrderRow.toDimensions(): DocumentDimensions =
    DocumentDimensions(
        startedAt = startedAt.toString(),
        startedBy = startedBy,
        handlerActor = handlerActor,
        title = title,
    )

/**
 * 催办接收人缺省适配器（§2.5.4 端口表 UrgeRecipientPort 缺省实现行）：分派决策行
 * final_assignee_keys 回查（近 5 行最新优先——逗号分隔键集解析）→ 内置回退工单 handler_actor
 * （§2.5.2 异常/空回退内置语义的单据面承接——待签收候选集语义随任务面批）。
 */
@Component
class UrgeRecipientAdapter(
    private val decisionRepository: DispatchDecisionRepository,
    private val orderRepository: WorkOrderRepository,
    transactionManager: PlatformTransactionManager,
) : UrgeRecipientPort {
    // 同 SlaDocumentReadAdapter——决策行 + 工单回查两段裸读须包事务上下文
    private val readTx = TransactionTemplate(transactionManager)

    override fun resolve(businessKey: String): List<String> = readTx.execute { resolveWithinTx(businessKey) }

    private fun resolveWithinTx(businessKey: String): List<String> {
        val resolved = mutableListOf<String>()
        val decisions =
            decisionRepository
                .page(
                    DispatchDecisionRepository.predicateOf(null, null, businessKey, null, null),
                    1,
                    RECENT_DECISIONS,
                ).first
        for (decision in decisions) {
            decision.finalAssigneeKeys
                ?.takeIf { it.isNotBlank() }
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.let(resolved::addAll)
        }
        if (resolved.isNotEmpty()) return resolved.distinct()
        // 内置回退：工单当前处理人（决策行缺席期触达面——通知触达不空）
        orderRepository
            .findByBusinessKey(businessKey)
            ?.handlerActor
            ?.takeIf { it.isNotBlank() }
            ?.let { resolved += it }
        return resolved.distinct()
    }

    companion object {
        private const val RECENT_DECISIONS = 5
    }
}

/**
 * 升级链档位单据动作桥（工单族 WO_ESCALATION——分派域设计「SLA 域直调工单执行器命令 / 端口」行）：
 * AUTO_ASSIGN = WO_ESCALATION 管道解析 → 执行器 DISPATCH 命令应用（手工目标优先形——已签收
 * 守卫在桥内前置：有 handler / 非待派态 = Skipped 不自动改派）；RECALL_REDISPATCH = 管道解析
 * 决策行留痕不落 assignee；CHANGE_PRIORITY = 执行器非迁移动作直调。
 * 管道/执行器异常 = Skipped 收口不向扫描器传播毒化短事务（升级链 FAILED 行由扫描器落）。
 */
@Component
class SlaActionBridge(
    private val orderRepository: WorkOrderRepository,
    private val dispatchPort: WorkOrderDispatchPort,
    private val commandService: WorkOrderCommandService,
    transactionManager: PlatformTransactionManager,
) : SlaDocumentActionPort {
    // 命令面（execute/changePriority）@Transactional 自管事务；此处仅签收守卫的仓层裸读需要事务上下文
    private val readTx = TransactionTemplate(transactionManager)

    override fun autoAssign(
        businessKey: String,
        actor: String,
    ): SlaActionOutcome =
        runCatching {
            val order =
                readTx.execute { orderRepository.findByBusinessKey(businessKey) }
                    ?: return SlaActionOutcome.Skipped("单据不存在")
            if (order.handlerActor != null || order.status != PENDING_DISPATCH) {
                return SlaActionOutcome.Skipped("已签收不自动改派（status=${order.status}）")
            }
            val resolved = resolveForEscalation(order, actor)
            val candidate = resolved.candidates.firstOrNull()
            if (candidate == null) {
                return SlaActionOutcome.Success(emptyList(), "未分配进池（管道空结果不落 assignee）")
            }
            val result =
                commandService.execute(
                    WorkOrderCommand(
                        businessKey = businessKey,
                        action = WoAction.DISPATCH,
                        actor = ActorInfo(username = actor),
                        targetHandlerActor = candidate.username,
                    ),
                )
            SlaActionOutcome.Success(listOfNotNull(result.assigneeKey), "执行器 DISPATCH 应用（decisionId=${result.decisionId}）")
        }.getOrElse { SlaActionOutcome.Skipped("AUTO_ASSIGN 失败收口：${it.message?.take(200)}") }

    override fun recallRedispatch(
        businessKey: String,
        actor: String,
    ): SlaActionOutcome =
        runCatching {
            val order =
                readTx.execute { orderRepository.findByBusinessKey(businessKey) }
                    ?: return SlaActionOutcome.Skipped("单据不存在")
            val resolved = resolveForEscalation(order, actor)
            // 重走管道刷新候选（决策行由管道留痕），不落 assignee
            SlaActionOutcome.Success(resolved.candidates.map { it.username }, "候选刷新（不落 assignee）")
        }.getOrElse { SlaActionOutcome.Skipped("RECALL_REDISPATCH 失败收口：${it.message?.take(200)}") }

    override fun changePriority(
        businessKey: String,
        priority: String,
        actor: String,
    ): SlaActionOutcome =
        runCatching {
            commandService.changePriority(businessKey, priority, ActorInfo(username = actor))
            SlaActionOutcome.Success(emptyList(), "priority=$priority")
        }.getOrElse { SlaActionOutcome.Skipped("CHANGE_PRIORITY 失败：${it.message?.take(200)}") }

    /** WO_ESCALATION 管道解析（触发直带——分派域 v0.23 formSnapshot 直带语义零 FormDataPort 调用） */
    private fun resolveForEscalation(
        order: WorkOrderRow,
        actor: String,
    ): WorkOrderDispatchOutcome =
        dispatchPort.resolveForWorkOrder(
            WorkOrderDispatchTrigger(
                triggerType = DispatchTriggerType.WO_ESCALATION,
                businessKey = order.businessKey,
                formKey = order.formKey,
                woTypeCode = order.woTypeCode,
                actor = actor,
            ),
        )

    private companion object {
        /** 待派态词值（已签收守卫——PENDING_ACCEPT/PROCESSING 均视为已签收） */
        const val PENDING_DISPATCH = "PENDING_DISPATCH"
    }
}

/** 任务面查询生产适配器（kx_flow_task 活动集 = state ∈ {CREATED, CLAIMED}——止表兜底差集源） */
@Component
class FlowTaskQueryAdapter(
    transactionManager: PlatformTransactionManager,
) : TaskQueryPort {
    // 直查 kx_flow_task 裸 DSL——扫描器调度线程无环境事务，REQUIRED 短读同前三适配器口径
    private val readTx = TransactionTemplate(transactionManager)

    override fun activeTasks(
        page: Int,
        size: Int,
    ): List<String> =
        readTx.execute { _ ->
            FlowTaskTable
                .selectAll()
                .where { FlowTaskTable.state inList ACTIVE_STATES }
                .orderBy(FlowTaskTable.id to SortOrder.ASC)
                .limit(size)
                .offset(((page - 1).coerceAtLeast(0)).toLong() * size)
                .map { it[FlowTaskTable.id].toString() }
        }

    override fun getTask(taskId: String): TaskRef? {
        val id = taskId.toLongOrNull() ?: return null
        // 块结果可空（任务未命中）→ execute T 即可空，直返不设兜底臂
        return readTx.execute { _ ->
            FlowTaskTable
                .selectAll()
                .where { FlowTaskTable.id eq id }
                .firstOrNull()
                ?.let { TaskRef(taskId = it[FlowTaskTable.id].toString(), assignee = it[FlowTaskTable.assignee]) }
        }
    }

    private companion object {
        /** 活动状态集（CREATED 待签收 / CLAIMED 已签收处理中——终态族出窗） */
        val ACTIVE_STATES = listOf("CREATED", "CLAIMED")
    }
}
