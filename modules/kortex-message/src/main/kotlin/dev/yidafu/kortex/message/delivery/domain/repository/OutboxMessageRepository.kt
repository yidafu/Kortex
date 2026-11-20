package dev.yidafu.kortex.message.delivery.domain.repository

import dev.yidafu.kortex.message.delivery.domain.table.MergedEventSummary
import dev.yidafu.kortex.message.delivery.domain.table.MessageStatus
import dev.yidafu.kortex.message.delivery.domain.table.OutboxMessageRow
import dev.yidafu.kortex.message.delivery.domain.table.OutboxMessageTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnoreAndGetId
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * 待发消息仓（消息通知域核心设计 §2.5.7 delivery/domain/repository 行为面：claimPending 原子认领
 * FOR UPDATE SKIP LOCKED / 回写前置 CAS 族（status='SENDING' ∧ sending_since=租约当前值——
 * 影响行数 0 = 已悬挂回收/并发改写，结果丢弃 M3③）/ recoverHanging 悬挂回收 / appendMergedEvents
 * 合并窗口追加（status=PENDING 前置 M3④）/ 留存清理批删（§6-2））。仓不发起新事务（事务由 core
 * 服务层收口，规则 5）。
 *
 * 认领两步式（行级锁事务内等效原子 UPDATE..RETURNING）：SELECT id FOR UPDATE SKIP LOCKED 锁行
 * → UPDATE 置 SENDING + sending_since → 回读——锁持有期并发认领者 SKIP LOCKED 空手，无重复投递
 * （PG 无「子查询 FOR UPDATE 的 UPDATE..RETURNING」DSL 形态；两步在单事务内 = 同语义，§2.5.4）。
 */

/** 独立/合并消息行落库命令（RoutedMessage 渲染意图的落库投影——domain 零 core 依赖，规则 5） */
data class MessageInsertCommand(
    val eventId: String,
    /** 事件幂等键（独立行 unique_id——§2.5.10②；合并行由 insertMergeRow 以 merge_group_key 覆写） */
    val uniqueId: String,
    val businessKey: String?,
    val traceId: String?,
    val ruleKey: String,
    val ruleVersion: Int,
    val templateKey: String,
    val templateVersion: Int,
    val channelKey: String,
    val recipientId: String,
    val recipientName: String?,
    val recipientType: String,
    val title: String,
    val body: String,
    val mergeGroupKey: String?,
    val mergedEvents: List<MergedEventSummary>?,
    /** 创建时取渠道 retry_max 固化（RuleMatcherService.kt:251-260 锚） */
    val maxRetry: Int,
)

/** 审计分页查询筛选（§2.6.1 #16 入参族——businessKey/recipientId/ruleKey/channelKey/status/createdFrom/createdTo） */
data class AuditQuery(
    val businessKey: String? = null,
    val recipientId: String? = null,
    val ruleKey: String? = null,
    val channelKey: String? = null,
    val status: MessageStatus? = null,
    val createdFrom: OffsetDateTime? = null,
    val createdTo: OffsetDateTime? = null,
    val page: Int,
    val size: Int,
)

@Repository
class OutboxMessageRepository {
    /** 独立行幂等落库（uk_outbox_message_unique 冲突忽略——重复事件/重复消费跳过，§1.2-3）；next_attempt_at = NULL 立即到期 */
    fun insertIndependent(
        cmd: MessageInsertCommand,
        tenantId: String,
        now: OffsetDateTime,
    ): Boolean =
        OutboxMessageTable
            .insertIgnoreAndGetId { row -> row.fill(cmd, tenantId, uniqueIdOverride = null, nextAttemptAt = null, now = now) } != null

    /**
     * 合并行首事件建行（§2.5.10④——insertIgnore；uk 冲突 = 行已在 = 后续事件走追加）；返回 true = 本事件建行。
     * unique_id = merge_group_key（窗口幂等锚）；next_attempt_at = 窗口结束。
     */
    fun insertMergeRow(
        cmd: MessageInsertCommand,
        tenantId: String,
        nextAttemptAt: OffsetDateTime,
        now: OffsetDateTime,
    ): Boolean =
        cmd.mergeGroupKey != null &&
            OutboxMessageTable
                .insertIgnoreAndGetId { row ->
                    row.fill(cmd, tenantId, uniqueIdOverride = cmd.mergeGroupKey, nextAttemptAt = nextAttemptAt, now = now)
                } != null

