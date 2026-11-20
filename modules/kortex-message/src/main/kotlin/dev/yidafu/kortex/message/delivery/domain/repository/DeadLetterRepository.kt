package dev.yidafu.kortex.message.delivery.domain.repository

import dev.yidafu.kortex.message.delivery.domain.table.DeadLetterRow
import dev.yidafu.kortex.message.delivery.domain.table.DeadLetterTable
import dev.yidafu.kortex.message.delivery.domain.table.HandleStatus
import dev.yidafu.kortex.message.delivery.domain.table.OutboxMessageRow
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * 死信仓（消息通知域核心设计 §2.5.7 delivery/domain/repository 行为面：upsertDeadLetter——
 * 一消息一行再死亡 UPSERT 更新既有行防撞唯一键死循环〔U6 #1 critical，§2.3.1 kx_msg_dead_letter
 * 行〕；人工处理 CAS 族 40973 前置；留存清理已处理行批删 §6-2）。仓不发起新事务。
 */
@Repository
class DeadLetterRepository {
    /**
     * 死信 UPSERT（与消息 DEAD 推进同事务，§2.5.10⑧）：先查既有行（uk message_id）→ 有则 UPDATE
     * （fail_reason/retry_count/dead_at 刷新 + 处理面复位 UNHANDLED + 留痕清空，create_time 保持
     * 首次死亡）无则 INSERT。返回写入行 id。
     */
    fun upsert(
        message: OutboxMessageRow,
        failReason: String,
        deadAt: OffsetDateTime,
        deadRetryCount: Int,
    ): Long {
        val existing = findByMessageId(message.id)
        if (existing != null) {
            DeadLetterTable.update({ DeadLetterTable.messageId eq message.id }) { row ->
                row[DeadLetterTable.failReason] = failReason
                row[DeadLetterTable.retryCount] = deadRetryCount
                row[DeadLetterTable.deadAt] = deadAt
                row[DeadLetterTable.handleStatus] = HandleStatus.UNHANDLED.wire
                row[DeadLetterTable.handledBy] = null
                row[DeadLetterTable.handleNote] = null
                row[DeadLetterTable.handleTime] = null
            }
            return existing.id
        }
        return DeadLetterTable
            .insertAndGetId { row ->
                row[DeadLetterTable.tenantId] = message.tenantId
                row[DeadLetterTable.messageId] = message.id
                row[DeadLetterTable.uniqueId] = message.uniqueId
                row[DeadLetterTable.eventId] = message.eventId
                row[DeadLetterTable.businessKey] = message.businessKey
                row[DeadLetterTable.ruleKey] = message.ruleKey
                row[DeadLetterTable.channelKey] = message.channelKey
                row[DeadLetterTable.recipientId] = message.recipientId
                row[DeadLetterTable.title] = message.title
                row[DeadLetterTable.failReason] = failReason
                row[DeadLetterTable.retryCount] = deadRetryCount
                row[DeadLetterTable.deadAt] = deadAt
                row[DeadLetterTable.handleStatus] = HandleStatus.UNHANDLED.wire
                row[DeadLetterTable.createTime] = deadAt
            }.value
    }

    /** 行读面（人工处理前置校验 / 审计） */
    fun findById(id: Long): DeadLetterRow? =
        DeadLetterTable
            .selectAll()
            .where { DeadLetterTable.id eq id }
            .limit(1)
            .firstOrNull()
            ?.let(DeadLetterRow::of)

    /** message_id 反查（upsert 锚 / 漂移守卫） */
    fun findByMessageId(messageId: Long): DeadLetterRow? =
        DeadLetterTable
            .selectAll()
            .where { DeadLetterTable.messageId eq messageId }
            .limit(1)
            .firstOrNull()
            ?.let(DeadLetterRow::of)

    /** 死信分页（handleStatus 可空 = 不过滤；dead_at 倒序——最新死亡在前，§2.6.1 #18） */
    fun page(
        handleStatus: HandleStatus?,
        page: Int,
        size: Int,
    ): Pair<List<DeadLetterRow>, Long> {
        val predicate = handleStatus?.let { DeadLetterTable.handleStatus eq it.wire } ?: Op.TRUE
        val rows =
            DeadLetterTable
                .selectAll()
                .where { predicate }
                .orderBy(DeadLetterTable.deadAt to SortOrder.DESC, DeadLetterTable.id to SortOrder.DESC)
                .limit(size)
                .offset(((page - 1).coerceAtLeast(0)).toLong() * size)
                .map(DeadLetterRow::of)
        val total =
            DeadLetterTable
                .selectAll()
                .where { predicate }
                .count()
        return rows to total
    }

    /** 人工重发留痕（CAS 前置 handle_status=UNHANDLED——0 行 = 并发已处理，40973） */
    fun markResent(
        id: Long,
        handledBy: String,
        handleTime: OffsetDateTime,
    ): Int =
        DeadLetterTable.update({ handledGuard(id) }) { row ->
            row[DeadLetterTable.handleStatus] = HandleStatus.RESENT.wire
            row[DeadLetterTable.handledBy] = handledBy
            row[DeadLetterTable.handleTime] = handleTime
        }

    /** 人工丢弃留痕（CAS 前置同族；消息行不动——投递状态机终态保持 DEAD） */
    fun markDiscarded(
        id: Long,
        handledBy: String,
        handleTime: OffsetDateTime,
    ): Int =
        DeadLetterTable.update({ handledGuard(id) }) { row ->
            row[DeadLetterTable.handleStatus] = HandleStatus.DISCARDED.wire
            row[DeadLetterTable.handledBy] = handledBy
            row[DeadLetterTable.handleTime] = handleTime
        }

    /** 未处理死信量（stats deadUnhandled 口径 = 死信表 UNHANDLED 行数，§2.6.1 #10） */
    fun countUnhandled(): Long =
        DeadLetterTable
            .selectAll()
            .where { DeadLetterTable.handleStatus eq HandleStatus.UNHANDLED.wire }
            .count()

    /** 导出行集（§2.6.1 #19——上限 10000 行如实截断；dead_at 倒序） */
    fun exportRows(
        handleStatus: HandleStatus?,
        limit: Int,
    ): List<DeadLetterRow> =
        DeadLetterTable
            .selectAll()
            .where { handleStatus?.let { DeadLetterTable.handleStatus eq it.wire } ?: Op.TRUE }
            .orderBy(DeadLetterTable.deadAt to SortOrder.DESC, DeadLetterTable.id to SortOrder.DESC)
            .limit(limit)
            .map(DeadLetterRow::of)

    /** 留存清理：已处理死信批删（§6-2——UNHANDLED 待处理行不清，处置责任不因时间窗消失） */
    fun purgeHandledBefore(
        cut: OffsetDateTime,
        batch: Int,
    ): Int =
        DeadLetterTable.deleteWhere {
            DeadLetterTable.id inSubQuery
                DeadLetterTable
                    .select(DeadLetterTable.id)
                    .where {
                        (DeadLetterTable.createTime less cut) and (DeadLetterTable.handleStatus neq HandleStatus.UNHANDLED.wire)
                    }.orderBy(DeadLetterTable.id to SortOrder.ASC)
                    .limit(batch)
        }

    // ------------------------------------------------------------------ internals

    /** 人工处理 CAS 前置（handle_status=UNHANDLED——重复操作 0 行，服务层收口 40973） */
    private fun handledGuard(id: Long) = (DeadLetterTable.id eq id) and (DeadLetterTable.handleStatus eq HandleStatus.UNHANDLED.wire)
}
