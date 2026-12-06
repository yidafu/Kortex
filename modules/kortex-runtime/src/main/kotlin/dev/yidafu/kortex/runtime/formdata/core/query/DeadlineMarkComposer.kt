package dev.yidafu.kortex.runtime.formdata.core.query

import dev.yidafu.kortex.runtime.api.SlaDocumentProjection
import dev.yidafu.kortex.runtime.api.SlaProjectionPort
import dev.yidafu.kortex.runtime.formdata.domain.repository.ExtensionRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import java.time.OffsetDateTime
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

/*
 * deadlineMark 合成（工单工作台读面核心设计 §2-11-④——纯函数 WB1 单测对象 + 页内批装富化器）：
 * EXTENSION_PENDING（本域延期 PENDING 存在性——优先级最高）∨ 投影标记（SLA 域判定权威 URGED/OVERDUE）
 * ∨ NONE；端口缺位/异常降级集 = {EXTENSION_PENDING, OVERDUE（主表 deadline_at < now 直判）, NONE}。
 */

/** mark 合成纯函数（§2-11-④ 收口位——原仓 deadlineMarkOf 四态推导的 Kortex2 形态） */
object DeadlineMarkComposer {
    const val EXTENSION_PENDING = "EXTENSION_PENDING"
    const val URGED = "URGED"
    const val OVERDUE = "OVERDUE"
    const val NONE = "NONE"

    fun compose(
        deadlineAt: OffsetDateTime?,
        pendingExtension: Boolean,
        projection: SlaDocumentProjection?,
        degraded: Boolean,
        now: OffsetDateTime,
    ): String =
        when {
            pendingExtension -> {
                EXTENSION_PENDING
            }

            degraded -> {
                if (deadlineAt != null && deadlineAt.isBefore(now)) OVERDUE else NONE
            }

            else -> {
                projection?.mark?.takeIf { it == URGED || it == OVERDUE } ?: NONE
            }
        }
}

/** 页内批装富化器（§2-3-4「两 IN + 端口一次」——延期存在性 IN 一次 + SlaProjectionPort 批装一次） */
@Component
class DeadlineMarkEnricher(
    private val extensionRepo: ExtensionRepository,
    @Autowired(required = false) private val slaPort: SlaProjectionPort? = null,
) {
    /** 富化结果（mark 按 businessKey；escalated 键集投影；degraded = 端口缺位/异常 runCatching 语义） */
    data class Marks(
        val marks: Map<String, String>,
        val escalatedKeys: Set<String>,
        val degraded: Boolean,
    )

    fun enrich(
        rows: List<WorkOrderRow>,
        now: OffsetDateTime,
    ): Marks {
        if (rows.isEmpty()) return Marks(emptyMap(), emptySet(), false)
        val keys = rows.map { it.businessKey }
        val pending = extensionRepo.listPendingBusinessKeys(keys)
        val result = runCatching { slaPort?.projectionsOf(keys) }
        val degraded = slaPort == null || result.isFailure
        val projections = result.getOrNull().orEmpty()
        val deadlineByKey = rows.associate { it.businessKey to it.deadlineAt }
        val marks =
            keys.associateWith { key ->
                DeadlineMarkComposer.compose(deadlineByKey[key], key in pending, projections[key], degraded, now)
            }
        val escalated = projections.filterValues { it.escalated }.keys
        return Marks(marks, escalated, degraded)
    }
}
