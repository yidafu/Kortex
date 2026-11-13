package dev.yidafu.kortex.workforce.workload.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_workload_snapshot 负载快照（D31，人员组织域核心设计 §2.3.9）：一行一人五口径计数——
 * in_flight 派生列（写侧统一重算）；原子自增 UPDATE 显式无乐观锁（裁决 M3）；
 * 每日校准绝对值覆盖自愈（校准 Job 后置 §6-6）。结构唯一权威 = 迁移 V12__workforce_role_proxy.sql。
 */

object WorkloadSnapshotTable : LongIdTable("kx_workload_snapshot"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val personId = long("person_id")
    val inFlightCount = integer("in_flight_count").default(0)
    val signedCount = integer("signed_count").default(0)
    val candidateCount = integer("candidate_count").default(0)

    /** 委托中任务数（owner=本人 ∧ 委托态 PENDING——「含委派」口径加项） */
    val delegatedCount = integer("delegated_count").default(0)

    /** 协作子任务数（parentTaskId 非空 ∧ assignee=本人——「含会签子任务」口径加项） */
    val subtaskCount = integer("subtask_count").default(0)

    val lastUpdated = timestampWithTimeZone("last_updated")
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_workload_person", personId)
        index(customIndexName = "idx_workload_in_flight", isUnique = false, inFlightCount)
    }
}

data class WorkloadSnapshotRow(
    val personId: Long,
    val inFlightCount: Int,
    val signedCount: Int,
    val candidateCount: Int,
    val delegatedCount: Int,
    val subtaskCount: Int,
    val lastUpdated: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): WorkloadSnapshotRow =
            WorkloadSnapshotRow(
                personId = r[WorkloadSnapshotTable.personId],
                inFlightCount = r[WorkloadSnapshotTable.inFlightCount],
                signedCount = r[WorkloadSnapshotTable.signedCount],
                candidateCount = r[WorkloadSnapshotTable.candidateCount],
                delegatedCount = r[WorkloadSnapshotTable.delegatedCount],
                subtaskCount = r[WorkloadSnapshotTable.subtaskCount],
                lastUpdated = r[WorkloadSnapshotTable.lastUpdated],
            )
    }
}
