package dev.yidafu.kortex.sla.infra

import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.sla.api.SlaDocumentReadPort
import dev.yidafu.kortex.sla.api.TaskQueryPort
import dev.yidafu.kortex.sla.clock.core.TaskClockService
import dev.yidafu.kortex.sla.clock.domain.repository.TaskDeadlineRepository
import dev.yidafu.kortex.sla.clock.domain.repository.WoDeadlineRepository
import dev.yidafu.kortex.sla.clock.domain.repository.WoDeadlineRepository.ScannerActor
import dev.yidafu.kortex.sla.clock.domain.table.TaskDeadlineRow
import dev.yidafu.kortex.sla.clock.domain.table.WoDeadlineRow
import dev.yidafu.kortex.sla.core.SlaEvent
import dev.yidafu.kortex.sla.core.SlaEventPublisher
import dev.yidafu.kortex.sla.core.SlaEvents
import dev.yidafu.kortex.sla.policy.domain.repository.SlaPolicyRepository
import dev.yidafu.kortex.sla.policy.domain.table.ClockType
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * 段级失败注入端口（2026-11-15 测试可信度审查：原 `internal var segmentFailure` 是生产类上
 * 运行时可写的测试后门，改为构造期绑定的只读端口）。生产 Spring 上下文不注册该 bean，
 * ObjectProvider.ifAvailable 恒 null，行为与原「恒 null」等价；IT 用 FixedProvider 显式装配。
 */
fun interface SegmentFailureHook {
    fun beforeSegment(segment: Int)
}

/*
 * 单据时钟扫描器（§2.5.1 四段前三——① 催办 / ② 超期 / ③ TTR 越限两分支；④ TTO 随 S6、
 * ⑤ 首响随 C9 P6.6）。段间独立 runCatching（单段失败不拖整轮——原仓 DeadlineScanner.scanOnce
 * 两段 + SlaScanScheduler.scanOnce 三段语义的合并保留）；逐行独立短事务 REQUIRES_NEW（单行失败
 * 不阻塞整轮）；幂等主闸 = CAS 落标（markUrged 列间原子占用 / markOverdue / markTtrEscalated，
 * 0 行不发事件不记审计——scanEmit CAS 计数闸）；游标 id 分页每轮复位（批 200 / 50 页上限）。
 * 就绪门 = ApplicationReadyEvent 后开扫（@Scheduled 先于迁移 runner 防护——IdempotencyCleanupJob 先例）。
 * ③B DURATION 分支页内权威判定需单据维度读端口（§7-15 裁定②）——端口缺位期分支跳过
 * （预滤上界仍在，接线批生效），挂账 C9 P6.4。
 */
