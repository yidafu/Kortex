package dev.yidafu.kortex.sla.escalation.core

import dev.yidafu.kortex.sla.api.SlaActionOutcome
import dev.yidafu.kortex.sla.api.SlaDocumentActionPort
import dev.yidafu.kortex.sla.core.SlaEvent
import dev.yidafu.kortex.sla.core.SlaEventPublisher
import dev.yidafu.kortex.sla.core.SlaEvents
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationObjectType
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTierSpec
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component

/** 档位动作执行结果（§2.5.6 TierOutcome——FAILED 由扫描器异常支路落行，本面不返回） */
sealed interface TierOutcome {
    data class Success(
        val targets: List<String>,
        val detail: String? = null,
    ) : TierOutcome

    data class Skipped(
        val reason: String,
    ) : TierOutcome
}

/** 档位动作上下文（执行器入参——对象锚 + 相对人 + 解析目标；targets 仅 TARGETED_ACTIONS 已解析） */
data class EscalationActionContext(
    val escalationKey: String,
    val objectType: EscalationObjectType,
    val objectKey: String,
    val businessKey: String?,
    val tierIndex: Int,
    val tier: EscalationTierSpec,
    /** 目标相对人锚（SUPERVISOR/CURRENT_HANDLER 消费——DOC 轮 = handlerActor ∣ startedBy） */
    val subject: String?,
    val initiator: String?,
    val targets: List<String>,
    val executedAt: OffsetDateTime,
)

/*
 * 档位动作路由（§2.5.3 动作表 / §2.5.4 escalation/core/EscalationActionExecutor——内置七键
 * ∪ 插件键；未知/停用键按 REMIND 兜底 + 告警〔D16 同口径——:253-271〕）：
 * - REMIND / NOTIFY / MANUAL_QUEUE：escalation.tier.fired 事件入站（payload 携 tierIndex/action/
 *   targets——消费方 = 消息域预置规则 default-escalation-fired；MANUAL_QUEUE 决策行落位随分派域
 *   调度中心批〔§7-6 待裁定〕，本批 = 事件面 + 执行记录如实留痕）
 * - AUTO_ASSIGN：SlaDocumentActionPort.autoAssign（已签收 SKIPPED 不自动改派；管道空结果 =
 *   SUCCESS「未分配进池」不落 assignee——EscalationActionExecutor.kt:127-156 行为锚）
 * - RECALL_REDISPATCH：重走管道刷新候选，不落 assignee（:158-182）
 * - CHANGE_PRIORITY：DocumentPriorityPort 端口写回（R18 整改端口化）；priority 缺省 URGENT、
 *   超长 ≤16 校验（:213-230）
 * - AUTO_APPROVE / AUTO_REJECT：执行器缺位供给恒 SKIPPED + detail 注记（§7-5 裁定——流程域
 *   SYSTEM 通道语义保留）
 * - 插件键（小写连字符）：REMIND 兜底 + 告警（D16 同口径）
 */
