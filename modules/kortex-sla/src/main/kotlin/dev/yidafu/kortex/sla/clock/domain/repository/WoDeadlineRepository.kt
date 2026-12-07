package dev.yidafu.kortex.sla.clock.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.sla.clock.domain.table.DeadlineDocStatus
import dev.yidafu.kortex.sla.clock.domain.table.DeadlineStatus
import dev.yidafu.kortex.sla.clock.domain.table.WoDeadlineRow
import dev.yidafu.kortex.sla.clock.domain.table.WoDeadlineTable
import dev.yidafu.kortex.sla.policy.core.SlaConclusions
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ExpressionWithColumnType
import org.jetbrains.exposed.v1.core.IColumnType
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.stringLiteral
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * 单据时钟投影仓（§2.5.4——落标 CAS 族 + 扫描谓词族 + deadline 副本同步）：
 * 幂等主闸 = 状态谓词 CAS（markUrged 列间原子占用 / markOverdue / markTtrEscalated，
 * 条件 UPDATE 0 行即已处理——DB 级原子，多实例天然安全）；结论写 = SQL CASE 单语句
 * （并发扫描与止表竞态下原子判定——writeConclusionAuto 对齐 DeadlineRepository.kt:177-189）。
 * version_no 列在场不走 CAS（§2.3.1）。仓不发起事务。
 */
@Repository
class WoDeadlineRepository {
    /** 建行 / INVALID 复活（清四标记 + status=ACTIVE）/ ACTIVE 同键 = 副本同步（单行生命周期，M-5 + R4 同步点） */
    fun upsertRevive(
        businessKey: String,
        deadlineAt: OffsetDateTime?,
        slaKey: String?,
        docStatus: DeadlineDocStatus,
        actor: String,
    ): WoDeadlineRow {
        val existing = findByBusinessKey(businessKey)
        when {
            existing == null -> {
                WoDeadlineTable.insert {
                    it[WoDeadlineTable.businessKey] = businessKey
                    it[WoDeadlineTable.deadlineAt] = deadlineAt
                    it[WoDeadlineTable.docStatus] = docStatus.name
                    it[WoDeadlineTable.slaKey] = slaKey
                    it.stampCreated(WoDeadlineTable, actor)
                }
            }

            existing.status == DeadlineStatus.INVALID -> {
                WoDeadlineTable.update({ WoDeadlineTable.businessKey eq businessKey }) {
                    it[WoDeadlineTable.deadlineAt] = deadlineAt
                    it[WoDeadlineTable.docStatus] = docStatus.name
                    it[WoDeadlineTable.slaKey] = slaKey
                    it[WoDeadlineTable.suspended] = 0
                    it[WoDeadlineTable.urgeDeadlineAt] = null
                    it[WoDeadlineTable.urgedAt] = null
                    it[WoDeadlineTable.overdueAt] = null
                    it[WoDeadlineTable.conclusion] = null
                    it[WoDeadlineTable.escalatedAt] = null
                    it[WoDeadlineTable.nextDueAt] = null
                    it[WoDeadlineTable.expectedResponseAt] = null
                    it[WoDeadlineTable.responseBreachedAt] = null
                    it[WoDeadlineTable.status] = DeadlineStatus.ACTIVE.name
                    it.stampUpdated(WoDeadlineTable, actor)
                }
            }

            else -> {
                // ACTIVE 同键（重新发起沿用编号等）= deadline 副本/绑定/状态投影同步，不重置标记（单行生命周期）
                WoDeadlineTable.update({ WoDeadlineTable.businessKey eq businessKey }) {
                    it[WoDeadlineTable.deadlineAt] = deadlineAt
                    it[WoDeadlineTable.docStatus] = docStatus.name
                    it[WoDeadlineTable.slaKey] = slaKey
                    it.stampUpdated(WoDeadlineTable, actor)
                }
            }
        }
        return requireByBusinessKey(businessKey)
    }

    fun findByBusinessKey(businessKey: String): WoDeadlineRow? =
        WoDeadlineTable
            .selectAll()
            .where { WoDeadlineTable.businessKey eq businessKey }
            .limit(1)
            .singleOrNull()
            ?.let(WoDeadlineRow.Companion::of)

