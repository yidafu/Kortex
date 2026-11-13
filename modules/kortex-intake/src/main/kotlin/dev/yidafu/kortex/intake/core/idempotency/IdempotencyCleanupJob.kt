package dev.yidafu.kortex.intake.core.idempotency

import dev.yidafu.kortex.intake.domain.repository.IntakeIdempotencyRepository
import java.time.OffsetDateTime
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * 幂等记录过期清理（核心设计 §2-4-2 清理 Job——承原仓 IdempotencyCleanupJob 全语义）：
 * 记录保留 24h（expire_at = 创建 + 24h），@Scheduled fixedDelay 10 分钟
 * （kortex.intake.idempotency.cleanup-interval-ms）REQUIRES_NEW 短事务物理删除过期行
 * （含崩溃滞留 PROCESSING 行——§2-12 崩溃窗口收尾）。
 *
 * 就绪门 = ApplicationReadyEvent 后才扫（@Scheduled 先于迁移 runner，未就绪期表可能不存在）；
 * 测试关停键 kortex.intake.idempotency.cleanup-enabled=false（IT 直调仓储断言，避免调度竞态）。
 * 事务收口经 TransactionTemplate（调度线程无事务上下文——裸调每轮 IllegalStateException）。
 */
@Component
class IdempotencyCleanupJob(
    private val repository: IntakeIdempotencyRepository,
    transactionManager: PlatformTransactionManager,
    @Value("\${kortex.intake.idempotency.cleanup-enabled:true}") private val enabled: Boolean,
) {
    private val log = LoggerFactory.getLogger(IdempotencyCleanupJob::class.java)
    private val tx =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionTemplate.PROPAGATION_REQUIRES_NEW
        }

    @Volatile
    private var ready = false

    @EventListener(ApplicationReadyEvent::class)
    fun markReady() {
        ready = true
    }

    @Scheduled(fixedDelayString = "\${kortex.intake.idempotency.cleanup-interval-ms:600000}")
    fun cleanup() {
        if (!enabled || !ready) return
        runCatching {
            val deleted = tx.execute { repository.deleteExpired(OffsetDateTime.now()) }
            if (deleted != null && deleted > 0) log.debug("幂等记录过期清理：删除 {} 条", deleted)
        }.onFailure { log.warn("幂等记录过期清理失败", it) }
    }
}
