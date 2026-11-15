package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.flow.api.FlowFormReleasePort
import java.time.OffsetDateTime
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 流程表单清单聚合（R15 §12.1#1/§12.2——分页 + status/woType 筛选 → FlowFormSummary 投影）：
 * status 词表 DRAFT/READY/PUBLISHED——PUBLISHED = 已有发布基线（release 台账 latest 非空）；
 * READY = 未发布 ∧ 前六步全就绪（⑦ 联合发布位不计——发布后即 PUBLISHED）；DRAFT = 其余。
 * 规模注记：设计态资产包络（清单量 = 表单定义量，数十级）——单次全量读 + 内存筛选重分页，
 * 规模超限随批重评为仓级筛选（诚实注记，非永久口径）。
 */

/** 清单投影载体（§12.2 FlowFormSummary wire 逐字段同构——core 载体零 wire 依赖） */
data class FlowFormSummaryValue(
    val formKey: String,
    val name: String,
    val woTypeCode: String?,
    val processDefKey: String?,
    val status: String,
    val latestReleaseVersion: Int?,
    val updatedAt: OffsetDateTime,
)

data class FlowFormPageValue(
    val items: List<FlowFormSummaryValue>,
    val page: Int,
    val size: Int,
    val total: Long,
    val totalPages: Int,
)

@Service
class FlowFormListService(
    private val defRepo: FormDefRepository,
    private val readService: FlowFormReadService,
    /** 发布基线查询源（app 装配桥——flow 域恒在场；测试上下文以契约 fake 供给） */
    private val releasePort: FlowFormReleasePort,
) {
    /** 清单（page ≥ 1 / size 1..200 服务层钳制——平台定式；status/woType 可选筛选；仓读面事务边界） */
    @Transactional(readOnly = true)
    fun list(
        page: Int,
        size: Int,
        status: String?,
        woType: String?,
    ): FlowFormPageValue {
        val safePage = page.coerceAtLeast(1)
        val safeSize = size.coerceIn(1, 200)
        // 全量读（updateTime 倒序稳定序）→ 内存 woType/status 筛选 → 重分页
        val (allRows, _) = defRepo.list(1, LIST_FETCH_SIZE, category = null, status = null)
        val filtered =
            allRows
                .filter { woType == null || it.woTypeCode == woType }
                .map { def -> def to statusOf(def.formKey) }
                .filter { status == null || it.second.first == status }
        val total = filtered.size.toLong()
        val items =
            filtered
                .drop((safePage - 1) * safeSize)
                .take(safeSize)
                .map { (def, st) ->
                    FlowFormSummaryValue(
                        formKey = def.formKey,
                        name = def.name,
                        woTypeCode = def.woTypeCode,
                        processDefKey = def.publishConfig.approvalKey,
                        status = st.first,
                        latestReleaseVersion = st.second,
                        updatedAt = def.updateTime,
                    )
                }
        return FlowFormPageValue(items, safePage, safeSize, total, ((total + safeSize - 1) / safeSize).toInt())
    }

    /** status 判定（PUBLISHED = 发布基线在场；READY = 未发布 ∧ 前六步全就绪；DRAFT = 其余） */
    private fun statusOf(formKey: String): Pair<String, Int?> {
        val latest =
            releasePort
                .listReleases(formKey, 1, 1)
                .first
                .firstOrNull()
                ?.releaseVersion
        if (latest != null) return "PUBLISHED" to latest
        // READY 判据取前六步（⑦ 联合发布位——发布动作本身不在 readiness 内）
        val ready =
            readService
                .getDetail(formKey)
                .readiness
                .take(6)
                .all { it.ready }
        return if (ready) "READY" to null else "DRAFT" to null
    }

    private companion object {
        /** 全量读上限（设计态资产包络；超限随批重评仓级筛选） */
        const val LIST_FETCH_SIZE = 1000
    }
}
