package dev.yidafu.kortex.message.notification.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.message.core.MessageErrorCodes.NOTIFICATION_NOT_FOUND
import dev.yidafu.kortex.message.notification.domain.repository.NotificationGroupCount
import dev.yidafu.kortex.message.notification.domain.repository.NotificationQuery
import dev.yidafu.kortex.message.notification.domain.repository.NotificationRepository
import dev.yidafu.kortex.message.notification.domain.table.NotificationRow
import dev.yidafu.kortex.message.outbox.core.MessageClock
import java.time.OffsetDateTime
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 站内信消费面服务（消息通知域核心设计 §2.5.6 NotificationService 行——裁决③ / F-M08-08；
 * 原仓 NotificationService.kt 同名族行为基线）。数据视角收口：全部读写在 recipient = 当前操作人
 * 维度（ActorContext.require().username）；越权/不存在同按 40406 拒绝（不暴露存在性）。
 * 写面唯一入口 = InSiteChannelAdapter（防旁路造数——通知行只由投递管道落库，本服务无写入路径）。
 * 已读回执 = 归属校验先行 + 条件 UPDATE（id + recipient_id + UNREAD 三前置），重复已读幂等（M3）。
 */

/** 通知列表行投影（消费面 wire 前值对象——行 + 分页总数） */
data class NotificationPageView(
    val rows: List<NotificationRow>,
    val total: Long,
)

/** 分类汇总（total + unread + 按 event_type 分组计数，§2.5.6） */
data class NotificationSummaryView(
    val total: Long,
    val unread: Long,
    val groups: List<NotificationGroupCount>,
)

/** 深链解析四元组（jump-target——target_type + business_key / task_id / source_link，§2.5.6） */
data class JumpTargetView(
    val targetType: String,
    val businessKey: String?,
    val taskId: String?,
    val sourceLink: String?,
)

@Service
class NotificationService(
    private val repository: NotificationRepository,
    private val clock: MessageClock,
) {
    /** 列表分页（recipient = 当前操作人维度；四筛选，createTime DESC） */
    @Transactional(rollbackFor = [Exception::class])
    @Suppress("LongParameterList") // 筛选族 = §2.5.6 四筛选 1:1（eventType/readStatus/createdFrom/createdTo + 分页）
    fun page(
        eventType: String?,
        readStatus: String?,
        createdFrom: OffsetDateTime?,
        createdTo: OffsetDateTime?,
        page: Int,
        size: Int,
    ): NotificationPageView {
        val (rows, total) =
            repository.page(
                recipient(),
                NotificationQuery(
                    eventType = eventType,
                    readStatus = readStatus,
                    createdFrom = createdFrom,
                    createdTo = createdTo,
                    page = page.coerceAtLeast(1),
                    size = size.coerceIn(1, MAX_PAGE_SIZE),
                ),
            )
        return NotificationPageView(rows, total)
    }

    /** 分类汇总（total + unread + 分组计数） */
    @Transactional(rollbackFor = [Exception::class])
    fun summary(): NotificationSummaryView {
        val groups = repository.summaryGroups(recipient())
        return NotificationSummaryView(
            total = groups.sumOf { it.total },
            unread = groups.sumOf { it.unread },
            groups = groups,
        )
    }

    /** 未读数角标（轮询） */
    @Transactional(rollbackFor = [Exception::class])
    fun unreadCount(): Long = repository.unreadCount(recipient())

    /** 单条详情（仅接收人可见——越权/不存在同码 40406 拒绝不暴露存在性） */
    @Transactional(rollbackFor = [Exception::class])
    fun get(id: Long): NotificationRow = requireOwned(id)

    /**
     * 单条已读回执（归属校验先行 + 三前置条件 UPDATE；重复已读幂等返回——M3）。
     * 返回 true = 本调用推进 / false = 已读态幂等。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun markRead(id: Long): Boolean {
        val row = requireOwned(id)
        if (row.readStatus == NotificationRow.READ_STATUS_READ) return false
        return repository.markRead(id, recipient(), clock.now())
    }

    /** 批量已读（契约上限 maxItems 200 = spec 面收口；返回推进条数） */
    @Transactional(rollbackFor = [Exception::class])
    fun batchRead(ids: List<Long>): Int = repository.markBatchRead(ids, recipient(), clock.now())

    /** 全部已读（当前操作人维度；返回推进条数） */
    @Transactional(rollbackFor = [Exception::class])
    fun readAll(): Int = repository.markAllRead(recipient(), clock.now())

    /** 深链解析（详情读同权——越权/不存在同码 40406；前端据此路由，起步恒 DETAIL §7-5） */
    @Transactional(rollbackFor = [Exception::class])
    fun jumpTarget(id: Long): JumpTargetView {
        val row = requireOwned(id)
        return JumpTargetView(
            targetType = row.targetType,
            businessKey = row.businessKey,
            taskId = row.taskId,
            sourceLink = row.sourceLink,
        )
    }

    // ------------------------------------------------------------------ internals

    /** 归属校验（id + recipient_id 双键读——null = 不存在或非本人，同码 40406） */
    private fun requireOwned(id: Long): NotificationRow =
        repository.findByIdAndRecipient(id, recipient())
            ?: throw KortexException(NOTIFICATION_NOT_FOUND, "通知不存在：$id")

    /** 数据视角收口：recipient = 当前操作人（ActorContext.require()——缺失身份端点侧 40101） */
    private fun recipient(): String = ActorContext.require().username

    private companion object {
        /** 分页上限（common.yaml SizeParam 平台硬约束 ≤200，RuleService 同款） */
        const val MAX_PAGE_SIZE = 200
    }
}
