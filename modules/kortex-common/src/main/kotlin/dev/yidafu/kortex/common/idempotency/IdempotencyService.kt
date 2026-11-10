package dev.yidafu.kortex.common.idempotency

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.common.db.table.IdempotencyRecordTable
import java.time.Clock
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * 幂等底座实现（I2）：begin/complete/cleanup 独立短事务（@Transactional REQUIRES_NEW——经
 * SpringTransactionManager 桥接 Exposed，方法内直接走 Exposed DSL）；主业务事务由调用方持有。
 * 完成语义（IT 对齐）：DONE 回放 / 同键异摘要 40903 / PROCESSING 超时回收（CAS 抢占）/ 24h 过期清理。
 */
@Component
class IdempotencyService : IdempotencyPort {
    private val log = LoggerFactory.getLogger(IdempotencyService::class.java)

    var clock: Clock = Clock.systemUTC()

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    override fun begin(
        idemKey: String,
        actorId: String,
        scope: String,
        requestDigest: String,
    ): IdempotencyOutcome {
        val now = OffsetDateTime.now(clock)
        val existing = findRow(idemKey, actorId)
        if (existing == null) {
            insertRow(idemKey, actorId, scope, requestDigest, now)
            return IdempotencyOutcome.Proceed
        }
        return when {
            existing.state == IdempotencyRecordTable.STATE_DONE && existing.requestDigest != requestDigest ->
                IdempotencyOutcome.DigestMismatch
            existing.state == IdempotencyRecordTable.STATE_DONE ->
                IdempotencyOutcome.Replay(existing.responseSnapshot, existing.httpStatus)
            isProcessingTimedOut(existing.createdTime, now) -> reclaimIfStale(idemKey, actorId, requestDigest, existing.versionNo, now)
            else -> IdempotencyOutcome.InFlight
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    override fun complete(
        idemKey: String,
        actorId: String,
        result: JsonElement,
        httpStatus: Int,
    ) {
        val now = OffsetDateTime.now(clock)
        IdempotencyRecordTable.update({ (IdempotencyRecordTable.idemKey eq idemKey) and (IdempotencyRecordTable.actorId eq actorId) }) {
            it[IdempotencyRecordTable.state] = IdempotencyRecordTable.STATE_DONE
            it[IdempotencyRecordTable.responseSnapshot] = result
            it[IdempotencyRecordTable.httpStatus] = httpStatus
            it[IdempotencyRecordTable.expireAt] = now.plusHours(IdempotencyPort.RETENTION_HOURS)
            it[IdempotencyRecordTable.versionNo] = 1
            it.stampUpdated(IdempotencyRecordTable, actorId)
        }
    }

    /** 过期清理（24h 保留，I2 口径；独立短事务，清扫节奏 30 分钟） */
    @Scheduled(fixedDelayString = "1800000")
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun cleanupExpired() {
        val removed =
            IdempotencyRecordTable.deleteWhere {
                IdempotencyRecordTable.expireAt less OffsetDateTime.now(clock)
            }
        if (removed > 0) log.info("idempotency cleanup removed {} expired records", removed)
    }

    private fun isProcessingTimedOut(
        createdTime: OffsetDateTime,
        now: OffsetDateTime,
    ): Boolean = createdTime.isBefore(now.minusMinutes(IdempotencyPort.PROCESSING_TIMEOUT_MINUTES))

    private fun reclaimIfStale(
        idemKey: String,
        actorId: String,
        requestDigest: String,
        expectedVersionNo: Long,
        now: OffsetDateTime,
    ): IdempotencyOutcome {
        // PROCESSING 超时回收：CAS 抢占（version_no 比对防与并发回收双写），抢占失败按在途处理
        val reclaimed =
            IdempotencyRecordTable.update({
                (IdempotencyRecordTable.idemKey eq idemKey) and
                    (IdempotencyRecordTable.actorId eq actorId) and
                    (IdempotencyRecordTable.versionNo eq expectedVersionNo)
            }) {
                it[IdempotencyRecordTable.requestHash] = requestDigest
                it[IdempotencyRecordTable.responseSnapshot] = null
                it[IdempotencyRecordTable.expireAt] = now.plusHours(IdempotencyPort.RETENTION_HOURS)
                it[IdempotencyRecordTable.versionNo] = expectedVersionNo + 1
                it.stampUpdated(IdempotencyRecordTable, actorId)
            } == 1
        if (reclaimed) log.warn("idempotency PROCESSING timeout reclaimed: key={} actor={}", idemKey, actorId)
        return if (reclaimed) IdempotencyOutcome.Proceed else IdempotencyOutcome.InFlight
    }

    private fun findRow(
        idemKey: String,
        actorId: String,
    ): IdempotencyRow? =
        IdempotencyRecordTable
            .selectAll()
            .where { (IdempotencyRecordTable.idemKey eq idemKey) and (IdempotencyRecordTable.actorId eq actorId) }
            .singleOrNull()
            ?.toRow()

    private fun insertRow(
        idemKey: String,
        actorId: String,
        scope: String,
        requestDigest: String,
        now: OffsetDateTime,
    ) {
        IdempotencyRecordTable.insert {
            it[IdempotencyRecordTable.idemKey] = idemKey
            it[IdempotencyRecordTable.actorId] = actorId
            it[IdempotencyRecordTable.scope] = scope
            it[IdempotencyRecordTable.requestHash] = requestDigest
            it[IdempotencyRecordTable.state] = IdempotencyRecordTable.STATE_PROCESSING
            it[IdempotencyRecordTable.expireAt] = now.plusHours(IdempotencyPort.RETENTION_HOURS)
            it.stampCreated(IdempotencyRecordTable, actorId, now)
        }
    }

    private fun ResultRow.toRow(): IdempotencyRow =
        IdempotencyRow(
            state = this[IdempotencyRecordTable.state],
            requestDigest = this[IdempotencyRecordTable.requestHash],
            responseSnapshot = this[IdempotencyRecordTable.responseSnapshot],
            httpStatus = this[IdempotencyRecordTable.httpStatus],
            createdTime = this[IdempotencyRecordTable.createTime],
            versionNo = this[IdempotencyRecordTable.versionNo],
        )

    /** 行投影（findRow 出参；结构体避免调用点列名散落） */
    private data class IdempotencyRow(
        val state: String,
        val requestDigest: String,
        val responseSnapshot: JsonElement?,
        val httpStatus: Int,
        val createdTime: OffsetDateTime,
        val versionNo: Long,
    )
}
