package dev.yidafu.kortex.sla.clock.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_task_deadline 任务时钟行（§2.3.4——TTO 签收时限，随 S6 建表批；口径快照锁定 D26④——
 * tto_type/tto_value 起算时点落值，策略后续变更不影响在途时钟）。insertStart 幂等 = 查空 +
 * ON CONFLICT 回读（先查后插在事件并发重放下撞 UQ——集成门禁实证改形，SlaRepositories.kt:166-194）。
 * dwell 快照两列 = §2.3.10「随 S6 建表批增列」（⑤ 节点停留段挂账节点绑定批——列先落位免后置 ALTER）。
 */

object TaskDeadlineTable : LongIdTable("kx_task_deadline"), AuditColumns {
    /** uk_task_deadline_task（一任务一时钟生命周期） */
    val taskId = varchar("task_id", 64)

    /** 实例上下文（任务面上下文键——§7-12 联裁语义） */
    val instanceId = varchar("instance_id", 64)

    /** idx_task_deadline_business（按单据查时钟记录——task-deadlines 端点） */
    val businessKey = varchar("business_key", 64)

    /** 节点锚（任务面批接入对齐；⑤ 节点停留段投影列） */
    val nodeKey = varchar("node_key", 64).nullable()

    /** 起算时绑定策略键（NOT NULL——无 SLA 不起算） */
    val slaKey = varchar("sla_key", 64)

    /** 起算 = 任务创建进入待签收时刻（任务行创建真值） */
    val startedAt = timestampWithTimeZone("started_at")
    val signedAt = timestampWithTimeZone("signed_at").nullable()

    /** 止表时点（签收、完成、实例终结、兜底扫描观测时刻） */
    val stoppedAt = timestampWithTimeZone("stopped_at").nullable()

    /** ON_TIME / OVERDUE / NONE（conclude 判定——escalated_at 非空恒 OVERDUE） */
    val conclusion = varchar("conclusion", 16).nullable()

    /** TTO 越限标记（markEscalated CAS——status=RUNNING ∧ escalated_at IS NULL 双条件） */
    val escalatedAt = timestampWithTimeZone("escalated_at").nullable()

    /** 口径快照锁定（DURATION=ISO-8601 工作时长 / AT=HH:mm） */
    val ttoType = varchar("tto_type", 16).default("DURATION")
    val ttoValue = varchar("tto_value", 64)

    /** REMIND 动作痕迹（markRemind 先读后写不参与幂等——幂等在事件/执行记录侧） */
    val remindCount = integer("remind_count").default(0)
    val lastRemindAt = timestampWithTimeZone("last_remind_at").nullable()

    /** 暂停投影（pause CAS paused_at IS NULL 置位；resume CAS paused_at=期望值 + 累计归位） */
    val pausedAt = timestampWithTimeZone("paused_at").nullable()
    val pausedTotalMs = long("paused_total_ms").default(0)

    /** RUNNING / STOPPED（止表 CAS 条件） */
    val status = varchar("status", 16).default("RUNNING")

    /** ⑤ 节点停留 dwell 快照阈值（ms——起算复核落值；绑定缺位 = null 无停留规则） */
    val dwellThresholdMs = long("dwell_threshold_ms").nullable()

    /** ⑤ 节点停留越限一次 CAS 标记（挂账节点绑定批消费） */
    val dwellBreachedAt = timestampWithTimeZone("dwell_breached_at").nullable()
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_task_deadline_task", taskId)
        index(customIndexName = "idx_task_deadline_scan", isUnique = false, status, escalatedAt)
        index(customIndexName = "idx_task_deadline_business", isUnique = false, businessKey)
        index(customIndexName = "idx_task_deadline_started", isUnique = false, startedAt)
    }
}

/** 任务时钟口径快照词表（tto_type 值域——DURATION/AT 两值；ABSOLUTE 不适用 TTO，资产层 422 拒） */
enum class TaskClockType {
    DURATION,
    AT,
    ;

    companion object {
        fun of(raw: String): TaskClockType = entries.first { it.name == raw }
    }
}

/** 任务时钟行状态（RUNNING / STOPPED——止表 CAS 条件） */
enum class TaskClockStatus {
    RUNNING,
    STOPPED,
    ;

    companion object {
        fun of(raw: String): TaskClockStatus = entries.first { it.name == raw }
    }
}

/** 任务时钟行载体（纯数据） */
data class TaskDeadlineRow(
    val id: Long,
    val taskId: String,
    val instanceId: String,
    val businessKey: String,
    val nodeKey: String?,
    val slaKey: String,
    val startedAt: OffsetDateTime,
    val signedAt: OffsetDateTime?,
    val stoppedAt: OffsetDateTime?,
    val conclusion: SlaConclusion?,
    val escalatedAt: OffsetDateTime?,
    val ttoType: TaskClockType,
    val ttoValue: String,
    val remindCount: Int,
    val lastRemindAt: OffsetDateTime?,
    val pausedAt: OffsetDateTime?,
    val pausedTotalMs: Long,
    val status: TaskClockStatus,
    val dwellThresholdMs: Long?,
    val dwellBreachedAt: OffsetDateTime?,
) {
    companion object {
        fun of(r: ResultRow): TaskDeadlineRow =
            TaskDeadlineRow(
                id = r[TaskDeadlineTable.id].value,
                taskId = r[TaskDeadlineTable.taskId],
                instanceId = r[TaskDeadlineTable.instanceId],
                businessKey = r[TaskDeadlineTable.businessKey],
                nodeKey = r[TaskDeadlineTable.nodeKey],
                slaKey = r[TaskDeadlineTable.slaKey],
                startedAt = r[TaskDeadlineTable.startedAt],
                signedAt = r[TaskDeadlineTable.signedAt],
                stoppedAt = r[TaskDeadlineTable.stoppedAt],
                conclusion = SlaConclusion.of(r[TaskDeadlineTable.conclusion]),
                escalatedAt = r[TaskDeadlineTable.escalatedAt],
                ttoType = TaskClockType.of(r[TaskDeadlineTable.ttoType]),
                ttoValue = r[TaskDeadlineTable.ttoValue],
                remindCount = r[TaskDeadlineTable.remindCount],
                lastRemindAt = r[TaskDeadlineTable.lastRemindAt],
                pausedAt = r[TaskDeadlineTable.pausedAt],
                pausedTotalMs = r[TaskDeadlineTable.pausedTotalMs],
                status = TaskClockStatus.of(r[TaskDeadlineTable.status]),
                dwellThresholdMs = r[TaskDeadlineTable.dwellThresholdMs],
                dwellBreachedAt = r[TaskDeadlineTable.dwellBreachedAt],
            )
    }
}
