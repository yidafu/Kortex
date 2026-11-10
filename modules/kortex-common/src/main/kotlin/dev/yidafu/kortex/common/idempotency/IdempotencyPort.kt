package dev.yidafu.kortex.common.idempotency

import kotlinx.serialization.json.JsonElement

/**
 * 幂等底座端口（I2；平台横切机制承载 kortex-common，与 MigrationRunner 同理——接 I3 开放面时
 * 域内可再收编）。begin/complete 独立短事务（REQUIRES_NEW，服务实现自持）；begin 判定先于一切写。
 */
interface IdempotencyPort {
    /**
     * 幂等开始：按 (idemKey, actorId) 判定。
     * - [IdempotencyOutcome.Replay]：DONE 且摘要一致 → 回放首结果，调用方直接返回；
     * - [IdempotencyOutcome.Proceed]：新键 / PROCESSING 超时回收 → 本事务盖 PROCESSING 戳后继续；
     * - [IdempotencyOutcome.DigestMismatch]：DONE 但摘要不一致 → 40903（同键异摘要）；
     * - [IdempotencyOutcome.InFlight]：PROCESSING 且未超时 → 40902（并发重入，调用方拒绝）。
     */
    fun begin(
        idemKey: String,
        actorId: String,
        scope: String,
        requestDigest: String,
    ): IdempotencyOutcome

    /** 幂等完成：状态置 DONE + 回放快照 + 过期时间（缺省保留 24h）；须在业务事务提交后调用 */
    fun complete(
        idemKey: String,
        actorId: String,
        result: JsonElement,
        httpStatus: Int = DEFAULT_HTTP_STATUS,
    )

    companion object {
        /** complete 缺省 HTTP 状态 */
        const val DEFAULT_HTTP_STATUS = 200

        /** PROCESSING 超时回收阈值（分钟）——超时视为死事务，允许重入接管 */
        const val PROCESSING_TIMEOUT_MINUTES = 5L

        /** 记录保留时长（小时，I2 口径 24h） */
        const val RETENTION_HOURS = 24L
    }
}

/** begin 判定四态（语义见 [IdempotencyPort.begin]） */
sealed interface IdempotencyOutcome {
    /** DONE 回放：responseSnapshot = 首事务响应快照 */
    data class Replay(
        val responseSnapshot: JsonElement?,
        val httpStatus: Int,
    ) : IdempotencyOutcome

    /** 新键 / PROCESSING 超时回收（已盖 PROCESSING 戳，调用方继续业务事务） */
    data object Proceed : IdempotencyOutcome

    /** 同键异摘要（40903） */
    data object DigestMismatch : IdempotencyOutcome

    /** 并发重入（40902） */
    data object InFlight : IdempotencyOutcome
}
