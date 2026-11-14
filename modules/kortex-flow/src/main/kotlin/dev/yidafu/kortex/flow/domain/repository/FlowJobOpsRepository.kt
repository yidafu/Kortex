package dev.yidafu.kortex.flow.domain.repository

import dev.yidafu.kortex.flow.domain.table.FlowJobTable
import java.time.OffsetDateTime
import javax.sql.DataSource
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.jdbc.core.JdbcTemplate

/*
 * 作业调度仓（FL4 认领/回收/重试/死信——调度器专用直写面，不经内核聚合：内核命令侧 job DONE
 * 走聚合 CAS，本仓不触碰 rev）：
 * - 认领 = SKIP LOCKED 条件置 LOCKED（§2.7 认领 SQL 形态）——Exposed DSL 超表达面，JdbcTemplate
 *   参数绑定 raw SQL（DynamicTableGateway 同款先例；调度 tx = TransactionExecutor 短事务内执行）；
 * - 锁过期回收 = 非失败不计数（retry_count 不动）；退避重试 / 死信 = retry_count + due_at 推进。
 */
class FlowJobOpsRepository(
    dataSource: DataSource,
) {
    private val jdbc = JdbcTemplate(dataSource)

    /**
     * 到期认领：`UPDATE … WHERE id IN (SELECT … WHERE state='READY' AND due_at <= now
     * ORDER BY due_at LIMIT ? FOR UPDATE SKIP LOCKED)`——置 LOCKED + owner/lock_expires，
     * RETURNING 认领 id 集（双调度器并发至多一执行，I3）。
     */
    fun claimDue(
        owner: String,
        now: OffsetDateTime,
        lockExpiresAt: OffsetDateTime,
        batch: Int,
    ): List<Long> =
        jdbc.query(
            "UPDATE kx_flow_job SET state = 'LOCKED', lock_owner = ?, lock_expires_at = ? " +
                "WHERE id IN (" +
                "SELECT id FROM kx_flow_job WHERE state = 'READY' AND due_at <= ? " +
                "ORDER BY due_at LIMIT ? FOR UPDATE SKIP LOCKED) RETURNING id",
            { ps ->
                ps.setString(1, owner)
                ps.setObject(2, lockExpiresAt)
                ps.setObject(3, now)
                ps.setInt(4, batch)
            },
        ) { rs, _ -> rs.getLong(1) }

    /** 锁过期回收（state = LOCKED ∧ lock_expires_at < now → READY——崩溃后原 owner 消亡自然重派） */
    fun reclaimExpired(now: OffsetDateTime): Int =
        FlowJobTable.update(
            { (FlowJobTable.state eq "LOCKED") and (FlowJobTable.lockExpiresAt less now) },
        ) {
            it[FlowJobTable.state] = "READY"
            it[FlowJobTable.lockOwner] = null
            it[FlowJobTable.lockExpiresAt] = null
        }

    fun loadJob(jobId: Long): ClaimedJob? =
        FlowJobTable
            .selectAll()
            .where { FlowJobTable.id eq jobId }
            .firstOrNull()
            ?.let { r ->
                ClaimedJob(
                    id = r[FlowJobTable.id],
                    type = r[FlowJobTable.jobType],
                    instanceId = r[FlowJobTable.instanceId],
                    businessKey = r[FlowJobTable.businessKey],
                    retryCount = r[FlowJobTable.retryCount],
                    lockOwner = r[FlowJobTable.lockOwner],
                )
            }

    /** 重试推进（retry_count + 1、due_at = next、锁面清空——FL4 退避重试；超 retry-max 由调度器判 DEAD） */
    fun markRetry(
        jobId: Long,
        retryCount: Int,
        nextDueAt: OffsetDateTime,
    ) {
        FlowJobTable.update({ FlowJobTable.id eq jobId }) {
            it[FlowJobTable.state] = "READY"
            it[FlowJobTable.retryCount] = retryCount
            it[FlowJobTable.lockOwner] = null
            it[FlowJobTable.lockExpiresAt] = null
            it[FlowJobTable.dueAt] = nextDueAt
        }
    }

    /** 死信（超 retry-max——管理面重放/丢弃 = 下方 replayDead / discard） */
    fun markDead(jobId: Long) {
        FlowJobTable.update({ FlowJobTable.id eq jobId }) {
            it[FlowJobTable.state] = "DEAD"
            it[FlowJobTable.lockOwner] = null
            it[FlowJobTable.lockExpiresAt] = null
        }
    }

    /** 死信重放（管理面 F5 契约——DEAD → READY 立即入队，锁面清空；@return false = 非 DEAD 态守卫拒绝） */
    fun replayDead(
        jobId: Long,
        now: OffsetDateTime,
    ): Boolean =
        FlowJobTable.update({ (FlowJobTable.id eq jobId) and (FlowJobTable.state eq "DEAD") }) {
            it[FlowJobTable.state] = "READY"
            it[FlowJobTable.lockOwner] = null
            it[FlowJobTable.lockExpiresAt] = null
            it[FlowJobTable.dueAt] = now
        } > 0

    /** 死信丢弃（管理面 F5 契约——DEAD → DONE 终结不执行；@return false = 非 DEAD 态守卫拒绝） */
    fun discard(jobId: Long): Boolean =
        FlowJobTable.update({ (FlowJobTable.id eq jobId) and (FlowJobTable.state eq "DEAD") }) {
            it[FlowJobTable.state] = "DONE"
            it[FlowJobTable.lockOwner] = null
            it[FlowJobTable.lockExpiresAt] = null
        } > 0

    /** 作业行视图（管理面 wire 载体——含状态/期限/锁面全列） */
    fun findJob(jobId: Long): JobWireRow? =
        FlowJobTable
            .selectAll()
            .where { FlowJobTable.id eq jobId }
            .firstOrNull()
            ?.let { r ->
                JobWireRow(
                    id = r[FlowJobTable.id],
                    type = r[FlowJobTable.jobType],
                    instanceId = r[FlowJobTable.instanceId],
                    businessKey = r[FlowJobTable.businessKey],
                    state = r[FlowJobTable.state],
                    dueAt = r[FlowJobTable.dueAt],
                    lockOwner = r[FlowJobTable.lockOwner],
                    retryCount = r[FlowJobTable.retryCount],
                )
            }

    data class ClaimedJob(
        val id: Long,
        val type: String,
        val instanceId: String,
        val businessKey: String,
        val retryCount: Int,
        val lockOwner: String?,
    )

    /** 作业行 wire 投影（replay / discard 响应源） */
    data class JobWireRow(
        val id: Long,
        val type: String,
        val instanceId: String,
        val businessKey: String,
        val state: String,
        val dueAt: OffsetDateTime,
        val lockOwner: String?,
        val retryCount: Int,
    )
}
