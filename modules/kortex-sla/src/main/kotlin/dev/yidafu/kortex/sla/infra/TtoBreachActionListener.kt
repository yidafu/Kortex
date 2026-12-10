package dev.yidafu.kortex.sla.infra

import dev.yidafu.kortex.dispatch.api.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.DispatchPipelineApi
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.sla.clock.domain.repository.TaskDeadlineRepository
import dev.yidafu.kortex.sla.clock.domain.table.TaskDeadlineRow
import dev.yidafu.kortex.sla.core.SlaEvent
import dev.yidafu.kortex.sla.core.SlaEvents
import dev.yidafu.kortex.sla.escalation.core.EscalationActionExecutor
import dev.yidafu.kortex.sla.escalation.domain.repository.EscalationExecutionRepository
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationExecutionRow
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationExecutionStatus
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationObjectType
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant as KxInstant
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/*
 * TTO 越限直接动作监听（infra/TtoBreachActionListener——换轨 KEventSubscriber 为域内
 * 事件监听；F-M08-16/D26②）：sla.tto.breach 事件（扫描④ 段发射，payload 携 policy 的
 * tto_breach_action）按策略越限动作分发——仅 AUTO_ASSIGN / RECALL_REDISPATCH 走程序动作
 * （REMIND/ESCALATION 无程序动作：提醒经预置消息规则投递；升级链由扫描器消费 escalated_at 标记；
 * M07 扫描器不持分派依赖——动作面落本监听）。
 *
 * 消费幂等（评审修复批语义保留）：动作执行与幂等终态行（kx_escalation_execution，同链×任务×
 * TTO 越限×首档 tier_index=0）同一短事务——先查终态行（重投/崩溃重放吸收）再执行后落行；
 * 异常独立支路落 FAILED（非终态——重投面自动重试）。端口缺位 = SKIPPED 落行（域独立运行降级谱）。
 */