    /** 行级锁读（合并窗口追加读改写——调用方匹配事务内，§2.5.10④） */
    fun lockByUniqueId(
        uniqueId: String,
        forUpdate: ForUpdateOption = ForUpdateOption.PostgreSQL.ForUpdate(),
    ): OutboxMessageRow? =
        OutboxMessageTable
            .selectAll()
            .where { OutboxMessageTable.uniqueId eq uniqueId }
            .forUpdate(forUpdate)
            .limit(1)
            .firstOrNull()
            ?.let(OutboxMessageRow::of)

    /**
     * 合并清单原子追加（status=PENDING 前置 M3④）——影响 0 行 = 窗口已关闭（已投递/发送中），
     * 调用方降级独立消息按事件幂等键立即投递（§2.5.10④）。
     */
    fun appendMergedEvents(
        mergeGroupKey: String,
        summaries: List<MergedEventSummary>,
        now: OffsetDateTime,
    ): Int =
        OutboxMessageTable.update({
            (OutboxMessageTable.uniqueId eq mergeGroupKey) and (OutboxMessageTable.status eq MessageStatus.PENDING.wire)
        }) {
            it[OutboxMessageTable.mergedEvents] = summaries
            it[OutboxMessageTable.updateTime] = now
        }

    /**
     * 原子认领批（§2.5.4 deliverDueBatch 步 1）：到期谓词 = PENDING ∧ (next_attempt_at NULL = 立即
     * 到期 ∨ ≤ now)；SKIP LOCKED 锁行 + 单事务内置 SENDING + sending_since=now（租约锚）+ 回读。
     */
    fun claimPending(
        limit: Int,
        now: OffsetDateTime,
    ): List<OutboxMessageRow> {
        val ids =
            OutboxMessageTable
                .select(OutboxMessageTable.id)
                .where { claimableAndDue(now) }
                .orderBy(
                    OutboxMessageTable.nextAttemptAt to SortOrder.ASC_NULLS_FIRST,
                    OutboxMessageTable.id to SortOrder.ASC,
                ).limit(limit)
                .forUpdate(ForUpdateOption.PostgreSQL.ForUpdate(ForUpdateOption.PostgreSQL.MODE.SKIP_LOCKED))
                .map { it[OutboxMessageTable.id].value }
        if (ids.isEmpty()) return emptyList()
        OutboxMessageTable.update({ OutboxMessageTable.id inList ids }) {
            it[OutboxMessageTable.status] = MessageStatus.SENDING.wire
            it[OutboxMessageTable.sendingSince] = now
            it[OutboxMessageTable.updateTime] = now
        }
        return OutboxMessageTable.selectAll().where { OutboxMessageTable.id inList ids }.map(OutboxMessageRow::of)
    }

    /** 认领租约心跳 CAS 续期（§2.5.4——WHERE status=SENDING ∧ sending_since=当前值 SET 新值；0 行 = 已回收/改写） */
    fun renewLease(
        id: Long,
        leaseValue: OffsetDateTime,
        renewedAt: OffsetDateTime,
    ): Int =
        OutboxMessageTable.update({
            (OutboxMessageTable.id eq id) and
                (OutboxMessageTable.status eq MessageStatus.SENDING.wire) and
                (OutboxMessageTable.sendingSince eq leaseValue)
        }) {
            it[OutboxMessageTable.sendingSince] = renewedAt
            it[OutboxMessageTable.updateTime] = renewedAt
        }

    /** 成功回写（CAS 前置 = 租约当前值；sent_at 落值 + last_error 清空） */
    fun markSent(
        id: Long,
        leaseValue: OffsetDateTime,
        sentAt: OffsetDateTime,
    ): Int =
        OutboxMessageTable.update({ writeBackGuard(id, leaseValue) }) {
            it[OutboxMessageTable.status] = MessageStatus.SENT.wire
            it[OutboxMessageTable.sentAt] = sentAt
            it[OutboxMessageTable.lastError] = null
            it[OutboxMessageTable.updateTime] = sentAt
        }

