package dev.yidafu.kortex.runtime.formdata.core.query

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import java.time.OffsetDateTime
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 批量摘要（工单工作台读面核心设计 §2-3-4——两 IN + 端口一次富化装配；≤50 超限 42201 FieldError
 * businessKeys；空入参恒空数组不查库——原仓 summaries early return 承接）。
 * C9：slaKey 批量富化接通（FormSnapshotApi.snapshotsOf 批读——发布配置声明投影列；端口缺位/
 * 异常 = 空映射不造值，slaDegraded 语义归投影标记臂）。
 */

@Service
class DocumentSummaryService(
    private val orderRepo: WorkOrderRepository,
    private val enricher: DeadlineMarkEnricher,
    @Autowired(required = false) private val snapshotApi: FormSnapshotApi? = null,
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
            return SummaryResult(emptyList(), DeadlineMarkEnricher.Marks(emptyMap(), emptySet(), false), emptyMap())
        }
        val rows = orderRepo.findByBusinessKeys(businessKeys)
        val marks = enricher.enrich(rows, now)
        return SummaryResult(rows, marks, slaKeysOf(businessKeys))
    }

    /** slaKey 批量投影（快照批读 → 发布配置声明；端口缺位/异常 runCatching 降级空映射不造值） */
    private fun slaKeysOf(businessKeys: List<String>): Map<String, String> {
        val api = snapshotApi ?: return emptyMap()
        return runCatching {
            api
                .snapshotsOf(businessKeys)
                .mapValues {
                    it.value.publishConfig.slaKey
                        .orEmpty()
                }.filterValues { it.isNotEmpty() }
        }.getOrDefault(emptyMap())
    }

    /** 摘要结果（rows + 富化 + slaKey 按 businessKey——web 层 DocumentSummary 投影源） */
    data class SummaryResult(
        val rows: List<WorkOrderRow>,
        val marks: DeadlineMarkEnricher.Marks,
        val slaKeys: Map<String, String>,
    )
}
