package dev.yidafu.kortex.message.core

import dev.yidafu.kortex.message.api.ChannelHealth
import dev.yidafu.kortex.message.api.MessageChannelAdapter
import dev.yidafu.kortex.message.api.OutboundMessage
import dev.yidafu.kortex.message.api.Recipient
import dev.yidafu.kortex.message.api.SendResult
import dev.yidafu.kortex.message.delivery.core.DeliveryModels
import dev.yidafu.kortex.message.infra.MessageTransactions
import dev.yidafu.kortex.message.notification.domain.repository.NotificationInsertCommand
import dev.yidafu.kortex.message.notification.domain.repository.NotificationRepository
import dev.yidafu.kortex.message.notification.domain.table.NotificationRow
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.outbox.domain.repository.OutboxEventRepository
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/*
 * 站内信适配器（消息通知域核心设计 §2.5.3 InSiteChannelAdapter 行——唯一 core 内置渠道 D12；
 * 收编 core/ §2.2 差异行）。send = INSERT kx_notification（idempotent_id = unique_id；UQ 冲突
 * 按幂等成功跳过 M-7）；target_type 推导 = 源事件 task_id 非空 → TODO 否则 DETAIL（起步
 * task_id 恒空 → 恒 DETAIL，推导逻辑保留随任务面批展开 §7-5）；healthCheck 恒 OK（无对端网络）；
 * configSchema = 空字段集声明（站内信无需外部配置）。
 *
 * 事务口径：send 由投递管道在事务外调用（网络 IO 恒事务外 §1.2-7）——站内信「外呼」即单行
 * INSERT，适配器内自开 REQUIRES_NEW 短事务承载（调用方事务状态无关；test-send 直投同路径）。
 * 事件元数据（event_type / task_id）经事件行反查取值（kx_outbox_message 无事件类型列——审计
 * 三段语义天然链路，§2.5.6 event_type 列表筛选锚）；事件行缺位（留存清理先行 / 漂移）降级
 * unknown eventType + DETAIL 深链不阻断投递（「事件行清理后归因 null」同口径，§5.1 N4 ①）。
 */
@Component
class InSiteChannelAdapter(
    private val notificationRepository: NotificationRepository,
    private val outboxEventRepository: OutboxEventRepository,
    private val transactions: MessageTransactions,
    private val clock: MessageClock,
) : MessageChannelAdapter {
    private val log = LoggerFactory.getLogger(InSiteChannelAdapter::class.java)

    override val channelKey: String = CHANNEL_KEY

    override val configSchema: JsonObject? = JsonObject(emptyMap())

    override fun send(
        message: OutboundMessage,
        recipient: Recipient,
    ): SendResult =
        try {
            val (eventType, taskId) = eventMetaOf(message.eventId)
            val inserted =
                transactions.newTx {
                    notificationRepository.insertIdempotent(
                        NotificationInsertCommand(
                            recipientId = recipient.recipientKey,
                            title = message.title,
                            content = message.body,
                            eventType = eventType,
                            businessKey = message.businessKey,
                            targetType = targetTypeOf(taskId),
                            taskId = taskId,
                            sourceLink = null,
                            idempotentId = message.uniqueId,
                        ),
                        clock.now(),
                    )
                }
            if (!inserted) {
                log.info("站内信幂等跳过（uk_notification_idempotent 冲突）uniqueId={}", message.uniqueId)
            }
            SendResult.success()
        } catch (ex: Exception) {
            log.warn("站内信落库失败 uniqueId={}", message.uniqueId, ex)
            SendResult.failure(DeliveryModels.ERR_IN_SITE_INSERT_FAILED, ex.message)
        }

    override fun healthCheck(): ChannelHealth = ChannelHealth(healthy = true, detail = "站内信无对端网络")

    // ------------------------------------------------------------------ internals

    /** 事件元数据反查（eventType / taskId；事件行缺位降级 unknown / null——不阻断投递） */
    private fun eventMetaOf(eventId: String): Pair<String, String?> =
        transactions.readOnly {
            val event = outboxEventRepository.findByEventId(eventId)
            if (event == null) {
                log.warn("源事件行缺位，站内信 event_type 降级 eventId={}", eventId)
                EVENT_TYPE_FALLBACK to null
            } else {
                event.eventType to event.taskId
            }
        }

    /** target_type 推导（task_id 非空 → TODO 否则 DETAIL——推导逻辑保留随任务面批启用，§7-5） */
    private fun targetTypeOf(taskId: String?): String =
        if (taskId.isNullOrBlank()) {
            NotificationRow.TARGET_TYPE_DETAIL
        } else {
            NotificationRow.TARGET_TYPE_TODO
        }

    private companion object {
        const val CHANNEL_KEY = "in-site"
        const val EVENT_TYPE_FALLBACK = "unknown"
    }
}