    /** 失败退避置回 PENDING（CAS 前置同族；retry_count 终值 + next_attempt_at = now+退避） */
    @Suppress("LongParameterList") // 状态前置 CAS 写面六参一次写齐（租约/退避/终值/错误/时刻——§2.5.8 recordAttemptAndWriteBack 直传）
    fun rescheduleWithBackoff(
        id: Long,
        leaseValue: OffsetDateTime,
        nextAttemptAt: OffsetDateTime,
        error: String?,
        retryCountAfter: Int,
        now: OffsetDateTime,
    ): Int =
        OutboxMessageTable.update({ writeBackGuard(id, leaseValue) }) {
            it[OutboxMessageTable.status] = MessageStatus.PENDING.wire
            it[OutboxMessageTable.retryCount] = retryCountAfter
            it[OutboxMessageTable.nextAttemptAt] = nextAttemptAt
            it[OutboxMessageTable.lastError] = error
            it[OutboxMessageTable.updateTime] = now
        }

    /** 限速让路（U6 #7——不烧预算：retry_count 不动 / 零发送日志 / 仅置回 PENDING + next_attempt_at = now+15s） */
    fun deferByRateLimit(
        id: Long,
        leaseValue: OffsetDateTime,
        nextAttemptAt: OffsetDateTime,
        now: OffsetDateTime,
    ): Int =
        OutboxMessageTable.update({ writeBackGuard(id, leaseValue) }) {
            it[OutboxMessageTable.status] = MessageStatus.PENDING.wire
            it[OutboxMessageTable.nextAttemptAt] = nextAttemptAt
            it[OutboxMessageTable.updateTime] = now
        }

    /** 失败超限 DEAD 推进（CAS 前置同族；retry_count = 本次失败后终值 + last_error 留痕——死信行 UPSERT 同事务跟进） */
    fun markDead(
        id: Long,
        leaseValue: OffsetDateTime,
        error: String?,
        retryCountAfter: Int,
        now: OffsetDateTime,
    ): Int =
        OutboxMessageTable.update({ writeBackGuard(id, leaseValue) }) {
            it[OutboxMessageTable.status] = MessageStatus.DEAD.wire
            it[OutboxMessageTable.retryCount] = retryCountAfter
            it[OutboxMessageTable.lastError] = error
            it[OutboxMessageTable.updateTime] = now
        }

    /** 人工死信重发复位（§2.5.5 DEAD→PENDING——manual_resent=true + retry_count 清零 + next_attempt_at=now 非 null，unique_id 不变） */
    fun resetDeadToPending(
        messageId: Long,
        now: OffsetDateTime,
    ): Int =
        OutboxMessageTable.update({
            (OutboxMessageTable.id eq messageId) and (OutboxMessageTable.status eq MessageStatus.DEAD.wire)
        }) {
            it[OutboxMessageTable.status] = MessageStatus.PENDING.wire
            it[OutboxMessageTable.retryCount] = 0
            it[OutboxMessageTable.manualResent] = true
            it[OutboxMessageTable.nextAttemptAt] = now
            it[OutboxMessageTable.updateTime] = now
        }

    /** 悬挂回收（§2.5.4——SENDING ∧ sending_since < cutoff 置回 PENDING；批界 IN 子查询 PG 无 UPDATE LIMIT） */
    fun recoverHanging(
        limit: Int,
        cutoff: OffsetDateTime,
        now: OffsetDateTime,
    ): Int =
        OutboxMessageTable.update({
            batchGuard(limit) {
                (OutboxMessageTable.status eq MessageStatus.SENDING.wire) and
                    (OutboxMessageTable.sendingSince less cutoff)
            }
        }) {
            it[OutboxMessageTable.status] = MessageStatus.PENDING.wire
            it[OutboxMessageTable.nextAttemptAt] = null
            it[OutboxMessageTable.updateTime] = now
        }