    fun requireByBusinessKey(businessKey: String): WoDeadlineRow =
        findByBusinessKey(businessKey) ?: error("kx_wo_deadline 行不存在：$businessKey")

    /** 批量按 businessKey 集取行（SlaProjectionPort 页内批装 ≤50 同形；查无 = 不入结果） */
    fun findByBusinessKeys(businessKeys: Collection<String>): List<WoDeadlineRow> {
        if (businessKeys.isEmpty()) return emptyList()
        return WoDeadlineTable
            .selectAll()
            .where { WoDeadlineTable.businessKey inList businessKeys }
            .map(WoDeadlineRow.Companion::of)
    }

    /** ① 段落标：urge_deadline_at 列间赋值原子占用（同截止值只催一次；0 行 = 已处理/出窗） */
    fun markUrged(
        businessKey: String,
        now: OffsetDateTime,
    ): Int =
        WoDeadlineTable.update({
            val unfinished = WoDeadlineTable.urgeDeadlineAt.isNull() or (WoDeadlineTable.urgeDeadlineAt neq WoDeadlineTable.deadlineAt)
            (WoDeadlineTable.businessKey eq businessKey) and
                (WoDeadlineTable.status eq DeadlineStatus.ACTIVE.name) and
                WoDeadlineTable.deadlineAt.isNotNull() and
                unfinished
        }) {
            it[WoDeadlineTable.urgeDeadlineAt] = WoDeadlineTable.deadlineAt
            it[WoDeadlineTable.urgedAt] = now
            it.stampUpdated(WoDeadlineTable, ScannerActor.SYSTEM)
        }

    /** ② 段落标：overdue_at 一次 CAS（deadline_at < now 双谓词守卫——扫描候选与落标同构） */
    fun markOverdue(
        businessKey: String,
        now: OffsetDateTime,
    ): Int =
        WoDeadlineTable.update({
            (WoDeadlineTable.businessKey eq businessKey) and
                (WoDeadlineTable.status eq DeadlineStatus.ACTIVE.name) and
                WoDeadlineTable.overdueAt.isNull() and
                WoDeadlineTable.deadlineAt.isNotNull() and
                (WoDeadlineTable.deadlineAt less now)
        }) {
            it[WoDeadlineTable.overdueAt] = now
            it.stampUpdated(WoDeadlineTable, ScannerActor.SYSTEM)
        }

    /** ③ 段落标：escalated_at 一次 CAS（TTR 越限「已升级」标记——BREACHED 投影 + 升级链 TTR_BREACH 档触发输入） */
    fun markTtrEscalated(
        businessKey: String,
        now: OffsetDateTime,
    ): Int =
        WoDeadlineTable.update({
            (WoDeadlineTable.businessKey eq businessKey) and
                (WoDeadlineTable.status eq DeadlineStatus.ACTIVE.name) and
                WoDeadlineTable.escalatedAt.isNull()
        }) {
            it[WoDeadlineTable.escalatedAt] = now
            it.stampUpdated(WoDeadlineTable, ScannerActor.SYSTEM)
        }

    /** 延期批准副本同步（deadline_at 第二写入口；urge_deadline_at ≠ 新值 → 防重自然重臂，无显式清列） */
    fun updateDeadline(
        businessKey: String,
        newDeadlineAt: OffsetDateTime,
        actor: String,
    ): Int =
        WoDeadlineTable.update({ WoDeadlineTable.businessKey eq businessKey }) {
            it[WoDeadlineTable.deadlineAt] = newDeadlineAt
            it.stampUpdated(WoDeadlineTable, actor)
        }

    /** DURATION 预滤上界落值/重算（advanceWorking 反解；ABSOLUTE/无 SLA 恒 NULL） */
    fun setNextDueAt(
        businessKey: String,
        nextDueAt: OffsetDateTime?,
    ): Int =
        WoDeadlineTable.update({ WoDeadlineTable.businessKey eq businessKey }) {
            it[WoDeadlineTable.nextDueAt] = nextDueAt
        }