@Component
class EscalationActionExecutor(
    private val publisher: SlaEventPublisher,
    private val actionPortProvider: ObjectProvider<SlaDocumentActionPort>,
) {
    private val log = LoggerFactory.getLogger(EscalationActionExecutor::class.java)

    /** 动作路由（本函数不抛——异常由扫描器短事务支路捕获落 FAILED；事件发射经 afterCommit 出站） */
    fun execute(ctx: EscalationActionContext): TierOutcome {
        val actor = SCANNER_ACTOR
        return when (ctx.tier.action) {
            Actions.REMIND, Actions.NOTIFY -> {
                publishTierEvent(ctx, ctx.tier.action)
            }

            Actions.MANUAL_QUEUE -> {
                publishTierEvent(ctx, ctx.tier.action)
            }

            Actions.AUTO_ASSIGN -> {
                runDocAction { port -> port.autoAssign(objectKeyOf(ctx), actor) }
            }

            Actions.RECALL_REDISPATCH -> {
                runDocAction { port -> port.recallRedispatch(objectKeyOf(ctx), actor) }
            }

            Actions.CHANGE_PRIORITY -> {
                changePriority(ctx, actor)
            }

            Actions.AUTO_APPROVE, Actions.AUTO_REJECT -> {
                // 执行器缺位供给恒 SKIPPED + detail 注记（§7-5 裁定——流程域 SYSTEM 通道语义保留）
                TierOutcome.Skipped("AUTO_${ctx.tier.action.substring(5)} 执行器缺位（流程域 SYSTEM 通道随批接入）")
            }

            else -> {
                // 插件键：REMIND 兜底 + 告警（D16 同口径）
                runCatching {
                    log.warn("升级链插件动作键无路由（REMIND 兜底）action={}", ctx.tier.action)
                    publishTierEvent(ctx, Actions.REMIND)
                }.getOrElse { TierOutcome.Skipped("插件动作兜底发射失败：${it.message?.take(200)}") }
            }
        }
    }

    /** DOC 轮对象键 = businessKey（TASK 轮随 S6 = taskId） */
    private fun objectKeyOf(ctx: EscalationActionContext): String = ctx.businessKey ?: ctx.objectKey

    /** 单据动作面（端口缺位 = SKIPPED 降级注记——域独立运行降级谱） */
    private inline fun runDocAction(block: (SlaDocumentActionPort) -> SlaActionOutcome): TierOutcome {
        val port = actionPortProvider.ifAvailable ?: return TierOutcome.Skipped("单据动作端口缺位（SlaDocumentActionPort）")
        return when (val outcome = block(port)) {
            is SlaActionOutcome.Success -> TierOutcome.Success(outcome.targets, outcome.detail)
            is SlaActionOutcome.Skipped -> TierOutcome.Skipped(outcome.reason)
        }
    }

    /** CHANGE_PRIORITY（priority 缺省 URGENT / 超长 ≤16 校验——:213-230 行为锚） */
    private fun changePriority(
        ctx: EscalationActionContext,
        actor: String,
    ): TierOutcome {
        val priority =
            ctx.tier.actionParams
                ?.get("priority")
                .takeIf { !it.isNullOrBlank() } ?: Actions.DEFAULT_PRIORITY
        if (priority.length > PRIORITY_MAX_LENGTH) {
            return TierOutcome.Skipped("priority 超长（≤$PRIORITY_MAX_LENGTH）：$priority")
        }
        return runDocAction { port -> port.changePriority(objectKeyOf(ctx), priority, actor) }
    }

    /** escalation.tier.fired 事件发射（幂等锚 = 执行记录行——防重不在事件侧，§2.5.4 词表） */
    private fun publishTierEvent(
        ctx: EscalationActionContext,
        action: String,
    ): TierOutcome {
        val occurredAt = ctx.executedAt
        publisher.publish(
            SlaEvent(
                eventType = SlaEvents.ESCALATION_TIER_FIRED,
                eventId =
                    SlaEvents.breachEventId(
                        "${ctx.escalationKey}|${ctx.objectKey}|${ctx.tierIndex}|${occurredAt.toInstant().toEpochMilli()}",
                        SlaEvents.ESCALATION_TIER_FIRED,
                    ),
                businessKey = ctx.businessKey ?: ctx.objectKey,
                occurredAt = OffsetDateTime.ofInstant(occurredAt.toInstant(), ZoneOffset.UTC),
                payload =
                    buildJsonObject {
                        put("escalationKey", ctx.escalationKey)
                        put("objectType", ctx.objectType.name)
                        put("objectKey", ctx.objectKey)
                        ctx.businessKey?.let { put("businessKey", it) }
                        put("tierIndex", ctx.tierIndex)
                        put("action", action)
                        put("triggerType", ctx.tier.triggerType.name)
                        put(
                            "targets",
                            kotlinx.serialization.json.JsonArray(ctx.targets.map { kotlinx.serialization.json.JsonPrimitive(it) }),
                        )
                        ctx.subject?.let { put("subject", it) }
                        put("occurredAt", occurredAt.toString())
                    },
            ),
        )
        return TierOutcome.Success(ctx.targets, null)
    }

    /** 动作键词表（内置八键——EscalationSpecCodec.builtinActions 同源；此处分派用常量） */
    object Actions {
        const val REMIND = "REMIND"
        const val NOTIFY = "NOTIFY"
        const val AUTO_ASSIGN = "AUTO_ASSIGN"
        const val RECALL_REDISPATCH = "RECALL_REDISPATCH"
        const val CHANGE_PRIORITY = "CHANGE_PRIORITY"
        const val AUTO_APPROVE = "AUTO_APPROVE"
        const val AUTO_REJECT = "AUTO_REJECT"
        const val MANUAL_QUEUE = "MANUAL_QUEUE"

        /** CHANGE_PRIORITY 缺省（actionParams.priority 缺省 URGENT——:213-230） */
        const val DEFAULT_PRIORITY = "URGENT"

        /** 目标解析类动作（仅此族付费读契约——§2.5.3 :624-631） */
        val TARGETED_ACTIONS: Set<String> = setOf(REMIND, NOTIFY, AUTO_ASSIGN, MANUAL_QUEUE)

        /** 提醒类动作（repeat 窗口适用族——其余动作恒幂等一次，§2.5.7-②） */
        val REMINDER_LIKE: Set<String> = setOf(REMIND, NOTIFY)
    }

    companion object {
        /** 扫描动作署名（R5 机器主体 sys:*） */
        const val SCANNER_ACTOR = "sys:sla-escalation"

        const val PRIORITY_MAX_LENGTH = 16
    }
}
