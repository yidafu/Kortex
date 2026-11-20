package dev.yidafu.kortex.sla.clock.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_wo_deadline 单据时钟投影行（§2.3.2——R4 后 deadline_at 权威 = kx_work_order 主表，本列降位
 * 扫描投影副本，写入口两处 = onCreated 建行/复活 + onDeadlineExtended 延期批准，副本同事务同步）。
 * 单行复活制（business_key UQ，重新发起 = INVALID 行复活清四标记）；
 * version_no 列在场但不走版本 CAS——扫描落标全走状态谓词 CAS（§2.3.1）。
 */

object WoDeadlineTable : LongIdTable("kx_wo_deadline"), AuditColumns {
    val businessKey = varchar("business_key", 64)
    val deadlineAt = timestampWithTimeZone("deadline_at").nullable()
    val docStatus = varchar("doc_status", 16).default("PENDING_DISPATCH")
    val suspended = integer("suspended").default(0)
    val urgeDeadlineAt = timestampWithTimeZone("urge_deadline_at").nullable()
    val urgedAt = timestampWithTimeZone("urged_at").nullable()
    val overdueAt = timestampWithTimeZone("overdue_at").nullable()
    val conclusion = varchar("conclusion", 16).nullable()
    val status = varchar("status", 16).default("ACTIVE")
    val slaKey = varchar("sla_key", 64).nullable()
    val escalatedAt = timestampWithTimeZone("escalated_at").nullable()
    val nextDueAt = timestampWithTimeZone("next_due_at").nullable()

    /** 首响钟武装位兼预期响应时刻（R11-e——arm 落值 / disarm 清位 / INVALID 复活清位；V16 增列） */
    val expectedResponseAt = timestampWithTimeZone("expected_response_at").nullable()

    /** 首响越限一次落标（R11-e ⑤ 段 CAS 承载——V25 增列；§7-16 提案形态补全） */
    val responseBreachedAt = timestampWithTimeZone("response_breached_at").nullable()
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_wo_deadline_business", businessKey)
        index(customIndexName = "idx_wo_deadline_scan", isUnique = false, status, docStatus, deadlineAt)
        index(customIndexName = "idx_wo_deadline_doc_overdue", isUnique = false, docStatus, overdueAt)
        index(customIndexName = "idx_wo_deadline_conclusion_update", isUnique = false, conclusion, updateTime)
        index(customIndexName = "idx_wo_deadline_urged_at", isUnique = false, urgedAt)
        index(customIndexName = "idx_wo_deadline_sla_scan", isUnique = false, status, slaKey, escalatedAt, nextDueAt)
    }
}

/** 单据状态投影（R11 六态封闭集，表单域 §4.11.4 值域对齐；中间态以主表为权威——本列在途/终态判定投影） */
enum class DeadlineDocStatus {
    PENDING_APPROVAL,
    PENDING_DISPATCH,
    PENDING_ACCEPT,
    PROCESSING,
    CLOSED,
    CANCELLED,
    ;

    companion object {
        fun of(raw: String): DeadlineDocStatus = entries.first { it.name == raw }
    }
}

/** 结论词表（SlaConclusions——判定权威在本域；NONE = 无截止/无口径，不进统计分母） */
enum class SlaConclusion {
    NONE,
    ON_TIME,
    OVERDUE,
    ;

    companion object {
        fun of(raw: String?): SlaConclusion? = raw?.let { name -> entries.first { it.name == name } }
    }
}

/** 单行生命周期（ACTIVE 在途 / INVALID 终态失效退出扫描；复活重置 ACTIVE） */
enum class DeadlineStatus {
    ACTIVE,
    INVALID,
    ;

    companion object {
        fun of(raw: String): DeadlineStatus = entries.first { it.name == raw }
    }
}

/** 时钟行载体（纯数据） */
data class WoDeadlineRow(
    val id: Long,
    val businessKey: String,
    val deadlineAt: OffsetDateTime?,
    val docStatus: DeadlineDocStatus,
    val suspended: Boolean,
    val urgeDeadlineAt: OffsetDateTime?,
    val urgedAt: OffsetDateTime?,
    val overdueAt: OffsetDateTime?,
    val conclusion: SlaConclusion?,
    val status: DeadlineStatus,
    val slaKey: String?,
    val escalatedAt: OffsetDateTime?,
    val nextDueAt: OffsetDateTime?,
    val expectedResponseAt: OffsetDateTime?,
    val responseBreachedAt: OffsetDateTime?,
    val versionNo: Long,
    val updateBy: String,
    val updateTime: OffsetDateTime,
) {
    /** 在途态 = 非 CLOSED ∧ 非 CANCELLED（扫描谓词取词 §2.3.2；终态行已 INVALID 出窗，防御位） */
    val inFlight: Boolean
        get() = docStatus != DeadlineDocStatus.CLOSED && docStatus != DeadlineDocStatus.CANCELLED

    companion object {
        fun of(r: ResultRow): WoDeadlineRow =
            WoDeadlineRow(
                id = r[WoDeadlineTable.id].value,
                businessKey = r[WoDeadlineTable.businessKey],
                deadlineAt = r[WoDeadlineTable.deadlineAt],
                docStatus = DeadlineDocStatus.of(r[WoDeadlineTable.docStatus]),
                suspended = r[WoDeadlineTable.suspended] != 0,
                urgeDeadlineAt = r[WoDeadlineTable.urgeDeadlineAt],
                urgedAt = r[WoDeadlineTable.urgedAt],
                overdueAt = r[WoDeadlineTable.overdueAt],
                conclusion = SlaConclusion.of(r[WoDeadlineTable.conclusion]),
                status = DeadlineStatus.of(r[WoDeadlineTable.status]),
                slaKey = r[WoDeadlineTable.slaKey],
                escalatedAt = r[WoDeadlineTable.escalatedAt],
                nextDueAt = r[WoDeadlineTable.nextDueAt],
                expectedResponseAt = r[WoDeadlineTable.expectedResponseAt],
                responseBreachedAt = r[WoDeadlineTable.responseBreachedAt],
                versionNo = r[WoDeadlineTable.versionNo],
                updateBy = r[WoDeadlineTable.updateBy],
                updateTime = r[WoDeadlineTable.updateTime],
            )
    }
}