    /** doc_status 投影同步（审批通过/接单钩点——在途/终态判定投影，中间态以主表为权威） */
    fun updateDocStatus(
        businessKey: String,
        docStatus: DeadlineDocStatus,
    ): Int =
        WoDeadlineTable.update({
            (WoDeadlineTable.businessKey eq businessKey) and (WoDeadlineTable.status eq DeadlineStatus.ACTIVE.name)
        }) {
            it[WoDeadlineTable.docStatus] = docStatus.name
        }

    /** 首响钟武装落标（R11-e——expected_response_at 写值即武装位；行缺席 / 非 ACTIVE = 0 行 no-op） */
    fun armResponse(
        businessKey: String,
        expectedResponseAt: OffsetDateTime,
    ): Int =
        WoDeadlineTable.update({
            (WoDeadlineTable.businessKey eq businessKey) and (WoDeadlineTable.status eq DeadlineStatus.ACTIVE.name)
        }) {
            it[WoDeadlineTable.expectedResponseAt] = expectedResponseAt
            it.stampUpdated(WoDeadlineTable, ScannerActor.SYSTEM)
        }

    /** 首响钟解除（expected_response_at 清位——投影读取随之 null；行缺席 = 0 行 no-op） */
    fun disarmResponse(businessKey: String): Int =
        WoDeadlineTable.update({ WoDeadlineTable.businessKey eq businessKey }) {
            it[WoDeadlineTable.expectedResponseAt] = null
            it.stampUpdated(WoDeadlineTable, ScannerActor.SYSTEM)
        }

    /** 终态止表：结论 CASE 单语句 + status → INVALID（onClosed 与 ② 段扫描兜底双保险；0 行 = 终态幂等吸收重放） */
    fun writeConclusionAndInvalidate(
        businessKey: String,
        now: OffsetDateTime,
        actor: String,
    ): Int {
        val conclusionExpr =
            CaseWhenElseExpression(
                WoDeadlineTable.conclusion.columnType,
                branches =
                    listOf(
                        // TTR 越限标记 / 超期落标优先于「无绝对截止」：DURATION 口径只落 escalated_at、
                        // deadline_at 恒 NULL——原顺序会把已越限单判成 NONE（SLA 域 §2.5.7 口径逆反）。
                        stringLiteral(SlaConclusions.OVERDUE) to
                            (
                                WoDeadlineTable.escalatedAt.isNotNull() or
                                    WoDeadlineTable.overdueAt.isNotNull()
                            ),
                        stringLiteral(SlaConclusions.NONE) to WoDeadlineTable.deadlineAt.isNull(),
                        stringLiteral(SlaConclusions.OVERDUE) to (WoDeadlineTable.deadlineAt less now),
                    ),
                default = stringLiteral(SlaConclusions.ON_TIME),
            )
        return WoDeadlineTable.update({
            (WoDeadlineTable.businessKey eq businessKey) and (WoDeadlineTable.status eq DeadlineStatus.ACTIVE.name)
        }) {
            it[WoDeadlineTable.conclusion] = conclusionExpr
            it[WoDeadlineTable.status] = DeadlineStatus.INVALID.name
            it.stampUpdated(WoDeadlineTable, actor)
        }
    }

    /** 取消终态：conclusion 恒 NONE（不进统计分母——取消单据不参与按时率口径）+ status → INVALID */
    fun cancelAndInvalidate(
        businessKey: String,
        actor: String,
    ): Int =
        WoDeadlineTable.update({
            (WoDeadlineTable.businessKey eq businessKey) and (WoDeadlineTable.status eq DeadlineStatus.ACTIVE.name)
        }) {
            it[WoDeadlineTable.conclusion] = SlaConclusions.NONE
            it[WoDeadlineTable.status] = DeadlineStatus.INVALID.name
            it.stampUpdated(WoDeadlineTable, actor)
        }

    // ============ 扫描谓词族（§2.5.1——id 游标分页，每轮复位；候选集有界由落标即出窗保证） ============

    /** ① 催办候选：截止值 ∈ [now, now+lead] + 截止值防重不等式 */
    fun scanDueUrges(
        now: OffsetDateTime,
        until: OffsetDateTime,
        afterId: Long,
        batch: Int,
    ): List<WoDeadlineRow> =
        scanPage(afterId, batch) {
            val unfinished = WoDeadlineTable.urgeDeadlineAt.isNull() or (WoDeadlineTable.urgeDeadlineAt neq WoDeadlineTable.deadlineAt)
            scanBase() and
                WoDeadlineTable.deadlineAt.isNotNull() and
                (WoDeadlineTable.deadlineAt greaterEq now) and
                (WoDeadlineTable.deadlineAt less until) and
                unfinished
        }

