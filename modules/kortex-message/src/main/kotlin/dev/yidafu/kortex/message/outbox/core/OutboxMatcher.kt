package dev.yidafu.kortex.message.outbox.core

import dev.yidafu.kortex.message.channel.core.ChannelDirectory
import dev.yidafu.kortex.message.delivery.core.DeliveryModels
import dev.yidafu.kortex.message.delivery.core.MergeOutcome
import dev.yidafu.kortex.message.delivery.core.MergeWindowService
import dev.yidafu.kortex.message.delivery.domain.repository.MessageInsertCommand
import dev.yidafu.kortex.message.delivery.domain.repository.OutboxMessageRepository
import dev.yidafu.kortex.message.infra.MessageTransactions
import dev.yidafu.kortex.message.outbox.domain.repository.OutboxEventRepository
import dev.yidafu.kortex.message.outbox.domain.table.OutboxEventRow
import dev.yidafu.kortex.message.rule.core.MessageRoutingEvent
import dev.yidafu.kortex.message.rule.core.RouteKernel
import dev.yidafu.kortex.message.rule.core.RoutedMessage
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/*
 * 发件箱匹配编排与事件状态机（落库外壳宿主——消息通知域核心设计 §2.5.7 OutboxMatcher 行 /
 * §2.5.8 匹配管线伪代码）：matchDueBatch 预筛 + 逐事件短事务「FOR UPDATE SKIP LOCKED 认领 +
 * RouteKernel 决策 + writeRouted 消息行落库 + 置 MATCHED + note」；markFailed 独立新事务（匹配
 * 异常不回滚业务面——事件行 FAILED 留痕不丢）。
 *
 * N3 接线（§2.5.1 步骤 5 落库外壳）：决策产物逐草稿 writeRouted——独立行 insertIgnore（unique_id
 * UQ 幂等）/ MERGE 行经 MergeWindowService（窗口关闭降级独立行）；max_retry 创建时取渠道 retry_max
 * 固化（§2.3.1——ChannelDirectory 缺行缺省 5）。匹配与落库同事务（claim 与匹配同事务 §2.5.1）。
 *
 * 事务口径：matchOne = 单事件短事务（claim 与匹配同事务）；调度器直调无 @Transactional 入口
 * （防自调用代理失效，原仓 RuleMatcherService.kt:50-52 注记同款）——事务收口在 MessageTransactions 模板。
 * 状态机三态迁移见 §2.5.5（PENDING_MATCH → MATCHED / FAILED；FAILED → PENDING_MATCH 补偿置回）。
 */

