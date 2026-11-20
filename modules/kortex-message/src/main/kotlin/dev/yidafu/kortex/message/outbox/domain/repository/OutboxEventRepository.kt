package dev.yidafu.kortex.message.outbox.domain.repository

import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.outbox.domain.table.EventMatchStatus
import dev.yidafu.kortex.message.outbox.domain.table.OutboxEventRow
import dev.yidafu.kortex.message.outbox.domain.table.OutboxEventTable
import java.time.Instant as JavaInstant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnoreAndGetId
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * 发件箱仓（消息通知域核心设计 §2.5.7 outbox/domain/repository 行为面：insertIgnore 幂等 /
 * peekDueIds 无锁预筛 / claimForMatch FOR UPDATE SKIP LOCKED / markMatched / markFailed 退避族 /
 * resetExpiredFailed 子查询批置回——PG 无 UPDATE LIMIT，批界走 IN 子查询〔§2.5.1 FAILED 补偿〕/
 * Gauge 计数查询）。仓不发起新事务（事务由 core 服务层收口，规则 5）。
 */

@Repository
class OutboxEventRepository {
    /** 幂等入箱（uk_outbox_event_id 冲突忽略——同 event_id 重发布返回 null 整体 no-op） */
    fun insertIgnore(
        event: KEvent,
        now: OffsetDateTime,
    ): Long? =
        OutboxEventTable
            .insertIgnoreAndGetId { row ->
                row[tenantId] = event.actor?.tenantId ?: ActorSnapshot.DEFAULT_TENANT_ID
                row[eventId] = event.eventId
                row[eventType] = event.eventType
                row[occurredAt] = toOffsetDateTime(event.occurredAt)
                row[actorSnapshot] = event.actor?.username
                row[payload] = event.payload ?: JsonObject(emptyMap())
                row[traceId] = event.traceId
                row[businessKey] = event.scope.businessKey
                row[formKey] = event.scope.formKey
                row[taskId] = event.scope.taskId
                row[status] = EventMatchStatus.PENDING_MATCH.wire
                row[createTime] = now
            }?.value

    /** 无锁预筛候选集（真实认领在 matchOne 单事件事务内——§2.5.1 匹配算法步骤 1） */
    fun peekDueIds(
        limit: Int,
        now: OffsetDateTime,
    ): List<String> =
        OutboxEventTable
            .selectAll()
            .where { pickableAndDue(now) }
            .orderBy(OutboxEventTable.id to SortOrder.ASC)
            .limit(limit)
            .map { it[OutboxEventTable.eventId] }

    /**
     * 单事件行级认领（FOR UPDATE SKIP LOCKED + 到期谓词——并发匹配器锁住即空手，§2.5.1 步骤 2）；
     * 认领与匹配同事务（matchOne 短事务内调用）。
     */
    fun claimForMatch(
        eventId: String,
        now: OffsetDateTime,
    ): OutboxEventRow? =
        OutboxEventTable
            .selectAll()
            .where { (OutboxEventTable.eventId eq eventId) and pickableAndDue(now) }
            .forUpdate(ForUpdateOption.PostgreSQL.ForUpdate(ForUpdateOption.PostgreSQL.MODE.SKIP_LOCKED))
            .limit(1)
            .firstOrNull()
            ?.let(OutboxEventRow::of)

    /** 置 MATCHED + 匹配摘要（note 串 `;` 连接，空 note 调用方补 NO_RULE） */
    fun markMatched(
        id: Long,
        note: String,
    ): Boolean =
        OutboxEventTable.update({ OutboxEventTable.id eq id }) {
            it[OutboxEventTable.status] = EventMatchStatus.MATCHED.wire
            it[OutboxEventTable.matchResult] = note
        } > 0

    /** 读当前补偿计数（行已清理返回 null——markFailed 静默跳过） */
    fun findRetryCount(eventId: String): Int? =
        OutboxEventTable
            .selectAll()
            .where { OutboxEventTable.eventId eq eventId }
            .limit(1)
            .firstOrNull()
            ?.get(OutboxEventTable.matchRetryCount)