    /** ② 超期候选：deadline_at < now ∧ overdue_at IS NULL */
    fun scanDueOverdues(
        now: OffsetDateTime,
        afterId: Long,
        batch: Int,
    ): List<WoDeadlineRow> =
        scanPage(afterId, batch) {
            scanBase() and
                WoDeadlineTable.deadlineAt.isNotNull() and
                (WoDeadlineTable.deadlineAt less now) and
                WoDeadlineTable.overdueAt.isNull()
        }

    /** ③A TTR 越限候选（绝对时点分支：SQL 预滤 deadline_at < now；页内按口径 ABSOLUTE 判定） */
    fun scanTtrBreachCandidatesAfter(
        now: OffsetDateTime,
        afterId: Long,
        batch: Int,
    ): List<WoDeadlineRow> =
        scanPage(afterId, batch) {
            scanBase() and
                WoDeadlineTable.slaKey.isNotNull() and
                WoDeadlineTable.escalatedAt.isNull() and
                WoDeadlineTable.deadlineAt.isNotNull() and
                (WoDeadlineTable.deadlineAt less now)
        }

    /** ③B TTR 越限候选（DURATION 分支：next_due_at 反解预滤——候选压回本分钟可能越限行） */
    fun scanTtrDurationCandidatesAfter(
        now: OffsetDateTime,
        afterId: Long,
        batch: Int,
    ): List<WoDeadlineRow> =
        scanPage(afterId, batch) {
            scanBase() and
                WoDeadlineTable.slaKey.isNotNull() and
                WoDeadlineTable.escalatedAt.isNull() and
                WoDeadlineTable.nextDueAt.isNotNull() and
                // 恰达阈值当轮入候选（谓词 next_due_at <= now——§2.5.1 段③；页内权威判定兜边界）
                (WoDeadlineTable.nextDueAt lessEq now)
        }

    /** ⑤ 首响越限候选（R11——armed 位在场 ∧ 已越限 ∧ 未落标；未 arm 行天然出窗，索引复用 idx_wo_deadline_scan） */
    fun scanResponseBreachesAfter(
        now: OffsetDateTime,
        afterId: Long,
        batch: Int,
    ): List<WoDeadlineRow> =
        scanPage(afterId, batch) {
            scanBase() and
                WoDeadlineTable.expectedResponseAt.isNotNull() and
                (WoDeadlineTable.expectedResponseAt lessEq now) and
                WoDeadlineTable.responseBreachedAt.isNull()
        }

    /** ⑤ 段落标：response_breached_at 一次 CAS（armed 位 + 越限双谓词守卫；0 行 = 已处理/已解除） */
    fun markResponseBreached(
        businessKey: String,
        now: OffsetDateTime,
    ): Int =
        WoDeadlineTable.update({
            (WoDeadlineTable.businessKey eq businessKey) and
                (WoDeadlineTable.status eq DeadlineStatus.ACTIVE.name) and
                WoDeadlineTable.expectedResponseAt.isNotNull() and
                (WoDeadlineTable.expectedResponseAt lessEq now) and
                WoDeadlineTable.responseBreachedAt.isNull()
        }) {
            it[WoDeadlineTable.responseBreachedAt] = now
            it.stampUpdated(WoDeadlineTable, ScannerActor.SYSTEM)
        }

    /** 升级链 DOC 轮候选（§2.5.1——ACTIVE ∧ 在途 ∧ suspended=0 游标推进；SlaRepositories.kt:414-428 对齐） */
    fun scanEscalationDocsAfter(
        afterId: Long,
        batch: Int,
    ): List<WoDeadlineRow> = scanPage(afterId, batch) { scanBase() }

    /** 扫描基座谓词：ACTIVE ∧ 在途 ∧ 未挂起（idx_wo_deadline_scan 前缀承载） */
    private fun scanBase(): org.jetbrains.exposed.v1.core.Expression<Boolean> =
        (WoDeadlineTable.status eq DeadlineStatus.ACTIVE.name) and
            (WoDeadlineTable.docStatus notInList terminalStatuses()) and
            (WoDeadlineTable.suspended eq 0)

