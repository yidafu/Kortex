package dev.yidafu.kortex.message.delivery.core

import dev.yidafu.kortex.message.delivery.domain.repository.MessageInsertCommand
import dev.yidafu.kortex.message.delivery.domain.repository.OutboxMessageRepository
import dev.yidafu.kortex.message.delivery.domain.table.MergedEventSummary
import dev.yidafu.kortex.message.delivery.domain.table.MessageStatus
import dev.yidafu.kortex.message.delivery.domain.table.OutboxMessageRow
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.outbox.domain.table.OutboxEventRow
import dev.yidafu.kortex.message.rule.core.RoutedMessage
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant as KxInstant
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption

/*
 * 合并窗口三态白盒单测（行缺失降级防御臂 / 窗口关闭降级 /
 * 同事件重放幂等跳过 / 追加成功；真库 CREATED/APPENDED/DOWNGRADED 端到端 = N3DeliveryPipelineIT
 * 承载，本件收口 fake 仓可驱动的防御臂）。append internal = 白盒测试面（OutboxMatcher.markFailed 同口径）。
 */
class MergeWindowServiceTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val now: OffsetDateTime = OffsetDateTime.ofInstant(Instant.parse("2026-11-18T08:00:00Z"), ZoneOffset.UTC)

        fun event(): OutboxEventRow =
            OutboxEventRow(
                id = 1L,
                tenantId = "DEFAULT",
                eventId = "e-1",
                eventType = "workorder.overdue",
                occurredAt = now,
                actorSnapshot = null,
                payload = JsonObject(emptyMap()),
                traceId = null,
                businessKey = "BK-1",
                formKey = null,
                taskId = null,
                docVersion = null,
                status = "PENDING_MATCH",
                matchResult = null,
                matchError = null,
                matchRetryCount = 0,
                nextMatchAt = null,
                createTime = now,
            )

        fun draft(eventId: String = "e-2"): RoutedMessage =
            RoutedMessage(
                eventId = eventId,
                businessKey = "BK-1",
                traceId = null,
                occurredAt = now,
                ruleKey = "default-wo-overdue",
                ruleVersion = 1,
                templateKey = "tpl-wo-overdue",
                templateVersion = 1,
                channelKey = "in-site",
                recipientId = "alice",
                recipientName = null,
                recipientType = "TO",
                title = "超期单",
                body = "正文",
                sendMode = "MERGE",
                mergeWindowSec = 300,
            )

        fun row(
            status: String,
            merged: List<MergedEventSummary>?,
        ): OutboxMessageRow =
            OutboxMessageRow(
                id = 9L,
                tenantId = "DEFAULT",
                uniqueId = "merge-key",
                eventId = "e-0",
                businessKey = null,
                traceId = null,
                ruleKey = "default-wo-overdue",
                ruleVersion = 1,
                templateKey = "tpl",
                templateVersion = 1,
                channelKey = "in-site",
                recipientId = "alice",
                recipientName = null,
                recipientType = "TO",
                title = "主",
                body = "主正文",
                mergeGroupKey = "merge-key",
                mergedEvents = merged,
                status = status,
                sendingSince = null,
                retryCount = 0,
                maxRetry = 5,
                nextAttemptAt = now,
                lastError = null,
                sentAt = null,
                manualResent = false,
                createTime = now,
                updateTime = now,
            )

        fun service(repo: FakeMessageRepository): MergeWindowService = MergeWindowService(repo, MessageClock(Clock.systemUTC()))

        test("窗口缺位降级——非 MERGE 草稿（mergeWindowSec null）直降独立消息") {
            val repo = FakeMessageRepository()
            val draft = draft().copy(mergeWindowSec = null)
            service(repo).appendOrInsert(draft, event(), 5) shouldBe MergeOutcome.DOWNGRADED
            withClue("零落库尝试") { repo.mergeInsertResult shouldBe false }
        }

        test("首事件建行 CREATED——insertMergeRow 命中") {
            val repo = FakeMessageRepository()
            repo.mergeInsertResult = true
            service(repo).appendOrInsert(draft(), event(), 5) shouldBe MergeOutcome.CREATED
            repo.appended.shouldBeNull()
        }

        test("清单缺位追加——merged_events NULL orEmpty 归一边") {
            val repo = FakeMessageRepository()
            repo.mergeInsertResult = false
            repo.existingRow = row(MessageStatus.PENDING.wire, null)
            service(repo).append("merge-key", draft(), now) shouldBe MergeOutcome.APPENDED
            repo.appended?.size shouldBe 1
        }

        test("空清单追加——merged_events 空列表短路边（any 零 lambda 调用）") {
            val repo = FakeMessageRepository()
            repo.mergeInsertResult = false
            repo.existingRow = row(MessageStatus.PENDING.wire, emptyList())
            service(repo).append("merge-key", draft(), now) shouldBe MergeOutcome.APPENDED
            val appended = repo.appended ?: error("应追加")
            appended.size shouldBe 1
            appended[0].eventId shouldBe "e-2"
        }

        test("窗口关闭降级——行已发送（非 PENDING）不追加") {
            val repo = FakeMessageRepository()
            repo.mergeInsertResult = false
            repo.existingRow =
                row(MessageStatus.SENT.wire, listOf(MergedEventSummary("e-0", KxInstant.parse("2026-11-18T07:00:00Z"), "主")))
            service(repo).appendOrInsert(draft(), event(), 5) shouldBe MergeOutcome.DOWNGRADED
            withClue("关闭窗口零追加") { repo.appended.shouldBeNull() }
        }

        test("行缺失防御臂——insertIgnore 冲突后行被清理极端态降级独立消息") {
            val repo = FakeMessageRepository()
            repo.mergeInsertResult = false
            repo.existingRow = null
            service(repo).appendOrInsert(draft(), event(), 5) shouldBe MergeOutcome.DOWNGRADED
            repo.appended.shouldBeNull()
        }

        test("同事件重放幂等跳过——merged_events 已含该 eventId 不重复追加") {
            val repo = FakeMessageRepository()
            repo.mergeInsertResult = false
            repo.existingRow =
                row(
                    MessageStatus.PENDING.wire,
                    listOf(MergedEventSummary("e-2", KxInstant.parse("2026-11-18T07:00:00Z"), "超期单")),
                )
            service(repo).append("merge-key", draft(), now) shouldBe MergeOutcome.APPENDED
            withClue("重放零追加") { repo.appended.shouldBeNull() }
        }

        test("窗口内追加——PENDING 行级锁读改写成功") {
            val repo = FakeMessageRepository()
            repo.mergeInsertResult = false
            repo.existingRow =
                row(
                    MessageStatus.PENDING.wire,
                    listOf(MergedEventSummary("e-0", KxInstant.parse("2026-11-18T07:00:00Z"), "主")),
                )
            service(repo).append("merge-key", draft(), now) shouldBe MergeOutcome.APPENDED
            val appended = repo.appended ?: error("应追加")
            appended.size shouldBe 2
            appended[1].eventId shouldBe "e-2"
            appended[1].summary shouldBe "超期单"
        }
    })

/** 可编排 fake 仓（仅覆盖 MergeWindowService 消费面——真库面由 IT 承载） */
private class FakeMessageRepository : OutboxMessageRepository() {
    var existingRow: OutboxMessageRow? = null
    var mergeInsertResult: Boolean = false
    var appended: List<MergedEventSummary>? = null

    override fun insertMergeRow(
        cmd: MessageInsertCommand,
        tenantId: String,
        nextAttemptAt: OffsetDateTime,
        now: OffsetDateTime,
    ): Boolean = mergeInsertResult

    override fun lockByUniqueId(
        uniqueId: String,
        forUpdate: ForUpdateOption,
    ): OutboxMessageRow? = existingRow

    override fun appendMergedEvents(
        mergeGroupKey: String,
        summaries: List<MergedEventSummary>,
        now: OffsetDateTime,
    ): Int {
        appended = summaries
        return 1
    }
}