    /** 行读面（死信重发 / 审计详情） */
    fun findById(id: Long): OutboxMessageRow? =
        OutboxMessageTable
            .selectAll()
            .where { OutboxMessageTable.id eq id }
            .limit(1)
            .firstOrNull()
            ?.let(OutboxMessageRow::of)

    /** 待投递堆积量（Gauge 采样——PENDING + SENDING，§2.7 message.backlog） */
    fun countBacklog(): Long =
        OutboxMessageTable
            .selectAll()
            .where { OutboxMessageTable.status inList listOf(MessageStatus.PENDING.wire, MessageStatus.SENDING.wire) }
            .count()

    /** 审计分页（§2.6.1 #16——筛选族 1:1 + createTime DESC 索引序） */
    fun pageByAuditQuery(query: AuditQuery): Pair<List<OutboxMessageRow>, Long> {
        val predicate = auditPredicate(query)
        val rows =
            OutboxMessageTable
                .selectAll()
                .where { predicate }
                .orderBy(OutboxMessageTable.createTime to SortOrder.DESC, OutboxMessageTable.id to SortOrder.DESC)
                .limit(query.size.coerceIn(1, 200))
                .offset(((query.page - 1).coerceAtLeast(0)).toLong() * query.size.coerceIn(1, 200))
                .map(OutboxMessageRow::of)
        val total =
            OutboxMessageTable
                .selectAll()
                .where { predicate }
                .count()
        return rows to total
    }

    /** DEAD 滞留量（Gauge 采样——「为什么没收到」排查信号与堆积告警面，§2.7） */
    fun countDead(): Long =
        OutboxMessageTable
            .selectAll()
            .where { OutboxMessageTable.status eq MessageStatus.DEAD.wire }
            .count()

    /** 全部消息行数（stats total 口径） */
    fun countAll(): Long = OutboxMessageTable.selectAll().count()

    /** 按状态计数（stats pending/sending/dead 口径） */
    fun countByStatus(status: MessageStatus): Long =
        OutboxMessageTable
            .selectAll()
            .where { OutboxMessageTable.status eq status.wire }
            .count()

    /** 退避重试中计数（PENDING ∧ retry_count > 0——stats retrying 口径） */
    fun countRetrying(): Long =
        OutboxMessageTable
            .selectAll()
            .where {
                (OutboxMessageTable.status eq MessageStatus.PENDING.wire) and (OutboxMessageTable.retryCount greater 0)
            }.count()

    /** SENT 时刻窗口计数（stats sentLast24h / sentToday 口径——since 传窗口起点） */
    fun countSentSince(since: OffsetDateTime): Long =
        OutboxMessageTable
            .selectAll()
            .where {
                (OutboxMessageTable.status eq MessageStatus.SENT.wire) and (OutboxMessageTable.sentAt greaterEq since)
            }.count()

    /** 24h 新建合并行计数（merge_group_key 非空 ∧ create_time ≥ since——stats mergedLast24h 口径） */
    fun countMergedCreatedSince(since: OffsetDateTime): Long =
        OutboxMessageTable
            .selectAll()
            .where {
                OutboxMessageTable.mergeGroupKey.isNotNull() and (OutboxMessageTable.createTime greaterEq since)
            }.count()

    /** 留存清理：终态消息批删（§6-2——在途 PENDING/SENDING 不清，在制工作不因时间窗丢失） */
    fun purgeTerminalBefore(
        cut: OffsetDateTime,
        batch: Int,
    ): Int =
        OutboxMessageTable.deleteWhere {
            OutboxMessageTable.id inSubQuery
                OutboxMessageTable
                    .select(OutboxMessageTable.id)
                    .where { (OutboxMessageTable.createTime less cut) and (OutboxMessageTable.status inList MessageStatus.TERMINAL) }
                    .orderBy(OutboxMessageTable.id to SortOrder.ASC)
                    .limit(batch)
        }

    // ------------------------------------------------------------------ internals

