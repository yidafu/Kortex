package dev.yidafu.kortex.runtime.formdata.core.query

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.runtime.api.SlaProjectionPort
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import dev.yidafu.kortex.workforce.api.OrgQueryApi
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.SortOrder
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 列表查询编排（工单工作台读面核心设计 §2-9 列表管线；单 readOnly 事务）：全参数族主表谓词下推
 * （§2-3-1 逐参语义 + §2-11-① 装配序）+ deadlineFilter 三档（BREACHED 走 SlaProjectionPort 投影交集，
 * 缺位降级空集 + slaDegraded）+ 行富化 deadlineMark（两 IN + 端口一次，§2-3-4）。
 * deptCode 子树展开走 workforce OrgQueryApi.listSubtree（kortex-api 契约接口——域间零编译依赖），
 * 端口缺位 = 恒空集不退化全表（fail-closed 同「子树为空」语义）。
 */

@Service
class DocumentListService(
    private val orderRepo: WorkOrderRepository,
    private val visibility: WorkOrderVisibilityService,
    private val enricher: DeadlineMarkEnricher,
    @Autowired(required = false) private val orgQueryApi: OrgQueryApi? = null,
    @Autowired(required = false) private val slaPort: SlaProjectionPort? = null,
) {
    companion object {
        val SCOPES = listOf("MINE", "POOL", "DEPT", "HANDLED")
        val SORTS = listOf("DEFAULT", "DEADLINE")
        val DEADLINE_FILTERS = listOf("UPCOMING", "BREACHED", "OVERDUE")
        const val MAX_DEPT_FILTER = 2000
    }

    /** 列表分页（rows + 富化 + total；词表校验/分页钳制 core 层兜底——web 层 spec 校验先行） */
    @Transactional(readOnly = true)
    fun list(q: DocumentListQuery): ListPage {
        requireWord(q.scope, SCOPES, "scope")
        requireWord(q.sort, SORTS, "sort")
        requireWord(q.deadlineFilter, DEADLINE_FILTERS, "deadlineFilter")
        val page = q.page.coerceAtLeast(1)
        val size = q.size.coerceIn(1, 200)
        val scopeOp = visibility.resolveScope(q.scope, q.actor)
        // BREACHED：投影键集先行（§2-11-③——空集短路返回空页不触主表；缺位/异常 = null 降级恒空谓词）
        val breached = resolveBreachedKeys(q)
        if (breached.shortCircuit) {
            return ListPage(emptyList(), DeadlineMarkEnricher.Marks(emptyMap(), emptySet(), breached.degraded), 0)
        }
        val deptExpansion = expandDept(q.deptCode)
        val predicate = ListPredicates.of(q, scopeOp, deptExpansion, breached.keys)
        val (rows, total) = orderRepo.pageByPredicate(predicate, orderOf(q.sort), page, size)
        return ListPage(rows, enricher.enrich(rows, q.now), total)
    }

    private fun resolveBreachedKeys(q: DocumentListQuery): BreachedResolution {
        val port = slaPort
        if (q.deadlineFilter != "BREACHED") return BreachedResolution(null, false, false)
        if (port == null) return BreachedResolution(null, true, true)
        val keys =
            runCatching { port.businessKeysByFilter("BREACHED") }.fold(
                onSuccess = { it },
                onFailure = { null },
            )
        val degraded = keys == null
        return BreachedResolution(keys, degraded, !degraded && keys.isEmpty())
    }

    /** deptCode 子树展开（OrgQueryApi.listSubtree；>2000 = 42201 拒不静默截断——列表与行面同一闸值） */
    internal fun expandDept(deptCode: String?): List<String> {
        if (deptCode == null) return emptyList()
        val port = orgQueryApi ?: return emptyList()
        val subtree = runCatching { port.listSubtree(deptCode) }.getOrNull() ?: return emptyList()
        val codes = subtree.map { it.orgKey }.distinct()
        if (codes.size > MAX_DEPT_FILTER) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "部门子树展开集超限：${codes.size} > $MAX_DEPT_FILTER",
                listOf(FieldIssue("deptCode", "子树展开超限")),
            )
        }
        return codes
    }

    /** sort 枚举 → 主表序（DEFAULT = started_at DESC / DEADLINE = deadline_at ASC NULLS LAST——沉底口径
     *  §2-3-1；恒追加 id tiebreaker 分页稳定——§2-6-2 缺省序同族纪律） */
    private fun orderOf(sort: String?): List<Pair<Column<*>, SortOrder>> {
        val t = dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable
        return if (sort == "DEADLINE") {
            listOf(t.deadlineAt to SortOrder.ASC_NULLS_LAST, t.id to SortOrder.DESC)
        } else {
            listOf(t.startedAt to SortOrder.DESC, t.id to SortOrder.DESC)
        }
    }

    private fun requireWord(
        value: String?,
        words: List<String>,
        field: String,
    ) {
        if (value != null && value !in words) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "未知 $field：$value（${words.joinToString("|")}）",
                listOf(FieldIssue(field, "枚举非法")),
            )
        }
    }

    /** BREACHED 解析产物（keys = null → 恒空谓词降级；shortCircuit = 空集短路空页） */
    private data class BreachedResolution(
        val keys: Set<String>?,
        val degraded: Boolean,
        val shortCircuit: Boolean,
    )

    /** 列表页结果（rows 原样交 web 层投影；marks 富化按 businessKey） */
    data class ListPage(
        val rows: List<WorkOrderRow>,
        val marks: DeadlineMarkEnricher.Marks,
        val total: Long,
    )
}
