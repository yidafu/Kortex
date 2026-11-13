package dev.yidafu.kortex.message.outbox.core

import dev.yidafu.kortex.message.infra.MessageTransactions
import dev.yidafu.kortex.message.outbox.domain.repository.OutboxEventRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/*
 * 发件箱匹配编排与事件状态机（落库外壳宿主——消息通知域核心设计 §2.5.7 OutboxMatcher 行 /
 * §2.5.8 匹配管线伪代码；原仓 RuleMatcherService.kt:63-289 壳段减决策内核〔经 OutboxRouter 缝
 * N2 供给〕与消息行落库〔N3 投递面〕）。
 *
 * 事务口径：matchOne = 单事件短事务（claim 与匹配同事务）；markFailed 独立新事务（匹配异常不回滚
 * 业务面——事件行 FAILED 留痕不丢）；调度器直调无 @Transactional 入口（防自调用代理失效，
 * 原仓 RuleMatcherService.kt:50-52 注记同款）——事务收口在 MessageTransactions 模板。
 * 状态机三态迁移见 §2.5.5（PENDING_MATCH → MATCHED / FAILED；FAILED → PENDING_MATCH 补偿置回）。
 */

@Component
class OutboxMatcher(
    private val repository: OutboxEventRepository,
    private val router: OutboxRouter,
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
     * 单事件匹配事务：行级认领（SKIP LOCKED——并发匹配器空手）→ 决策缝路由 → 置 MATCHED + note；
     * 决策抛异常向调用方传播（matchDueBatch 捕获转 markFailed——独立新事务，本事务回滚不留中间态）。
     */
    internal fun matchOne(eventId: String): Boolean =
        transactions.newTx {
            val event = repository.claimForMatch(eventId, clock.now()) ?: return@newTx false
            val outcome = router.route(event)
            repository.markMatched(event.id, outcome.notes.joinToString(";").ifEmpty { OutboxModels.NOTE_NO_RULE })
            true
        }

    // ------------------------------------------------------------------ internals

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
}
