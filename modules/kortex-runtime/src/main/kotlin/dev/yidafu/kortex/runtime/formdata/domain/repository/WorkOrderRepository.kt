package dev.yidafu.kortex.runtime.formdata.domain.repository

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * 工单主表仓（架构规则 5；仓不发起新事务——@Transactional 在 core 服务层）：状态迁移一律
 * status+version_no 双条件 CAS 单写者（§4.11.4 不变式 1；0 行 = 冲突交 core 分类 40901/40902）。
 */

/** 持有人写（DISPATCH/TRANSFER：handler/pool 当前快照 + assigned_at 覆盖——§4.11.3） */
data class HolderUpdate(
    val handlerActor: String?,
    val handlerName: String?,
    val poolKey: String?,
    val poolName: String?,
)

/** 终态写（CLOSE/CANCEL/REJECT/WITHDRAW：completed_at + close_reason——不变式 3） */
data class TerminalUpdate(
    val closeReason: String?,
)

@Component
class WorkOrderRepository {
    @Suppress("LongParameterList") // 建单骨架 = §4.9.1 定值链全列平铺（title/dept/坐标/溯源随快照与入参解析）
    fun insert(
        businessKey: String,
        formKey: String,
        formVersion: Int,
        woTypeCode: String,
        woTypeSubCode: String? = null,
        deptCode: String,
        deptName: String,
        title: String?,
        description: String?,
        priority: String,
        startedBy: String,
        startedByName: String?,
        sourceChannel: String,
        sourceSystem: String?,
        deadlineAt: OffsetDateTime?,
        longitude: java.math.BigDecimal?,
        latitude: java.math.BigDecimal?,
        status: String,
        actor: String,
        now: OffsetDateTime,
        coordSystem: String = "GCJ02",
        handlerActor: String? = null,
        handlerName: String? = null,
        poolKey: String? = null,
        poolName: String? = null,
        assignedAt: OffsetDateTime? = null,
        processingStartedAt: OffsetDateTime? = null,
        completedAt: OffsetDateTime? = null,
        closeReason: String? = null,
        dispatchReleaseId: String? = null,
    ): Long =
        WorkOrderTable
            .insert {
                it[WorkOrderTable.businessKey] = businessKey
                it[WorkOrderTable.formKey] = formKey
                it[WorkOrderTable.formVersion] = formVersion
                it[WorkOrderTable.dispatchReleaseId] = dispatchReleaseId
                it[WorkOrderTable.woTypeCode] = woTypeCode
                it[WorkOrderTable.woTypeSubCode] = woTypeSubCode
                it[WorkOrderTable.deptCode] = deptCode
                it[WorkOrderTable.deptName] = deptName
                it[WorkOrderTable.title] = title
                it[WorkOrderTable.description] = description
                it[WorkOrderTable.priority] = priority
                it[WorkOrderTable.startedBy] = startedBy
                it[WorkOrderTable.startedByName] = startedByName
                it[WorkOrderTable.startedAt] = now
                it[WorkOrderTable.sourceChannel] = sourceChannel
                it[WorkOrderTable.sourceSystem] = sourceSystem
                it[WorkOrderTable.deadlineAt] = deadlineAt
                it[WorkOrderTable.longitude] = longitude
                it[WorkOrderTable.latitude] = latitude
                it[WorkOrderTable.coordSystem] = coordSystem
                it[WorkOrderTable.handlerActor] = handlerActor
                it[WorkOrderTable.handlerName] = handlerName
                it[WorkOrderTable.poolKey] = poolKey
                it[WorkOrderTable.poolName] = poolName
                it[WorkOrderTable.assignedAt] = assignedAt
                it[WorkOrderTable.processingStartedAt] = processingStartedAt
                it[WorkOrderTable.completedAt] = completedAt
                it[WorkOrderTable.closeReason] = closeReason
                it[WorkOrderTable.status] = status
                it.stampCreated(WorkOrderTable, actor, now)
            }.let { checkNotNull(it)[WorkOrderTable.id].value }

