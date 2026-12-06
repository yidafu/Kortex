package dev.yidafu.kortex.intake.core.idempotency

import dev.yidafu.kortex.intake.api.IdempotencyBegin
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.intake.api.IdempotencyScope
import dev.yidafu.kortex.intake.domain.repository.IntakeIdempotencyRepository
import dev.yidafu.kortex.intake.domain.table.IntakeIdempotencyRecordTable.STATE_DONE
import java.sql.SQLException
import java.time.OffsetDateTime
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * 幂等底座实现（核心设计 §2-12 管线逐行；承原仓 IdempotencyFacadeImpl 全语义）：
 * begin INSERT PROCESSING → FirstTime；唯一冲突（SQLState 23505）→ 短事务读行判定
 * （异摘要 Conflict / DONE → Replay / PROCESSING → 200ms 步进轮询上限 5s 超时 Conflict /
 * 行消失〔并发 abandon〕→ 重插一次 FirstTime）；complete 回写 DONE + 快照；abandon 删行
 * （自身失败仅 warn 不回滚调用方）。
 *
 * 三短事务一律 REQUIRES_NEW（TransactionTemplate 显式传播）：步序内消费（表单域创建/更新首步）
 * 时 begin 撞唯一约束走冲突支路，外层业务事务不得被失败 INSERT 中止（PG current transaction
 * is aborted → 判定语句全炸 50001——原仓切面 order 语义所欲消除的正是此态，§2-4-2）。
 * 受检 ExposedSQLException 在回调边界内联捕获（因果链取 SQLException——防包裹丢 SQLState）。
 */
@Component
class IdempotencyPortImpl(
    private val repository: IntakeIdempotencyRepository,
    transactionManager: PlatformTransactionManager,
) : IdempotencyPort {
    private val log = LoggerFactory.getLogger(IdempotencyPortImpl::class.java)
    private val tx =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionTemplate.PROPAGATION_REQUIRES_NEW
        }

    // 卫语句早退链（首插/四类冲突支路独立判定），折叠为辅助函数只会把判定分型打碎
    @Suppress("ReturnCount")
    override fun begin(
        idemKey: String,
        actorId: String,
        scope: IdempotencyScope,
        requestHash: String,
    ): IdempotencyBegin {
        try {
            return IdempotencyBegin.FirstTime(insertProcessingRow(idemKey, actorId, scope, requestHash).toString())
        } catch (ex: Exception) {
            val root = generateSequence(ex as Throwable?) { it.cause }.filterIsInstance<SQLException>().firstOrNull()
            if (root?.sqlState != DUPLICATE_SQLSTATE) throw ex
        }
        // 唯一键冲突：读既有记录判定（本 actor 同键行——跨 actor 不回放他人快照）
        val deadline = System.currentTimeMillis() + PROCESSING_WAIT_MS
        while (true) {
            val existing = tx.execute { repository.findByKeyAndActor(idemKey, actorId) }
            when {
                // 冲突行已消失（并发 abandon）：重插一次
                existing == null -> {
                    return IdempotencyBegin.FirstTime(
                        insertProcessingRow(idemKey, actorId, scope, requestHash).toString(),
                    )
                }

                existing.requestHash != requestHash -> {
                    return IdempotencyBegin.Conflict
                }

                existing.state == STATE_DONE -> {
                    return IdempotencyBegin.Replay(existing.responseSnapshot, existing.httpStatus)
                }

                // PROCESSING：短轮询等待并发请求完成（上限 5s，超时 40903）
                System.currentTimeMillis() >= deadline -> {
                    return IdempotencyBegin.Conflict
                }

                else -> {
                    Thread.sleep(PROCESSING_POLL_MS)
                }
            }
        }
    }

    override fun complete(
        recordId: String,
        responseSnapshot: String,
        httpStatus: Int,
    ) {
        tx.executeWithoutResult { repository.complete(recordId.toLong(), responseSnapshot, httpStatus) }
    }

    override fun abandon(recordId: String) {
        runCatching {
            tx.executeWithoutResult { repository.abandon(recordId.toLong()) }
        }.onFailure { log.warn("幂等记录放弃失败 recordId={}", recordId, it) }
    }

    /** PROCESSING 行插入（begin 首插与并发 abandon 后重插两处同构收口；expireAt = 仓储内 now + 24h） */
    private fun insertProcessingRow(
        idemKey: String,
        actorId: String,
        scope: IdempotencyScope,
        requestHash: String,
    ): Long = tx.execute { repository.insert(idemKey, actorId, scope, requestHash, OffsetDateTime.now()) }

    private companion object {
        private const val DUPLICATE_SQLSTATE = "23505"
        private const val PROCESSING_WAIT_MS = 5_000L
        private const val PROCESSING_POLL_MS = 200L
    }
}
