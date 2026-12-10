package dev.yidafu.kortex.flow.core.task

import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/*
 * 任务清单读面（待办 / 已办的唯一查询入口——与 FlowTaskService 写面同前缀成对，读写分离）：
 * 谓词过滤、排序、分页与入参钳制都在这里，协议层只剩「搬参数 + 词表映射」。
 *
 * 为什么读面要有自己的门面而不是让控制器直查：待办的 defKey 过滤需要**逐实例装载**（IR 钉版在实例上，
 * 任务表没有这一列），装载与任务读取必须落在同一个事务里，否则并发写会让过滤基准读到半新半旧的实例——
 * 事务边界是读面语义的一部分，放进 web 层就没人对它的原子性负责。
 *
 * 刻意没做的事（另立挂账，不在本层顺手改）：defKeys 过滤的逐实例装载 = N+1，分页 = 全量装载后内存
 * drop/take。改成仓侧谓词与 LIMIT 是可观测行为变更（分页边界、排序稳定性），须由 IT 先钉住现状。
 */

/** 清单页大小上限（全局钳制口径；越界一律夹到边界而不是放行成无界读） */
internal const val MAX_PAGE_SIZE = 200

/** 无时间戳历史行的停留起点回落位（读面宽容口径：宁可显示 1970，不把无戳行整行吞掉） */
private val EPOCH: OffsetDateTime = OffsetDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC)

/** 停留起点单源（created_at 库缺省盖戳；历史行回落 claimAt → completeAt → 纪元零） */
internal fun stayedSinceOf(view: TaskView): OffsetDateTime = view.createdAt ?: view.claimAt ?: view.completeAt ?: EPOCH

/** 清单查询谓词束（排序 / 定义过滤 / 关键字 / 分页——web 只做搬运，钳制在这里发生） */
data class TaskListQuery(
    val sort: String? = null,
    val defKeys: List<String>? = null,
    val keyword: String? = null,
    val page: Int = 1,
    val size: Int = 20,
)

/**
 * 清单一行。
 *
 * `stayedSince` = 停留起点单源（`created_at` 库缺省盖戳；历史行回落 claimAt / completeAt）——
 * 排序键与展示值同源，避免出现「按 A 排序、按 B 显示」的两套口径。
 */
data class TaskListRow(
    val task: TaskView,
    val defKey: String?,
    val stayedSince: OffsetDateTime,
)

/** 清单视图（`page` / `size` = **生效值**，即钳制后的真话；总页数换算属 wire 形状，留协议面） */
data class TaskListView(
    val rows: List<TaskListRow>,
    val page: Int,
    val size: Int,
    val total: Long,
)

/** 任务清单读面（tab 语义 + 谓词过滤 + 排序 + 分页 + 入参钳制） */
class FlowTaskQueryService(
    private val queryRepo: FlowTaskQueryRepository,
    private val store: ExecutionStore,
    private val tx: TransactionExecutor,
) {
    /** 待办（tab：CANDIDATE = 待签收 / CLAIMED = 已签收 / 其余 = 全量） */
    fun todo(
        actor: String,
        tab: String = "ALL",
        query: TaskListQuery = TaskListQuery(),
    ): TaskListView = tx.inTransaction { project(filteredTab(tab, queryRepo.activeTasksOfActor(actor)), query) }

    /** 已办（assignee 维度历史——含转办前后记录，done 语义） */
    fun done(
        actor: String,
        query: TaskListQuery = TaskListQuery(),
    ): TaskListView = tx.inTransaction { project(queryRepo.doneTasksOfActor(actor), query) }

    /**
     * 谓词投影（纯函数，脱离数据库可测）：定义域过滤 → 关键字 → 排序 → 分页。
     *
     * 过滤顺序即语义顺序——先按定义域整行滤掉，再在余集上做关键字与排序，最后才切页；换序会改变
     * `total` 与页边界，不是等价重写。
     */
    internal fun project(
        views: List<TaskView>,
        query: TaskListQuery,
    ): TaskListView {
        val page = query.page.coerceAtLeast(1)
        val size = query.size.coerceIn(1, MAX_PAGE_SIZE)
        val defKeyByBusiness = defKeyScope(views, query.defKeys)
        val keyword = query.keyword
        val filtered =
            views
                .filter { defKeyByBusiness.isEmpty() || defKeyByBusiness[it.businessKey] != null }
                .filter {
                    keyword.isNullOrBlank() ||
                        it.businessKey.contains(keyword, true) ||
                        it.nodeName.orEmpty().contains(keyword, true)
                }.let {
                    when (query.sort) {
                        "LONGEST_STAY" -> it.sortedBy { v -> stayedSinceOf(v) }

                        // DEADLINE（工单截止升序）权威在 runtime 主表——flow 面降级缺省序
                        else -> it
                    }
                }
        return TaskListView(
            rows = filtered.drop((page - 1) * size).take(size).map { TaskListRow(it, defKeyByBusiness[it.businessKey], stayedSinceOf(it)) },
            page = page,
            size = size,
            total = filtered.size.toLong(),
        )
    }

    /**
     * 定义域过滤基准（按业务号去重后逐实例装载 defKey——值域外与**装载不到**的实例都进不了结果图，
     * 装载不到 = 实例行已被清理，此时宁可整行不出现，也不给一行没有定义归属的待办）。
     */
    private fun defKeyScope(
        views: List<TaskView>,
        defKeys: List<String>?,
    ): Map<String, String?> {
        if (defKeys.isNullOrEmpty()) return emptyMap()
        val wanted = defKeys.toSet()
        return views
            .map { it.businessKey }
            .distinct()
            .associateWith { store.loadInstance(it)?.defKey }
            .filterValues { it != null && it in wanted }
    }

    internal fun filteredTab(
        tab: String,
        views: List<TaskView>,
    ): List<TaskView> =
        views.filter {
            when (tab) {
                "CANDIDATE" -> it.state == TaskState.CREATED.name
                "CLAIMED" -> it.state == TaskState.CLAIMED.name
                else -> true
            }
        }
}
