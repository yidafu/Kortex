package dev.yidafu.kortex.runtime.formdata.core.query

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import java.time.OffsetDateTime
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 批量摘要（工单工作台读面核心设计 §2-3-4——两 IN + 端口一次富化装配；≤50 超限 42201 FieldError
 * businessKeys；空入参恒空数组不查库——原仓 summaries early return 承接）。
 */

@Service
class DocumentSummaryService(
    private val orderRepo: WorkOrderRepository,
    private val enricher: DeadlineMarkEnricher,
) {
    companion object {
        const val SUMMARY_LIMIT = 50
    }

    /** 批量摘要（不在册键不出结果集——主表 IN 一次取全为权威行集） */
    @Transactional(readOnly = true)
    fun summaries(
        businessKeys: List<String>,
        now: OffsetDateTime = OffsetDateTime.now(),
    ): SummaryResult {
        if (businessKeys.size > SUMMARY_LIMIT) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "businessKeys 超限：${businessKeys.size} > $SUMMARY_LIMIT",
                listOf(FieldIssue("businessKeys", "批量上限 $SUMMARY_LIMIT")),
            )
        }
        if (businessKeys.isEmpty()) {
            return SummaryResult(emptyList(), DeadlineMarkEnricher.Marks(emptyMap(), emptySet(), false))
        }
        val rows = orderRepo.findByBusinessKeys(businessKeys)
        val marks = enricher.enrich(rows, now)
        return SummaryResult(rows, marks)
    }

    /** 摘要结果（rows + 富化——web 层 DocumentSummary 投影源；slaKey 批量富化挂账 FormSnapshotApi 批读端口） */
    data class SummaryResult(
        val rows: List<WorkOrderRow>,
        val marks: DeadlineMarkEnricher.Marks,
    )
}