    /** 置 FAILED + 异常留痕 + 计数递增 + 退避时刻（markFailed 独立新事务，§2.5.7 方法面表） */
    fun markFailed(
        eventId: String,
        error: String,
        retryBefore: Int,
        nextMatchAt: OffsetDateTime,
    ): Boolean =
        OutboxEventTable.update({ OutboxEventTable.eventId eq eventId }) {
            it[OutboxEventTable.status] = EventMatchStatus.FAILED.wire
            it[OutboxEventTable.matchError] = error
            it[OutboxEventTable.matchRetryCount] = retryBefore + 1
            it[OutboxEventTable.nextMatchAt] = nextMatchAt
        } > 0

    /**
     * FAILED 补偿重扫置回（§2.5.1 FAILED 补偿——PG 方言 UPDATE 无 LIMIT，批界走 IN 子查询；
     * 上限守卫 match_retry_count < [maxRetry]〔core 供给 MATCH_RETRY_MAX=8〕：超限行不置回，
     * 保持 FAILED 终态不丢）。领域层不反向依赖 core（规则 5）——策略常量经参数注入。
     */
    fun resetExpiredFailed(
        limit: Int,
        now: OffsetDateTime,
        maxRetry: Int,
    ): Int =
        OutboxEventTable.update(
            {
                OutboxEventTable.id inSubQuery
                    OutboxEventTable
                        .select(OutboxEventTable.id)
                        .where {
                            (OutboxEventTable.status eq EventMatchStatus.FAILED.wire) and
                                (OutboxEventTable.matchRetryCount less maxRetry) and
                                OutboxEventTable.nextMatchAt.isNotNull() and
                                (OutboxEventTable.nextMatchAt lessEq now)
                        }.orderBy(OutboxEventTable.id to SortOrder.ASC)
                        .limit(limit)
            },
        ) {
            it[OutboxEventTable.status] = EventMatchStatus.PENDING_MATCH.wire
            it[OutboxEventTable.nextMatchAt] = null
        }

    /** 堆积量（Gauge 采样查询——待匹配三态 + 切片 A 旧值） */
    fun countBacklog(): Long =
        OutboxEventTable
            .selectAll()
            .where { OutboxEventTable.status inList EventMatchStatus.PICKABLE }
            .count()

    /** FAILED 滞留量（Gauge 采样查询——上限耗尽终态「为什么没收到」告警面，§2.7） */
    fun countFailed(): Long =
        OutboxEventTable
            .selectAll()
            .where { OutboxEventTable.status eq EventMatchStatus.FAILED.wire }
            .count()

    /** 事件行读面（IT 断言 / 排障 / 站内信事件元数据反查——eventType + taskId 取值源） */
    fun findByEventId(eventId: String): OutboxEventRow? =
        OutboxEventTable
            .selectAll()
            .where { OutboxEventTable.eventId eq eventId }
            .limit(1)
            .firstOrNull()
            ?.let(OutboxEventRow::of)

    /** 留存清理批删（§6-2——审计三段同批时间窗，断链防护；N3 批新增） */
    fun purgeCreatedBefore(
        cut: OffsetDateTime,
        batch: Int,
    ): Int =
        OutboxEventTable.deleteWhere {
            OutboxEventTable.id inSubQuery
                OutboxEventTable
                    .select(OutboxEventTable.id)
                    .where { OutboxEventTable.createTime less cut }
                    .orderBy(OutboxEventTable.id to SortOrder.ASC)
                    .limit(batch)
        }

    // ------------------------------------------------------------------ internals

    /** 拾取谓词：待匹配（三态 + 切片 A 旧值）∧ 到期（next_match_at NULL = 立即到期，§2.5.4 认领谓词） */
    private fun pickableAndDue(now: OffsetDateTime) =
        (OutboxEventTable.status inList EventMatchStatus.PICKABLE) and
            (OutboxEventTable.nextMatchAt.isNull() or (OutboxEventTable.nextMatchAt lessEq now))

    private fun toOffsetDateTime(instant: Instant): OffsetDateTime =
        OffsetDateTime.ofInstant(JavaInstant.ofEpochMilli(instant.toEpochMilliseconds()), ZoneOffset.UTC)
}