    /** 审计筛选谓词（§2.6.1 #16——七参族逐项叠加，全可空 = 全量） */
    private fun auditPredicate(query: AuditQuery): Op<Boolean> {
        var predicate: Op<Boolean> = Op.TRUE
        query.businessKey?.let { predicate = predicate and (OutboxMessageTable.businessKey eq it) }
        query.recipientId?.let { predicate = predicate and (OutboxMessageTable.recipientId eq it) }
        query.ruleKey?.let { predicate = predicate and (OutboxMessageTable.ruleKey eq it) }
        query.channelKey?.let { predicate = predicate and (OutboxMessageTable.channelKey eq it) }
        query.status?.let { predicate = predicate and (OutboxMessageTable.status eq it.wire) }
        query.createdFrom?.let { predicate = predicate and (OutboxMessageTable.createTime greaterEq it) }
        query.createdTo?.let { predicate = predicate and (OutboxMessageTable.createTime less it) }
        return predicate
    }

    /** 拾取谓词：PENDING ∧ 到期（next_attempt_at NULL = 立即到期，§2.5.4 认领谓词） */
    private fun claimableAndDue(now: OffsetDateTime) =
        (OutboxMessageTable.status eq MessageStatus.PENDING.wire) and
            (OutboxMessageTable.nextAttemptAt.isNull() or (OutboxMessageTable.nextAttemptAt lessEq now))

    /** 回写 CAS 前置（M3③）：status='SENDING' ∧ sending_since=租约当前值——影响行数 0 即丢弃 */
    private fun writeBackGuard(
        id: Long,
        leaseValue: OffsetDateTime,
    ) = (OutboxMessageTable.id eq id) and
        (OutboxMessageTable.status eq MessageStatus.SENDING.wire) and
        (OutboxMessageTable.sendingSince eq leaseValue)

    /** 批界守卫（PG 方言 UPDATE 无 LIMIT——IN 子查询承载，resetExpiredFailed 同款） */
    private fun batchGuard(
        limit: Int,
        predicate: () -> Op<Boolean>,
    ) = OutboxMessageTable.id inSubQuery
        OutboxMessageTable
            .select(OutboxMessageTable.id)
            .where { predicate() }
            .orderBy(OutboxMessageTable.id to SortOrder.ASC)
            .limit(limit)

    private fun UpdateBuilder<*>.fill(
        cmd: MessageInsertCommand,
        tenantId: String,
        uniqueIdOverride: String?,
        nextAttemptAt: OffsetDateTime?,
        now: OffsetDateTime,
    ) {
        this[OutboxMessageTable.tenantId] = tenantId
        this[OutboxMessageTable.uniqueId] = uniqueIdOverride ?: cmd.uniqueId
        this[OutboxMessageTable.eventId] = cmd.eventId
        this[OutboxMessageTable.businessKey] = cmd.businessKey
        this[OutboxMessageTable.traceId] = cmd.traceId
        this[OutboxMessageTable.ruleKey] = cmd.ruleKey
        this[OutboxMessageTable.ruleVersion] = cmd.ruleVersion
        this[OutboxMessageTable.templateKey] = cmd.templateKey
        this[OutboxMessageTable.templateVersion] = cmd.templateVersion
        this[OutboxMessageTable.channelKey] = cmd.channelKey
        this[OutboxMessageTable.recipientId] = cmd.recipientId
        this[OutboxMessageTable.recipientName] = cmd.recipientName
        this[OutboxMessageTable.recipientType] = cmd.recipientType
        this[OutboxMessageTable.title] = cmd.title
        this[OutboxMessageTable.body] = cmd.body
        this[OutboxMessageTable.mergeGroupKey] = cmd.mergeGroupKey
        this[OutboxMessageTable.mergedEvents] = cmd.mergedEvents
        this[OutboxMessageTable.status] = MessageStatus.PENDING.wire
        this[OutboxMessageTable.retryCount] = 0
        this[OutboxMessageTable.maxRetry] = cmd.maxRetry
        this[OutboxMessageTable.nextAttemptAt] = nextAttemptAt
        this[OutboxMessageTable.createTime] = now
        this[OutboxMessageTable.updateTime] = now
    }
}
