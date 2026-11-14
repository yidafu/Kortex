package dev.yidafu.kortex.sla.infra

import dev.yidafu.kortex.runtime.api.SlaDocumentProjection
import dev.yidafu.kortex.runtime.api.SlaProjectionPort
import dev.yidafu.kortex.sla.clock.domain.repository.WoDeadlineRepository
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/*
 * SLA 投影读端口生产实现（切片 C9——工单工作台读面 §2-8 端口表的 SLA 侧权威臂；消费 = runtime
 * DocumentListService BREACHED 过滤交集 + DeadlineMarkEnricher 批装富化）。数据源 = kx_wo_deadline
 * 单行表标记位列（SLA域核心设计 §3.1「投影标记补位」）：
 *   mark  = OVERDUE（overdue_at 超期标记位）∨ URGED（urged_at 催办占用位）∨ null（无标记）；
 *   conclusion = ON_TIME/OVERDUE/NONE 词表（writeConclusionAuto 落标列——终态行 INVALID 携结论出参）；
 *   escalated = escalated_at 在场（TTR 越限「已升级」）。
 * 键过滤族谓词与 mark 同源（标记位口径——分钟级轮询落标后的权威态，扫描窗口期差异为设计姿态
 * §1.2-3）；UPCOMING 窗口 = [now, now+24h) 未越限未超期（SLA域 §2.5.4 谓词单源）。
 * EXTENSION_PENDING 不在本域（runtime 本域延期申请存在性——DeadlineMarkComposer 优先臂）。
 */

@Component
class SlaProjectionAdapter(
    private val repository: WoDeadlineRepository,
    private val clock: Clock,
) : SlaProjectionPort {
    /** 投影过滤键集（UPCOMING/BREACHED/OVERDUE 三档词表；UNKNOWN 词 = 空集不猜；只读短事务自持） */
    @Transactional(readOnly = true)
    override fun businessKeysByFilter(filter: String): Set<String> =
        when (filter) {
            FILTER_BREACHED -> repository.businessKeysBreached()
            FILTER_OVERDUE -> repository.businessKeysOverdue()
            FILTER_UPCOMING -> repository.businessKeysUpcoming(now(), nowPlus24h())
            else -> emptySet()
        }

    /** 批量投影（页内批装 ≤50；行缺席 = 不入 map——消费侧 degraded/主表直判降级面承接；只读自持可并入调用方事务） */
    @Transactional(readOnly = true)
    override fun projectionsOf(businessKeys: Collection<String>): Map<String, SlaDocumentProjection> =
        repository
            .findByBusinessKeys(businessKeys)
            .associate { row -> row.businessKey to projectionOf(row) }

    /** 投影行装配（含 INVALID 终态行——结论列随止表落值，详情 deadline 段消费） */
    private fun projectionOf(row: dev.yidafu.kortex.sla.clock.domain.table.WoDeadlineRow): SlaDocumentProjection =
        SlaDocumentProjection(
            conclusion = row.conclusion?.name,
            escalated = row.escalatedAt != null,
            mark = markOf(row),
        )

    /** 投影标记（超期标记位优先于催办占用位——两标记并存时 OVERDUE 强语义胜出） */
    private fun markOf(row: dev.yidafu.kortex.sla.clock.domain.table.WoDeadlineRow): String? =
        when {
            row.overdueAt != null -> MARK_OVERDUE
            row.urgedAt != null -> MARK_URGED
            else -> null
        }

    private fun now(): OffsetDateTime = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)

    private fun nowPlus24h(): OffsetDateTime = now().plusHours(UPCOMING_WINDOW_HOURS)

    companion object {
        const val FILTER_UPCOMING = "UPCOMING"
        const val FILTER_BREACHED = "BREACHED"
        const val FILTER_OVERDUE = "OVERDUE"
        const val MARK_OVERDUE = "OVERDUE"
        const val MARK_URGED = "URGED"

        /** UPCOMING 窗口宽度（SLA域 §2.5.4——[now, now+24h) 未越限未超期谓词单源） */
        const val UPCOMING_WINDOW_HOURS = 24L
    }
}