@Component
@Suppress("LongParameterList") // 扫描器装配面十二参 = 段间协作定式（仓×3/日历/任务钟/出站/审计/读端口×2/配置/钟/事务/失败注入端口）——拆桩反而割裂，WorkforceApiImpl 先例
class DeadlineScanScheduler(
    private val repository: WoDeadlineRepository,
    private val policyRepository: SlaPolicyRepository,
    private val calendar: dev.yidafu.kortex.sla.clock.core.BusinessCalendar,
    private val taskDeadlineRepository: TaskDeadlineRepository,
    private val taskClockService: TaskClockService,
    private val publisher: SlaEventPublisher,
    private val auditProvider: ObjectProvider<AuditRecorder>,
    private val documentReadProvider: ObjectProvider<SlaDocumentReadPort>,
    private val taskQueryProvider: ObjectProvider<TaskQueryPort>,
    private val properties: SlaProperties,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
    private val segmentFailureHookProvider: ObjectProvider<SegmentFailureHook>? = null,
) {
    private val log = LoggerFactory.getLogger(DeadlineScanScheduler::class.java)

    /** 扫描读事务（REQUIRED——跟随调度线程无外层事务即自起短事务） */
    private val readTx = TransactionTemplate(transactionManager)

    /** 单行落标短事务（REQUIRES_NEW——单行失败不阻塞整轮，原仓 DeadlineScanner.kt:56-59 同构） */
    private val shortTx =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionTemplate.PROPAGATION_REQUIRES_NEW
        }

    @Volatile
    private var ready = false

    private var documentReadAbsentLogged = false

    @EventListener(ApplicationReadyEvent::class)
    fun markReady() {
        ready = true
    }

    /** 每分钟节奏（kortex.sla.scan.deadline-cron 缺省 0 * * * * ?——cron 分开可配随 S4 升级链扫描器） */
    @Scheduled(cron = "\${kortex.sla.scan.deadline-cron:0 * * * * ?}")
    fun scan() {
        if (!properties.scanEnabled || !ready) return
        scanOnce()
    }

    /** 测试直调入口（scan.enabled=false 关停键——IT 断言面；段间独立 runCatching 同 scan()） */
    fun scanOnce() {
        val now = nowOf()
        runSegment(URGE_SEGMENT) { scanUrges(now) }
        runSegment(OVERDUE_SEGMENT) { scanOverdues(now) }
        runSegment(TTR_SEGMENT) { scanTtrBreaches(now) }
        runSegment(RESPONSE_SEGMENT) { scanResponseBreaches(now) } // ⑤ 首响越限（R11——armed 行谓词）
        runSegment(TTO_SEGMENT) { scanTtoBreaches(now) } // ④ TTO 越限（S6——时钟行口径快照判定）
        runSegment(SWEEP_SEGMENT) { sweepStopped(now) } // ④ 止表兜底（活体复查——TaskQueryPort 缺位跳过）
    }

    /**
     * 段级执行（段间独立 runCatching——单段失败不拖整轮，§2.5.1 合并保留语义）。
     * [segmentFailureHookProvider] = 构造器注入的段失败端口（生产无 bean → 恒 null）；
     * 段间隔离语义（前段失败后段照扫）由 IT 注入钩子直测，生产面不暴露任何可写状态。
     */
    private fun runSegment(
        segment: Int,
        block: () -> Unit,
    ) {
        runCatching {
            segmentFailureHookProvider?.ifAvailable?.beforeSegment(segment)
            block()
        }.onFailure { log.warn("SLA 扫描段 {} 失败", segment, it) }
    }

    // ============ ① 催办：提前量窗口 + 截止值防重（idx_wo_deadline_scan） ============
    private fun scanUrges(now: OffsetDateTime) {
        val until = now.plus(properties.urgeLeadMinutes.toLong(), ChronoUnit.MINUTES)
        var cursor = 0L
        var pages = 0
        while (pages < MAX_SCAN_PAGES) {
            val page = read { repository.scanDueUrges(now, until, cursor, properties.scanBatchSize) }
            if (page.isEmpty()) break
            for (row in page) {
                short {
                    if (repository.markUrged(row.businessKey, now) > 0) {
                        val eventId =
                            SlaEvents.deadlineEventId(row.businessKey, row.deadlineAtInstantMillis(), SlaEvents.DEADLINE_URGE)
                        publisher.publish(
                            SlaEvent(
                                SlaEvents.DEADLINE_URGE,
                                eventId,
                                row.businessKey,
                                now,
                                payloadOf(row, now),
                            ),
                        )
                        audit(SlaEvents.DEADLINE_URGE, row.businessKey)
                    }
                }
            }
            cursor = page.last().id
            pages++
            if (page.size < properties.scanBatchSize) break
        }
    }

    // ============ ② 超期：deadline_at < now + overdue_at 一次 CAS ============
    private fun scanOverdues(now: OffsetDateTime) {
        var cursor = 0L
        var pages = 0
        while (pages < MAX_SCAN_PAGES) {
            val page = read { repository.scanDueOverdues(now, cursor, properties.scanBatchSize) }
            if (page.isEmpty()) break
            for (row in page) {
                short {
                    if (repository.markOverdue(row.businessKey, now) > 0) {
                        val eventId =
                            SlaEvents.deadlineEventId(row.businessKey, row.deadlineAtInstantMillis(), SlaEvents.DEADLINE_OVERDUE)
                        publisher.publish(
                            SlaEvent(
                                SlaEvents.DEADLINE_OVERDUE,
                                eventId,
                                row.businessKey,
                                now,
                                payloadOf(row, now),
                            ),
                        )
                        audit(SlaEvents.DEADLINE_OVERDUE, row.businessKey)
                    }
                }
            }
            cursor = page.last().id
            pages++
            if (page.size < properties.scanBatchSize) break
        }
    }

    // ============ ③ TTR 越限两分支（绝对时点 SQL 预滤 / DURATION 反解预滤，页内权威判定） ============
    private fun scanTtrBreaches(now: OffsetDateTime) {
        val policies = read { policyRepository.listEnabled() }.associateBy { it.slaKey }

        // 分支 A：绝对时点——deadline_at < now 索引预滤，页内 ABSOLUTE 行判定（落标即出窗，候选集有界）
        var cursor = 0L
        var pages = 0
        while (pages < MAX_SCAN_PAGES) {
            val page = read { repository.scanTtrBreachCandidatesAfter(now, cursor, properties.scanBatchSize) }
            if (page.isEmpty()) break
            page.forEach { row -> markIfAbsoluteBreach(row, policies, now) }
            cursor = page.last().id
            pages++
            if (page.size < properties.scanBatchSize) break
        }

        // 分支 B：DURATION——next_due_at 反解预滤；页内工作时长 + 挂起精确判定（预滤仅候选上界）
        val documentRead = documentReadProvider.ifAvailable
        if (documentRead == null) {
            logOnceDocumentReadAbsent()
            return
        }
        cursor = 0L
        pages = 0
        while (pages < MAX_SCAN_PAGES) {
            val page = read { repository.scanTtrDurationCandidatesAfter(now, cursor, properties.scanBatchSize) }
            if (page.isEmpty()) break
            val dims = documentRead.byBusinessKeys(page.map { it.businessKey })
            page.forEach { row -> markIfDurationBreach(row, dims, policies, now) }
            cursor = page.last().id
            pages++
            if (page.size < properties.scanBatchSize) break
        }
    }

    /** 分支 A 页内判定（挂起跳过 / 策略停用缺位跳过 / 非 ABSOLUTE 交分支 B） */
    private fun markIfAbsoluteBreach(
        row: WoDeadlineRow,
        policies: Map<String, dev.yidafu.kortex.sla.policy.domain.table.SlaPolicyRow>,
        now: OffsetDateTime,
    ) {
        if (row.suspended) return
        val policy = policies[row.slaKey] ?: return
        if (policy.ttrConfig.type == ClockType.ABSOLUTE) markTtrBreach(row, now)
    }

    /** 分支 B 页内判定（口径可计算性 + 单据维度读缺值降级 + 挂起跳过；预滤仅候选上界，权威判定在页内） */
    private fun markIfDurationBreach(
        row: WoDeadlineRow,
        dims: Map<String, dev.yidafu.kortex.sla.api.DocumentDimensions>,
        policies: Map<String, dev.yidafu.kortex.sla.policy.domain.table.SlaPolicyRow>,
        now: OffsetDateTime,
    ) {
        if (row.suspended) return
        val policy = policies[row.slaKey] ?: return
        val spec = policy.ttrConfig
        if (spec.type != ClockType.DURATION || !calendar.resolvable(spec)) return
        val startedAt = dims[row.businessKey]?.startedAt ?: return
        if (calendar.breachedByDuration(spec, parseOf(startedAt), pausedTotalMs = 0L, now = now.toInstant())) {
            markTtrBreach(row, now)
        }
    }

    private fun markTtrBreach(
        row: WoDeadlineRow,
        now: OffsetDateTime,
    ) {
        short {
            if (repository.markTtrEscalated(row.businessKey, now) > 0) {
                publisher.publish(
                    SlaEvent(
                        SlaEvents.TTR_BREACH,
                        SlaEvents.breachEventId(row.businessKey, SlaEvents.TTR_BREACH),
                        row.businessKey,
                        now,
                        payloadOf(row, now),
                    ),
                )
                audit(SlaEvents.TTR_BREACH, row.businessKey)
            }
        }
    }

    private fun payloadOf(
        row: WoDeadlineRow,
        now: OffsetDateTime,
    ): JsonObject =
        buildJsonObject {
            put("businessKey", row.businessKey)
            put("deadlineAt", row.deadlineAt?.toString())
            put("docStatus", row.docStatus.name)
            row.slaKey?.let { put("slaKey", it) }
            put("occurredAt", now.toString())
        }

    // ============ ⑤ 首响越限（R11——armed 行 expected_response_at <= now ∧ 未落标；C9 挂账清偿） ============
    private fun scanResponseBreaches(now: OffsetDateTime) {
        var cursor = 0L
        var pages = 0
        while (pages < MAX_SCAN_PAGES) {
            val page = read { repository.scanResponseBreachesAfter(now, cursor, properties.scanBatchSize) }
            if (page.isEmpty()) break
            for (row in page) {
                short {
                    if (repository.markResponseBreached(row.businessKey, now) > 0) {
                        publisher.publish(
                            SlaEvent(
                                SlaEvents.RESPONSE_BREACH,
                                SlaEvents.breachEventId(row.businessKey, SlaEvents.RESPONSE_BREACH),
                                row.businessKey,
                                now,
                                payloadOf(row, now),
                            ),
                        )
                        audit(SlaEvents.RESPONSE_BREACH, row.businessKey)
                    }
                }
            }
            cursor = page.last().id
            pages++
            if (page.size < properties.scanBatchSize) break
        }
    }

    // ============ ④ TTO 越限（S6——时钟行口径快照判定 + sla.tto.breach 事件携策略动作） ============
    private fun scanTtoBreaches(now: OffsetDateTime) {
        val policies = read { policyRepository.listEnabled() }.associateBy { it.slaKey }
        var cursor = 0L
        var pages = 0
        while (pages < MAX_SCAN_PAGES) {
            val page = read { taskDeadlineRepository.listRunningAfter(cursor, properties.scanBatchSize) }
            if (page.isEmpty()) break
            for (row in page) {
                if (!policies.containsKey(row.slaKey)) continue // 策略停用/缺位——在途保留不推进越限（§2.5.5 段③注记对齐）
                short {
                    if (!taskClockService.breached(row, now)) return@short
                    if (taskDeadlineRepository.markEscalated(row.taskId, now) > 0) {
                        taskDeadlineRepository.markRemind(row.taskId, now) // REMIND 计痕（幂等在 CAS 闸内——一次越限一痕）
                        publisher.publish(ttoBreachEvent(row, policies[row.slaKey], now))
                        audit(SlaEvents.TTO_BREACH, row.businessKey)
                    }
                }
            }
            cursor = page.last().id
            pages++
            if (page.size < properties.scanBatchSize) break
        }
    }

    /** sla.tto.breach 载荷（携 policy tto_breach_action——TtoBreachActionListener 程序动作分发面） */
    private fun ttoBreachEvent(
        row: TaskDeadlineRow,
        policy: dev.yidafu.kortex.sla.policy.domain.table.SlaPolicyRow?,
        now: OffsetDateTime,
    ): SlaEvent =
        SlaEvent(
            SlaEvents.TTO_BREACH,
            SlaEvents.breachEventId(row.taskId, SlaEvents.TTO_BREACH),
            row.businessKey,
            now,
            buildJsonObject {
                put("businessKey", row.businessKey)
                put("taskId", row.taskId)
                put("slaKey", row.slaKey)
                put("instanceId", row.instanceId)
                row.nodeKey?.let { put("nodeKey", it) }
                policy?.let { put("action", it.ttoBreachAction) }
                put("occurredAt", now.toString())
            },
        )

    // ============ ④ 止表兜底（RUNNING ∖ 活动任务集差集 + 止表前活体复查——防快照窗口竞态误止表） ============
    private fun sweepStopped(now: OffsetDateTime) {
        val taskQuery = taskQueryProvider.ifAvailable ?: return // 查询端口缺位 = 兜底跳过（TTO 缺位降级谱）
        val active = HashSet<String>()
        var page = 1
        while (page <= MAX_SCAN_PAGES) {
            val batch = taskQuery.activeTasks(page, properties.scanBatchSize)
            if (batch.isEmpty()) break
            active.addAll(batch)
            if (batch.size < properties.scanBatchSize) break
            page++
        }
        var cursor = 0L
        var pages = 0
        while (pages < MAX_SCAN_PAGES) {
            val rows = read { taskDeadlineRepository.listRunningAfter(cursor, properties.scanBatchSize) }
            if (rows.isEmpty()) break
            for (row in rows) {
                if (row.taskId in active) continue
                // 止表前活体复查（仅可疑行付费一次 getTask——快照窗口竞态误止表防护，G-R1）
                if (taskQuery.getTask(row.taskId) != null) continue
                short {
                    taskDeadlineRepository.stopClock(row.taskId, now, taskClockService.conclude(row))
                }
            }
            cursor = rows.last().id
            pages++
            if (rows.size < properties.scanBatchSize) break
        }
    }

    private fun audit(
        action: String,
        businessKey: String,
    ) {
        auditProvider.ifAvailable?.record(
            AuditEntry(
                action = action,
                businessKey = businessKey,
                actor = ScannerActor.SYSTEM,
            ),
        )
    }

    private fun <T> read(block: () -> T): T = readTx.execute { block() }!!

    private fun short(block: () -> Unit) {
        shortTx.execute { block() }
    }

    private fun logOnceDocumentReadAbsent() {
        if (documentReadAbsentLogged) return
        documentReadAbsentLogged = true
        log.info("SlaDocumentReadPort 缺位——③B DURATION 分支降级跳过（接线批 C9 生效，§7-15 裁定②）")
    }

    private fun nowOf(): OffsetDateTime = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)

    private fun parseOf(raw: String): java.time.Instant = OffsetDateTime.parse(raw).toInstant()

    private fun WoDeadlineRow.deadlineAtInstantMillis(): Long = deadlineAt?.toInstant()?.toEpochMilli() ?: 0L

    companion object {
        /** 游标页上限常量（非配置键——达上限 warn 留痕本轮截断下轮继续，§2.5.7-④） */
        const val MAX_SCAN_PAGES = 50

        const val URGE_SEGMENT = 1
        const val OVERDUE_SEGMENT = 2
        const val TTR_SEGMENT = 3
        const val RESPONSE_SEGMENT = 5
        const val TTO_SEGMENT = 4
        const val SWEEP_SEGMENT = 6
    }
}
