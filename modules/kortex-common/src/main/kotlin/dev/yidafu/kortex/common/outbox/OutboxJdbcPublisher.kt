package dev.yidafu.kortex.common.outbox

import dev.yidafu.kortex.common.db.table.OutboxEventTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * 发件箱 JDBC 实现：随调用方事务 insert kx_outbox_event（MANDATORY——无活动事务即 error，
 * 消灭「事件静默丢失」形态；表单域 §2.4-9 双档机制的持久化档）。
 */
@Component
class OutboxJdbcPublisher : OutboxPublisher {
    private val log = LoggerFactory.getLogger(OutboxJdbcPublisher::class.java)

    override fun publish(event: KEvent) {
        // MANDATORY 语义：无活动 Exposed 事务 = 调用面配错，显式失败不降级（对齐表单域 §2.4-9）
        val activeTx = TransactionManager.currentOrNull()
        checkNotNull(activeTx) {
            "OutboxPublisher.publish 须在事务内调用（MANDATORY）：eventType=${event.eventType} eventId=${event.eventId}"
        }
        val now = OffsetDateTime.now()
        OutboxEventTable.insert {
            it[eventId] = event.eventId
            it[eventType] = event.eventType
            it[occurredAt] = OffsetDateTime.parse(event.occurredAt)
            it[actorSnapshot] = event.actor
            it[payload] = event.payload
            it[traceId] = event.traceId
            it[businessKey] = event.businessKey
            it[formKey] = event.formKey
            it[docVersion] = event.docVersion
            it[status] = OUTBOX_STATUS_PENDING
            it[createTime] = now
        }
        log.debug("outbox event published: {} ({})", event.eventType, event.eventId)
    }

    companion object {
        /** 入箱初始状态（消费匹配状态机随消息域 N3 批扩展） */
        const val OUTBOX_STATUS_PENDING = "PENDING"
    }
}