    fun findByBusinessKey(businessKey: String): WorkOrderRow? =
        WorkOrderTable
            .selectAll()
            .where { WorkOrderTable.businessKey eq businessKey }
            .singleOrNull()
            ?.let(WorkOrderRow::of)

    /** 批量主表读（WB1 摘要富化 IN ①——D40 单表读承接；查无 = 不入列表） */
    fun findByBusinessKeys(businessKeys: Collection<String>): List<WorkOrderRow> =
        if (businessKeys.isEmpty()) {
            emptyList()
        } else {
            WorkOrderTable
                .selectAll()
                .where { WorkOrderTable.businessKey inList businessKeys.toList() }
                .map(WorkOrderRow::of)
        }

    fun requireByBusinessKey(businessKey: String): WorkOrderRow =
        findByBusinessKey(businessKey) ?: throw KortexException(ErrorCodes.WO_NOT_FOUND, "单据不存在：$businessKey")

    /** Serializes gate checks and competing changes on the owning order. */
    fun requireForGateUpdate(businessKey: String): WorkOrderRow =
        WorkOrderTable
            .selectAll()
            .where { WorkOrderTable.businessKey eq businessKey }
            .forUpdate()
            .singleOrNull()
            ?.let(WorkOrderRow::of)
            ?: throw KortexException(ErrorCodes.WO_NOT_FOUND, "单据不存在：$businessKey")

    /**
     * CAS 状态迁移单写者：WHERE business_key AND status AND version_no；status/version_no 强制
     * 覆写（目标态 / expected+1——防调用方漂移），动作族列写由可选段组装；0 行 → null。
     */
    @Suppress("LongParameterList") // 迁移副作用三段 = §4.11.4 迁移表同事务副作用列的并集面
    fun casTransition(
        businessKey: String,
        expectedStatus: String,
        expectedVersionNo: Long,
        toStatus: String,
        actor: String,
        now: OffsetDateTime,
        holder: HolderUpdate? = null,
        terminal: TerminalUpdate? = null,
        processingStart: Boolean = false,
        clearHandler: Boolean = false,
    ): WorkOrderRow? {
        val updated =
            WorkOrderTable.update({
                (WorkOrderTable.businessKey eq businessKey) and
                    (WorkOrderTable.status eq expectedStatus) and
                    (WorkOrderTable.versionNo eq expectedVersionNo)
            }) {
                it[status] = toStatus
                it[versionNo] = expectedVersionNo + 1
                if (holder != null) {
                    it[handlerActor] = holder.handlerActor
                    it[handlerName] = holder.handlerName
                    it[poolKey] = holder.poolKey
                    it[poolName] = holder.poolName
                    it[assignedAt] = now
                }
                if (terminal != null) {
                    it[completedAt] = now
                    it[closeReason] = terminal.closeReason
                }
                if (processingStart) {
                    it[processingStartedAt] = now
                }
                if (clearHandler) {
                    // RETURN_TO_POOL：清 handler 留 pool（§4.11.4 迁移 #8）
                    it[handlerActor] = null
                    it[handlerName] = null
                }
                it.stampUpdated(WorkOrderTable, actor, now)
            } > 0
        return if (!updated) null else requireByBusinessKey(businessKey)
    }

    /** 延期批准第二写入口（deadline_at 唯一权威双入口之二——携 CAS；§4.9.2） */
    fun casUpdateDeadline(
        businessKey: String,
        expectedVersionNo: Long,
        newDeadlineAt: OffsetDateTime,
        actor: String,
        now: OffsetDateTime,
    ): WorkOrderRow? {
        val updated =
            WorkOrderTable.update({
                (WorkOrderTable.businessKey eq businessKey) and (WorkOrderTable.versionNo eq expectedVersionNo)
            }) {
                it[deadlineAt] = newDeadlineAt
                it[versionNo] = expectedVersionNo + 1
                it.stampUpdated(WorkOrderTable, actor, now)
            } > 0
        return if (!updated) null else requireByBusinessKey(businessKey)
    }

