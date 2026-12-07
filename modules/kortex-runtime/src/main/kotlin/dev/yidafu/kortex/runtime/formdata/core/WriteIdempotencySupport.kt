package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.intake.api.IdempotencyBegin
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.intake.api.IdempotencyScope
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * 写面幂等胶水单源（2026-12-06 重复代码收敛批——jscpd 簇①：DocumentSubmitService 与
 * WorkOrderCommandService 各持逐字双份的 begin 判定 + 回滚放行登记 + 首响应回写，本件收口）。
 * 回放还原形态留各服务（[replayParser] 注入——两服务结果类型异源）；摘要构造同样留各服务
 * （digest 输入异源：提交线 = formKey|businessKey|main，命令线 = action|目标|原因五元组）。
 */
internal class WriteIdempotencySupport<R>(
    private val idempotency: IdempotencyPort,
    private val replayParser: (String) -> R,
) {
    /** 幂等首行判定结果：replay 非 null = 直接返回首响应；recordId = 首行标识（complete/abandon 锚） */
    data class Outcome<R>(
        val replay: R?,
        val recordId: String?,
    )

    /** intake.api 三结果型 begin（旧 InFlight 40902 独立码随 Conflict 合并退役——impl 5s 轮询后同 40903） */
    fun begin(
        idemKey: String?,
        actor: String,
        scope: IdempotencyScope,
        digest: String,
    ): Outcome<R> {
        if (idemKey == null) return Outcome(null, null)
        return when (val outcome = idempotency.begin(idemKey, actor, scope, digest)) {
            is IdempotencyBegin.Replay -> {
                Outcome(
                    runCatching { replayParser(outcome.responseSnapshot) }
                        .getOrElse { throw KortexException(ErrorCodes.INTERNAL_ERROR, "幂等回放快照损坏") },
                    null,
                )
            }

            IdempotencyBegin.Conflict -> {
                throw KortexException(ErrorCodes.IDEMPOTENCY_DIGEST_MISMATCH, "幂等键冲突（同键异摘要或处理中超时）")
            }

            is IdempotencyBegin.FirstTime -> {
                registerRollbackAbandon(outcome.recordId)
                Outcome(null, outcome.recordId)
            }
        }
    }

    /** 业务回滚放行同键重试（消费侧形态 B——abandon 经 afterCompletion 绑定；自身失败仅吞，清理 Job 兜底） */
    fun registerRollbackAbandon(recordId: String) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCompletion(status: Int) {
                        if (status == TransactionSynchronization.STATUS_ROLLED_BACK) {
                            runCatching { idempotency.abandon(recordId) }
                        }
                    }
                },
            )
        }
    }

    /**
     * 首响应回写（DONE + 200）——recordId 缺省（无幂等键）为 no-op。
     * 有活动事务 = afterCommit 回写（业务回滚时不得留下 DONE 幽灵记录——原实现同事务内直写，
     * 外层回滚后幂等行仍 DONE，同键重试会回放一个不存在的单据）。
     */
    fun complete(
        recordId: String?,
        responseSnapshot: String,
    ) {
        if (recordId == null) return
        if (TransactionSynchronizationManager.isActualTransactionActive() &&
            TransactionSynchronizationManager.isSynchronizationActive()
        ) {
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCommit() {
                        idempotency.complete(recordId, responseSnapshot, 200)
                    }
                },
            )
        } else {
            idempotency.complete(recordId, responseSnapshot, 200)
        }
    }
}
