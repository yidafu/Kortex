package dev.yidafu.kortex.intake.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.json.JsonElementCarrier
import dev.yidafu.kortex.intake.api.IdempotencyScope
import dev.yidafu.kortex.intake.domain.table.IntakeIdempotencyRecordTable
import dev.yidafu.kortex.intake.domain.table.IntakeIdempotencyRecordTable.STATE_DONE
import dev.yidafu.kortex.intake.domain.table.IntakeIdempotencyRow
import java.time.Duration
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/**
 * kx_idempotency_record 仓储（核心设计 §2-4-1）：幂等判定按 (idem_key, actor_id) 复合唯一——
 * 幂等命中绑定操作人，同键跨操作人不回放他人响应快照。全部查询在事务上下文内执行（调用方
 * = IdempotencyPortImpl 三短事务 / 清理 Job REQUIRES_NEW 收口）。
 */
@Repository
class IntakeIdempotencyRepository {
    /** PROCESSING 行插入（begin 首插与并发 abandon 后重插两处同构收口；expireAt = now + 保留 24h）；返回行 id */
    fun insert(
        idemKey: String,
        actorId: String,
        scope: IdempotencyScope,
        requestHash: String,
        now: OffsetDateTime,
    ): Long =
        IntakeIdempotencyRecordTable
            .insert {
                it[IntakeIdempotencyRecordTable.idemKey] = idemKey
                it[IntakeIdempotencyRecordTable.scope] = scope.name
                it[IntakeIdempotencyRecordTable.requestHash] = requestHash
                it[IntakeIdempotencyRecordTable.responseSnapshot] = SNAPSHOT_EMPTY
                it[IntakeIdempotencyRecordTable.state] = IntakeIdempotencyRecordTable.STATE_PROCESSING
                it[IntakeIdempotencyRecordTable.actorId] = actorId
                it[IntakeIdempotencyRecordTable.expireAt] = now.plus(RECORD_RETENTION)
                it.stampCreated(IntakeIdempotencyRecordTable, actorId, now)
            }[IntakeIdempotencyRecordTable.id]
            .value

    /** 判定读（本 actor 同键行；begin 冲突支路 + IT 断言面） */
    fun findByKeyAndActor(
        idemKey: String,
        actorId: String,
    ): IntakeIdempotencyRow? =
        IntakeIdempotencyRecordTable
            .selectAll()
            .where {
                (IntakeIdempotencyRecordTable.idemKey eq idemKey) and
                    (IntakeIdempotencyRecordTable.actorId eq actorId)
            }.limit(1)
            .firstOrNull()
            ?.let(::rowOf)

    /** 首次响应快照回写（PROCESSING → DONE + httpStatus）；返回受影响行数 */
    fun complete(
        recordId: Long,
        responseSnapshot: String,
        httpStatus: Int,
    ): Int =
        IntakeIdempotencyRecordTable.update({ IntakeIdempotencyRecordTable.id eq recordId }) {
            it[IntakeIdempotencyRecordTable.responseSnapshot] = JsonElementCarrier.deserialize(responseSnapshot)
            it[IntakeIdempotencyRecordTable.httpStatus] = httpStatus
            it[IntakeIdempotencyRecordTable.state] = STATE_DONE
        }

    /** 业务失败放弃记录（物理删行，允许同键重试）；返回受影响行数 */
    fun abandon(recordId: Long): Int = IntakeIdempotencyRecordTable.deleteWhere { IntakeIdempotencyRecordTable.id eq recordId }

    /** 过期清理（保留 24h；expire_at < now 物理删——含崩溃滞留 PROCESSING 行）；返回删除行数 */
    fun deleteExpired(before: OffsetDateTime): Int =
        IntakeIdempotencyRecordTable.deleteWhere { IntakeIdempotencyRecordTable.expireAt less before }

    private fun rowOf(row: ResultRow): IntakeIdempotencyRow = IntakeIdempotencyRow.of(row)

    companion object {
        /** 记录保留时长（24h 常量——创建 + 24h 过期，§2-4-1；配置化无诉求同原仓） */
        val RECORD_RETENTION: Duration = Duration.ofHours(24)

        /** 快照占位（PROCESSING 阶段无响应体；jsonb 列承载空对象——§2-12 纪律要点） */
        val SNAPSHOT_EMPTY = JsonObject(emptyMap())
    }
}