@Component
class TtoBreachActionListener(
    private val taskDeadlineRepository: TaskDeadlineRepository,
    private val executionRepository: EscalationExecutionRepository,
    private val pipelineProvider: ObjectProvider<DispatchPipelineApi>,
    private val taskAssignmentProvider: ObjectProvider<TaskAssignmentPort>,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(TtoBreachActionListener::class.java)

    /** 独立短事务（终态检查 + 动作 + 落行三步原子——跨事务 check-then-act 竞态修复语义） */
    private val shortTx =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionTemplate.PROPAGATION_REQUIRES_NEW
        }

    @EventListener
    fun onSlaEvent(event: SlaEvent) {
        if (event.eventType != SlaEvents.TTO_BREACH) return
        val action = (event.payload["action"] as? JsonPrimitive)?.content ?: return
        if (action !in DIRECT_ACTIONS) return
        val taskId = (event.payload["taskId"] as? JsonPrimitive)?.content ?: return
        val businessKey = (event.payload["businessKey"] as? JsonPrimitive)?.content
        try {
            execute(taskId, businessKey, action)
        } catch (ex: Exception) {
            log.warn("TTO 越限直接动作失败（事件面尽力而为，不阻塞扫描轮）taskId={}", taskId, ex)
        }
    }

    private fun execute(
        taskId: String,
        businessKey: String?,
        action: String,
    ) {
        val clockRow = shortTx.execute { taskDeadlineRepository.findByTaskId(taskId) } ?: return // 消亡/未起算 → no-op
        val escalationKey = clockRow.slaKey.ifBlank { ESCALATION_KEY_DIRECT }
        val executedAt = OffsetDateTime.ofInstant(Instant.now(), ZoneOffset.UTC)
        val outcome =
            shortTx.execute {
                // 幂等终态检查与动作执行同一短事务（重投/崩溃重放吸收——同扫描器口径）
                if (executionRepository.latestTerminal(escalationKey, taskId, TTO_DIRECT_TIER_INDEX, null) != null) {
                    return@execute "RACED"
                }
                val outcome =
                    try {
                        runProgramAction(clockRow, taskId, businessKey, action, executedAt)
                    } catch (ex: Exception) {
                        ProgramOutcome.Failed(ex.message ?: ex.javaClass.simpleName)
                    }
                executionRepository.insert(
                    EscalationExecutionRow(
                        id = 0,
                        escalationKey = escalationKey,
                        objectType = EscalationObjectType.TASK,
                        objectKey = taskId,
                        businessKey = businessKey,
                        tierIndex = TTO_DIRECT_TIER_INDEX,
                        triggerType = "TTO_BREACH",
                        action = action,
                        targets = (outcome as? ProgramOutcome.Applied)?.candidates,
                        status =
                            when (outcome) {
                                is ProgramOutcome.Applied -> EscalationExecutionStatus.SUCCESS
                                is ProgramOutcome.Skipped -> EscalationExecutionStatus.SKIPPED
                                is ProgramOutcome.Failed -> EscalationExecutionStatus.FAILED
                            },
                        detail = outcome.detail?.take(500),
                        executedAt = executedAt,
                    ),
                    EscalationActionExecutor.SCANNER_ACTOR,
                )
                outcome.detail ?: "OK"
            }
        when {
            outcome == "RACED" -> log.info("TTO 越限动作幂等跳过（已有终态执行行）taskId={}", taskId)
            else -> log.info("TTO 越限直接动作落行 taskId={} action={} detail={}", taskId, action, outcome)
        }
    }

    /** 程序动作（分派端口缺位 = SKIPPED 降级注记；管道空结果 = SUCCESS 未分配进池——:127-156 行为锚） */
    private fun runProgramAction(
        clockRow: TaskDeadlineRow,
        taskId: String,
        businessKey: String?,
        action: String,
        executedAt: OffsetDateTime,
    ): ProgramOutcome {
        val pipeline = pipelineProvider.ifAvailable ?: return ProgramOutcome.Skipped("分派管道端口缺位（DispatchPipelineApi）")
        val taskAssignment = taskAssignmentProvider.ifAvailable ?: return ProgramOutcome.Skipped("任务写回端口缺位（TaskAssignmentPort）")
        val task = taskAssignment.getTask(taskId) ?: return ProgramOutcome.Skipped("任务已消亡（重放吸收）")
        val trigger =
            DispatchTrigger(
                triggerType = DispatchTriggerType.ESCALATION,
                defKey = clockRow.slaKey,
                instanceId = clockRow.instanceId,
                taskId = taskId,
                nodeKey = clockRow.nodeKey ?: NODE_KEY_DIRECT,
                businessKey = businessKey,
                initiator = ActorSnapshot(username = EscalationActionExecutor.SCANNER_ACTOR),
                actor = ActorSnapshot(username = EscalationActionExecutor.SCANNER_ACTOR),
                dispatchTime = KxInstant.fromEpochMilliseconds(executedAt.toInstant().toEpochMilli()),
            )
        return when (action) {
            "AUTO_ASSIGN" -> {
                if (task.claimed) {
                    ProgramOutcome.Skipped("任务已签收，不自动改派")
                } else {
                    val resolved = pipeline.resolve(trigger)
                    val candidate = resolved.candidates.firstOrNull()
                    if (candidate == null) {
                        ProgramOutcome.Applied(emptyList(), "未分配进池（管道空结果不落 assignee）")
                    } else {
                        taskAssignment.setAssignee(taskId, candidate.username)
                        ProgramOutcome.Applied(listOf(candidate.username), null)
                    }
                }
            }

            "RECALL_REDISPATCH" -> {
                val resolved = pipeline.resolve(trigger)
                // 重走管道刷新候选（不落 assignee）——决策行由管道留痕
                val applied = taskAssignment.addCandidatesIfUnclaimed(taskId, resolved.candidates.map { it.username }, null)
                if (applied) {
                    ProgramOutcome.Applied(resolved.candidates.map { it.username }, "候选刷新（不落 assignee）")
                } else {
                    ProgramOutcome.Skipped("任务已签收（重走管道守卫）")
                }
            }

            else -> {
                ProgramOutcome.Skipped("非程序动作键：$action")
            }
        }
    }

    /** 程序动作结果内载体（targets/detail 落行投影） */
    private sealed interface ProgramOutcome {
        val detail: String?

        data class Applied(
            val candidates: List<String>,
            override val detail: String?,
        ) : ProgramOutcome

        data class Skipped(
            val reason: String,
        ) : ProgramOutcome {
            override val detail: String = reason
        }

        data class Failed(
            val message: String,
        ) : ProgramOutcome {
            override val detail: String = message
        }
    }

    companion object {
        /** 程序动作两值（D26②——其余键 REMIND/ESCALATION 无程序动作） */
        val DIRECT_ACTIONS = setOf("AUTO_ASSIGN", "RECALL_REDISPATCH")

        /** TTO 直接动作档位常量（tier_index 恒 0）*/
        const val TTO_DIRECT_TIER_INDEX = 0

        /** 直连链缺省键（时钟行 slaKey 缺位回落）*/
        const val ESCALATION_KEY_DIRECT = "sla-direct"

        /** 无节点任务占位（决策行 node_key 留痕——WorkOrderDispatchBridge.NODE_KEY_DISPATCH 同语义） */
        const val NODE_KEY_DIRECT = "dispatch"
    }
}
