package dev.yidafu.kortex.message.delivery.web.mapper

import dev.yidafu.kortex.message.api.model.AuditEventSegment
import dev.yidafu.kortex.message.api.model.AuditMessage
import dev.yidafu.kortex.message.api.model.AuditMessagePage
import dev.yidafu.kortex.message.api.model.DeadLetter
import dev.yidafu.kortex.message.api.model.DeadLetterPage
import dev.yidafu.kortex.message.api.model.MessageAuditDetail
import dev.yidafu.kortex.message.api.model.MessageStatsSummary as WireMessageStatsSummary
import dev.yidafu.kortex.message.api.model.SendAttempt
import dev.yidafu.kortex.message.delivery.core.AuditDetailView
import dev.yidafu.kortex.message.delivery.core.AuditMessageView
import dev.yidafu.kortex.message.delivery.core.MessageStatsSummary
import dev.yidafu.kortex.message.delivery.domain.table.DeadLetterRow
import dev.yidafu.kortex.message.delivery.domain.table.MessageStatus
import dev.yidafu.kortex.message.delivery.domain.table.OutboxMessageRow
import dev.yidafu.kortex.message.delivery.domain.table.SendLogRow
import dev.yidafu.kortex.message.outbox.domain.table.OutboxEventRow
import java.time.Instant as JavaInstant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant

/*
 * 投递面 wire ↔ 领域映射收口（Mdl* / Wire* ↔ Domain*，规则 6——控制器薄层零映射散落）。
 * 时间载体换轨：领域行 OffsetDateTime（timestamptz D42）↔ 契约 Instant（kotlinx UTC 瞬时）。
 */

/** 领域时刻 → 契约瞬时（UTC） */
fun OffsetDateTime.toKxInstant(): Instant = Instant.fromEpochMilliseconds(toInstant().toEpochMilli())

/** 契约瞬时 → 领域时刻（UTC——createdFrom/createdTo 筛选入参换轨） */
fun Instant.toOffsetDateTime(): OffsetDateTime = OffsetDateTime.ofInstant(JavaInstant.ofEpochMilli(toEpochMilliseconds()), ZoneOffset.UTC)

/** 消息状态 wire 解析（审计 status 筛选——非法值 null = 不过滤，web 薄层宽容） */
fun messageStatusOrNull(wire: String?): MessageStatus? =
    wire?.let { candidate -> MessageStatus.entries.firstOrNull { it.wire == candidate } }

/** 消息段 wire 投影（includeBody = 详情面携带渲染产物 / 列表面 null 减载） */
fun OutboxMessageRow.toWireAudit(
    eventType: String?,
    eventOccurredAt: OffsetDateTime?,
    actorUsername: String?,
    includeBody: Boolean,
): AuditMessage =
    AuditMessage(
        id = id,
        businessKey = businessKey,
        eventId = eventId,
        uniqueId = uniqueId,
        traceId = traceId,
        ruleKey = ruleKey,
        ruleVersion = ruleVersion,
        templateKey = templateKey,
        templateVersion = templateVersion,
        channelKey = channelKey,
        recipientId = recipientId,
        recipientName = recipientName,
        recipientType = AuditMessage.RecipientType.forValue(recipientType),
        title = title,
        body = body.takeIf { includeBody },
        mergeGroupKey = mergeGroupKey,
        status = AuditMessage.Status.forValue(status),
        sendingSince = sendingSince?.toKxInstant(),
        retryCount = retryCount,
        maxRetry = maxRetry,
        nextAttemptAt = nextAttemptAt?.toKxInstant(),
        lastError = lastError,
        sentAt = sentAt?.toKxInstant(),
        manualResent = manualResent,
        eventType = eventType,
        eventOccurredAt = eventOccurredAt?.toKxInstant(),
        actorUsername = actorUsername,
        createTime = createTime.toKxInstant(),
        updateTime = updateTime.toKxInstant(),
    )

fun AuditMessageView.toWireAudit(includeBody: Boolean): AuditMessage =
    message.toWireAudit(eventType, eventOccurredAt, actorUsername, includeBody)

fun Pair<List<AuditMessageView>, Long>.toWireAuditPage(page: Int): AuditMessagePage =
    AuditMessagePage(
        items = first.map { it.toWireAudit(includeBody = false) },
        total = second,
        page = page,
    )

/** 事件段 wire 投影（事件行清理后整段 null——「为什么没收到」排查六步的归因边界） */
fun OutboxEventRow.toWireEvent(): AuditEventSegment =
    AuditEventSegment(
        eventId = eventId,
        eventType = eventType,
        occurredAt = occurredAt.toKxInstant(),
        actorSnapshot = actorSnapshot,
        traceId = traceId,
        businessKey = businessKey,
        formKey = formKey,
        taskId = taskId,
        status = AuditEventSegment.Status.forValue(status),
        matchResult = matchResult,
        matchError = matchError,
        matchRetryCount = matchRetryCount,
    )

/** 尝试行 wire 投影（升序承载由仓层保证） */
fun SendLogRow.toWireAttempt(): SendAttempt =
    SendAttempt(
        attemptNo = attemptNo,
        result = SendAttempt.Result.forValue(result),
        errorCode = errorCode,
        errorMessage = errorMessage,
        sentAt = sentAt.toKxInstant(),
    )

fun AuditDetailView.toWireDetail(): MessageAuditDetail =
    MessageAuditDetail(
        message =
            message.toWireAudit(
                eventType = event?.eventType,
                eventOccurredAt = event?.occurredAt,
                actorUsername = event?.actorSnapshot,
                includeBody = true,
            ),
        event = event?.toWireEvent(),
        attempts = attempts.map { it.toWireAttempt() },
        readStatus = receipt?.readStatus,
        readAt = receipt?.readAt?.toKxInstant(),
    )

fun DeadLetterRow.toWire(): DeadLetter =
    DeadLetter(
        id = id,
        messageId = messageId,
        uniqueId = uniqueId,
        eventId = eventId,
        businessKey = businessKey,
        ruleKey = ruleKey,
        channelKey = channelKey,
        recipientId = recipientId,
        title = title,
        failReason = failReason,
        retryCount = retryCount,
        deadAt = deadAt.toKxInstant(),
        handleStatus = DeadLetter.HandleStatus.forValue(handleStatus),
        handledBy = handledBy,
        handleNote = handleNote,
        handleTime = handleTime?.toKxInstant(),
        createTime = createTime.toKxInstant(),
    )

fun Pair<List<DeadLetterRow>, Long>.toWireDeadLetterPage(page: Int): DeadLetterPage =
    DeadLetterPage(
        items = first.map { it.toWire() },
        total = second,
        page = page,
    )

/** 统计摘要 wire 投影（11 字段 1:1；successRate24h null 态直传） */
fun MessageStatsSummary.toWire(): WireMessageStatsSummary =
    WireMessageStatsSummary(
        total = total,
        pending = pending,
        sending = sending,
        retrying = retrying,
        sentLast24h = sentLast24h,
        dead = dead,
        deadUnhandled = deadUnhandled,
        sentToday = sentToday,
        mergedLast24h = mergedLast24h,
        sentTodayByChannel = sentTodayByChannel,
        successRate24h = successRate24h,
    )