@Component
@Suppress("LongParameterList") // 依赖直注（匹配编排汇聚点——事件仓/决策缝/消息仓/合并窗口/渠道目录/事务/钟，§2.5.7 匹配主链）
class OutboxMatcher(
    private val repository: OutboxEventRepository,
    private val routeKernel: RouteKernel,
    private val messageRepository: OutboxMessageRepository,
    private val mergeWindowService: MergeWindowService,
    private val channelDirectory: ChannelDirectory,
    private val transactions: MessageTransactions,
    private val clock: MessageClock,
) {
    private val log = LoggerFactory.getLogger(OutboxMatcher::class.java)

    /** 单批匹配（调度器/IT 直调；返回本批实际处理事件数） */
    fun matchDueBatch(limit: Int = OutboxModels.MATCH_BATCH): Int {
        // 预筛仅做无锁候选集；逐事件「FOR UPDATE SKIP LOCKED 认领 + 匹配」在单一短事务内完成
        val candidates = transactions.readOnly { repository.peekDueIds(limit, clock.now()) }
        return candidates.count { eventId ->
            runCatching { matchOne(eventId) }
                .onFailure { ex ->
                    log.warn("事件匹配失败，标记待补偿 eventId={}", eventId, ex)
                    markFailed(eventId, ex)
                }.getOrDefault(false)
        }
    }

    /** FAILED 补偿重扫（退避到期 ∧ 计数 < 上限 → 置回 PENDING_MATCH；上限后保持 FAILED 不丢） */
    fun rematchFailedBatch(limit: Int = OutboxModels.MATCH_BATCH): Int =
        transactions.newTx { repository.resetExpiredFailed(limit, clock.now(), OutboxModels.MATCH_RETRY_MAX) }

    /**
     * 单事件匹配事务：行级认领（SKIP LOCKED——并发匹配器空手）→ 决策缝路由 → 消息行落库 →
     * 置 MATCHED + note；决策抛异常向调用方传播（matchDueBatch 捕获转 markFailed——独立新事务，
     * 本事务回滚不留中间态）。
     */
    internal fun matchOne(eventId: String): Boolean =
        transactions.newTx {
            val event = repository.claimForMatch(eventId, clock.now()) ?: return@newTx false
            val outcome = routeKernel.route(event.toRoutingEvent())
            for (draft in outcome.messages) writeRouted(draft, event)
            repository.markMatched(event.id, outcome.notes.joinToString(";").ifEmpty { OutboxModels.NOTE_NO_RULE })
            true
        }

    // ------------------------------------------------------------------ internals

    /**
     * 消息行落库外壳（§2.5.1 步骤 5 / §2.5.8 matchOne——匹配事务内）：
     * MERGE 草稿（mergeWindowSec 非空 = MERGE ∧ 窗口 > 0 承载，RuleMatcher 收口）经合并窗口
     * 三态（CREATED/APPENDED 幂等收口 / DOWNGRADED 降级独立行）；独立行 insertIgnore 幂等。
     */
    private fun writeRouted(
        draft: RoutedMessage,
        event: OutboxEventRow,
    ) {
        val maxRetry = channelDirectory.sendConfig(draft.channelKey).retryMax
        if (draft.mergeWindowSec != null) {
            when (mergeWindowService.appendOrInsert(draft, event, maxRetry)) {
                MergeOutcome.CREATED, MergeOutcome.APPENDED -> Unit
                MergeOutcome.DOWNGRADED -> insertIndependent(draft, event, maxRetry)
            }
        } else {
            insertIndependent(draft, event, maxRetry)
        }
    }

    /** 独立行幂等落库（unique_id = sha256(event_id ␀ rule_key ␀ recipient_id ␀ recipient_type)，§2.5.10②；next_attempt_at NULL 立即到期） */
    private fun insertIndependent(
        draft: RoutedMessage,
        event: OutboxEventRow,
        maxRetry: Int,
    ) {
        messageRepository.insertIndependent(draft.toCommand(maxRetry), event.tenantId, clock.now())
    }

    private fun RoutedMessage.toCommand(maxRetry: Int): MessageInsertCommand =
        MessageInsertCommand(
            eventId = eventId,
            uniqueId = DeliveryModels.uniqueIdOf(eventId, ruleKey, recipientId, recipientType),
            businessKey = businessKey,
            traceId = traceId,
            ruleKey = ruleKey,
            ruleVersion = ruleVersion,
            templateKey = templateKey,
            templateVersion = templateVersion,
            channelKey = channelKey,
            recipientId = recipientId,
            recipientName = recipientName,
            recipientType = recipientType,
            title = title,
            body = body,
            mergeGroupKey = null,
            mergedEvents = null,
            maxRetry = maxRetry,
        )

    /**
     * 匹配异常落 FAILED：计数递增 + 退避时刻（write 失败只告警不抛——补偿链不因落痕失败而中断）。
     * internal = 白盒测试面（防御臂直测：行缺失静默跳过 / 落痕写入失败容错——RrCounterRepository.readAll 同口径）。
     */
    internal fun markFailed(
        eventId: String,
        cause: Throwable,
    ) {
        try {
            transactions.newTx {
                val retryBefore = repository.findRetryCount(eventId) ?: return@newTx
                repository.markFailed(
                    eventId = eventId,
                    error = (cause.message ?: cause.javaClass.simpleName).take(500),
                    retryBefore = retryBefore,
                    nextMatchAt = clock.now().plusSeconds(OutboxModels.backoffSeconds(retryBefore)),
                )
            }
        } catch (ex: Exception) {
            log.error("事件补偿标记写入失败 eventId={}", eventId, ex)
        }
    }

    /** 决策内核入参快照投影（rule 子域零 outbox 依赖——壳 → 内核单向，§2.5.7 MessageRoutingEvent 行） */
    private fun OutboxEventRow.toRoutingEvent(): MessageRoutingEvent =
        MessageRoutingEvent(
            eventId = eventId,
            eventType = eventType,
            occurredAt = occurredAt,
            actorUsername = actorSnapshot,
            traceId = traceId,
            businessKey = businessKey,
            formKey = formKey,
            taskId = taskId,
            payload = payload,
        )
}
