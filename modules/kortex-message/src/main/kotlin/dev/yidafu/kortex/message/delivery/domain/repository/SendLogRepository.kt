package dev.yidafu.kortex.message.delivery.domain.repository

import dev.yidafu.kortex.message.api.SendResult
import dev.yidafu.kortex.message.delivery.domain.table.OutboxMessageRow
import dev.yidafu.kortex.message.delivery.domain.table.SendLogRow
import dev.yidafu.kortex.message.delivery.domain.table.SendLogTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.max
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Repository

/*
 * 发送日志仓（消息通知域核心设计 §2.5.7 delivery/domain/repository 行为面：append 仅生效尝试
 * ——attempt_no = max(attempt_no)+1 对消息单调〔§2.5.10⑦，同事务内取号防并发双 1〕；
 * 审计尝试链读面；stats 24h 成功率与渠道分布计数源；留存清理批删 §6-2）。仓不发起新事务。
 */
@Repository
class SendLogRepository {
    /**
     * 追加一条生效尝试日志（§2.5.5——SUCCESS/FAIL 各一式；attempt_no 同事务 max+1 单调取号）。
     * 作废尝试（回写被拒/续期失败）不进本方法（调用方 applied>0 守卫）。
     */
    fun append(
        message: OutboxMessageRow,
        result: SendResult,
        sentAt: OffsetDateTime,
    ) {
        val attemptNo = nextAttemptNo(message.id)
        SendLogTable.insert { row ->
            row[SendLogTable.tenantId] = message.tenantId
            row[SendLogTable.uniqueId] = message.uniqueId
            row[SendLogTable.messageId] = message.id
            row[SendLogTable.eventId] = message.eventId
            row[SendLogTable.businessKey] = message.businessKey
            row[SendLogTable.traceId] = message.traceId
            row[SendLogTable.ruleKey] = message.ruleKey
            row[SendLogTable.templateKey] = message.templateKey
            row[SendLogTable.channelKey] = message.channelKey
            row[SendLogTable.recipientId] = message.recipientId
            row[SendLogTable.attemptNo] = attemptNo
            row[SendLogTable.result] = if (result.success) SendLogRow.RESULT_SUCCESS else SendLogRow.RESULT_FAIL
            row[SendLogTable.errorCode] = result.errorCode
            row[SendLogTable.errorMessage] = result.detail?.take(512)
            row[SendLogTable.sentAt] = sentAt
            row[SendLogTable.createTime] = sentAt
        }
    }

    /** 尝试链升序（审计详情 attempts 升序，§2.6.1 #17） */
    fun listByMessageId(messageId: Long): List<SendLogRow> =
        SendLogTable
            .selectAll()
            .where { SendLogTable.messageId eq messageId }
            .orderBy(SendLogTable.attemptNo to SortOrder.ASC, SendLogTable.id to SortOrder.ASC)
            .map(SendLogRow::of)

    /** 24h 窗口尝试计数（成功/失败对——successRate24h 口径，§2.6.1 #10） */
    fun countAttemptsSince(since: OffsetDateTime): Pair<Long, Long> {
        val countExpr = SendLogTable.id.count()
        val rows =
            SendLogTable
                .select(SendLogTable.result, countExpr)
                .where { SendLogTable.sentAt greaterEq since }
                .groupBy(SendLogTable.result)
        var success = 0L
        var failed = 0L
        rows.forEach { row ->
            val value = row[countExpr]
            if (row[SendLogTable.result] == SendLogRow.RESULT_SUCCESS) success = value else failed = value
        }
        return success to failed
    }

    /** 今日按渠道发送分布（sentTodayByChannel——SENT 结果行按渠道计数，§2.6.1 #10） */
    fun countSentSinceByChannel(since: OffsetDateTime): Map<String, Long> {
        val countExpr = SendLogTable.id.count()
        return SendLogTable
            .select(SendLogTable.channelKey, countExpr)
            .where {
                (SendLogTable.sentAt greaterEq since) and (SendLogTable.result eq SendLogRow.RESULT_SUCCESS)
            }.groupBy(SendLogTable.channelKey)
            .associate { it[SendLogTable.channelKey] to it[countExpr] }
    }

    /** 单渠道 24h 窗口尝试计数（渠道 usage deliveryLast24h{sent,failed}——§2.6.1 #14） */
    fun countAttemptsByChannelSince(
        channelKey: String,
        since: OffsetDateTime,
    ): Pair<Long, Long> {
        val countExpr = SendLogTable.id.count()
        val rows =
            SendLogTable
                .select(SendLogTable.result, countExpr)
                .where {
                    (SendLogTable.channelKey eq channelKey) and (SendLogTable.sentAt greaterEq since)
                }.groupBy(SendLogTable.result)
        var success = 0L
        var failed = 0L
        rows.forEach { row ->
            val value = row[countExpr]
            if (row[SendLogTable.result] == SendLogRow.RESULT_SUCCESS) success = value else failed = value
        }
        return success to failed
    }

    /** 留存清理批删（§6-2——审计三段同批时间窗，断链防护） */
    fun purgeCreatedBefore(
        cut: OffsetDateTime,
        batch: Int,
    ): Int =
        SendLogTable.deleteWhere {
            SendLogTable.id inSubQuery
                SendLogTable
                    .select(SendLogTable.id)
                    .where { SendLogTable.createTime less cut }
                    .orderBy(SendLogTable.id to SortOrder.ASC)
                    .limit(batch)
        }

    // ------------------------------------------------------------------ internals

    private fun nextAttemptNo(messageId: Long): Int {
        val maxExpr = SendLogTable.attemptNo.max()
        val max =
            SendLogTable
                .select(maxExpr)
                .where { SendLogTable.messageId eq messageId }
                .firstOrNull()
                ?.get(maxExpr)
        return (max ?: 0) + 1
    }
}