    /** docVersion 递增（提交管线 update 时点——§4.12.1；携 CAS；绝对值写——读后写在 CAS 保护下） */
    fun bumpDocVersion(
        businessKey: String,
        expectedVersionNo: Long,
        expectedDocVersion: Int,
        actor: String,
        now: OffsetDateTime,
    ): WorkOrderRow? {
        val updated =
            WorkOrderTable.update({
                (WorkOrderTable.businessKey eq businessKey) and (WorkOrderTable.versionNo eq expectedVersionNo)
            }) {
                it[docVersion] = expectedDocVersion + 1
                it[versionNo] = expectedVersionNo + 1
                it.stampUpdated(WorkOrderTable, actor, now)
            } > 0
        return if (!updated) null else requireByBusinessKey(businessKey)
    }

    /** 优先级调整（非迁移动作 PRIORITY_CHANGE——写主表 + 审计，§4.11.4 非迁移动作） */
    fun updatePriority(
        businessKey: String,
        priority: String,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        WorkOrderTable.update({ WorkOrderTable.businessKey eq businessKey }) {
            it[WorkOrderTable.priority] = priority
            it.stampUpdated(WorkOrderTable, actor, now)
        } > 0

    /** 可见域列表（scope 谓词由 VisibilityService 组装下推——禁后过滤；分页 page ≥1 / size 钳制在 core） */
    fun pageByPredicate(
        predicate: Op<Boolean>,
        page: Int,
        size: Int,
    ): Pair<List<WorkOrderRow>, Long> = pageByPredicate(predicate, listOf(WorkOrderTable.startedAt to SortOrder.DESC), page, size)

    /** 排序面显式入参版（WB1——sort 枚举恒追加 id tiebreaker 由 core 传入；分页稳定性纪律） */
    @Suppress("SpreadOperator") // 排序列个位数量级（DEFAULT/DEADLINE 两值 + tiebreaker）一次性构建
    fun pageByPredicate(
        predicate: Op<Boolean>,
        order: List<Pair<Column<*>, SortOrder>>,
        page: Int,
        size: Int,
    ): Pair<List<WorkOrderRow>, Long> {
        val total = WorkOrderTable.selectAll().where { predicate }.count()
        val items =
            WorkOrderTable
                .selectAll()
                .where { predicate }
                .orderBy(*order.toTypedArray())
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(WorkOrderRow::of)
        return items to total
    }

    /** 负载摘要聚合行集（实时读主表不落日聚合——§4.11.8；聚合在 core 算） */
    fun loadSummaryRows(
        groupColumn: Column<String?>,
        deptCode: String?,
    ): List<Pair<String?, WorkOrderRow>> {
        val open = listOf("PENDING_APPROVAL", "PENDING_DISPATCH", "PENDING_ACCEPT", "PROCESSING")
        val base: Op<Boolean> = WorkOrderTable.status inList open
        val predicate = if (deptCode == null) base else base and (WorkOrderTable.deptCode eq deptCode)
        return WorkOrderTable
            .selectAll()
            .where { predicate }
            .map { it[groupColumn] to WorkOrderRow.of(it) }
    }
}

/** CAS 0 行 → 40902 收口（A2 requireCas 同款——单线程不可达臂上提直测） */
internal fun requireCas(
    updated: WorkOrderRow?,
    action: String,
): WorkOrderRow =
    updated
        ?: throw dev.yidafu.kortex.common.api.KortexException(
            dev.yidafu.kortex.common.api.ErrorCodes.VERSION_CONFLICT,
            "并发冲突（$action：版本已变，请重试）",
        )