    private fun terminalStatuses(): List<String> = listOf(DeadlineDocStatus.CLOSED.name, DeadlineDocStatus.CANCELLED.name)

    private fun scanPage(
        afterId: Long,
        batch: Int,
        predicate: () -> org.jetbrains.exposed.v1.core.Expression<Boolean>,
    ): List<WoDeadlineRow> =
        WoDeadlineTable
            .selectAll()
            .where { predicate() and (WoDeadlineTable.id greater afterId) }
            .orderBy(WoDeadlineTable.id)
            .limit(batch)
            .map(WoDeadlineRow.Companion::of)

    /** 调度线程审计署名（R5 机器主体 sys:*；扫描落标无人工 actor） */
    object ScannerActor {
        const val SYSTEM = "sys:sla-scanner"
    }

    // ============ 投影过滤键集族（SlaProjectionPort——标记位口径与 projectionsOf 同源；ACTIVE ∧ 在途） ============

    /** BREACHED 键集 = escalated_at 在场（TTR 越限「已升级」标记——基数有界不产生无界 IN） */
    fun businessKeysBreached(): Set<String> = filterKeys { projectionBase() and WoDeadlineTable.escalatedAt.isNotNull() }

    /** OVERDUE 键集 = overdue_at 在场（超期标记位——与 projectionsOf mark 同源，扫描落标后可见） */
    fun businessKeysOverdue(): Set<String> = filterKeys { projectionBase() and WoDeadlineTable.overdueAt.isNotNull() }

    /** UPCOMING 键集 = deadline_at ∈ [now, until) 未越限未超期（UPCOMING 24h 窗口谓词单源——SLA域 §2.5.4） */
    fun businessKeysUpcoming(
        now: OffsetDateTime,
        until: OffsetDateTime,
    ): Set<String> =
        filterKeys {
            projectionBase() and
                WoDeadlineTable.deadlineAt.isNotNull() and
                (WoDeadlineTable.deadlineAt greaterEq now) and
                (WoDeadlineTable.deadlineAt less until) and
                WoDeadlineTable.escalatedAt.isNull() and
                WoDeadlineTable.overdueAt.isNull()
        }

    /** 投影过滤基座：ACTIVE ∧ 非终态 doc_status（无 suspended 过滤——标记位对挂起单据保持可见） */
    private fun projectionBase(): org.jetbrains.exposed.v1.core.Op<Boolean> =
        (WoDeadlineTable.status eq DeadlineStatus.ACTIVE.name) and
            (WoDeadlineTable.docStatus notInList terminalStatuses())

    private fun filterKeys(predicate: () -> org.jetbrains.exposed.v1.core.Op<Boolean>): Set<String> =
        WoDeadlineTable
            .select(WoDeadlineTable.businessKey)
            .where { predicate() }
            .map { it[WoDeadlineTable.businessKey] }
            .toSet()
}

/**
 * CASE WHEN … THEN … ELSE … END 自定义表达式（Exposed case API 形态差异隔离——NonNegInc 同款
 * ExpressionWithColumnType 直写 SQL 形；条件序即判定序，SQL 级原子消除读后写竞态）。
 */
private class CaseWhenElseExpression(
    columnType: IColumnType<*>,
    private val branches: List<Pair<ExpressionWithColumnType<String>, org.jetbrains.exposed.v1.core.Expression<Boolean>>>,
    private val default: ExpressionWithColumnType<String>,
) : ExpressionWithColumnType<String>() {
    @Suppress("UNCHECKED_CAST")
    override val columnType: IColumnType<String> = columnType as IColumnType<String>

    override fun toQueryBuilder(queryBuilder: QueryBuilder) {
        queryBuilder.append("CASE")
        for ((value, condition) in branches) {
            queryBuilder.append(" WHEN ")
            queryBuilder.append(condition)
            queryBuilder.append(" THEN ")
            queryBuilder.append(value)
        }
        queryBuilder.append(" ELSE ")
        queryBuilder.append(default)
        queryBuilder.append(" END")
    }
}
