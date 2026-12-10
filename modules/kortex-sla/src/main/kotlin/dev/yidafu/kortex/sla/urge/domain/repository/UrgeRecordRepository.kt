package dev.yidafu.kortex.sla.urge.domain.repository

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.sla.policy.core.SlaErrorCodes
import dev.yidafu.kortex.sla.urge.domain.table.UrgeRecordRow
import dev.yidafu.kortex.sla.urge.domain.table.UrgeRecordTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * 催办频控仓（频控行状态机 / UrgeServiceTest 6 用例对照）：条件 UPDATE 先行
 * （影响行数 = 窗口外放行）→ 行不存在 INSERT（新接收人，UQ 兜底并发双插、落败方 PG 事务中止
 * 不可续语句 → 40950 收口——RuntimeRepositories.kt:85-139 行为锚）。仓不发起事务。
 */

@Repository
class UrgeRecordRepository {
    /**
     * 频控推进（M3 原子纪律）：窗口条件 UPDATE 先行——已存在且窗口内 → false 拦截；
     * 行不存在 → INSERT（urge_count=1）。**不先 INSERT 后补 UPDATE**：PG 事务内唯一约束失败会
     * 中止整个事务（后续语句 25P02），捕获降级路径不可行；极端并发双插由 UQ 落败方抛 40950。
     */
    fun advanceWindow(
        businessKey: String,
        recipientKey: String,
        windowMinutes: Long,
        now: OffsetDateTime,
        actor: String,
    ): Boolean {
        val windowStart = now.minusSeconds(windowMinutes * 60)
        val advanced =
            UrgeRecordTable.update(
                {
                    (UrgeRecordTable.businessKey eq businessKey) and
                        (UrgeRecordTable.recipientActorKey eq recipientKey) and
                        (UrgeRecordTable.lastUrgeTime less windowStart)
                },
            ) {
                it[UrgeRecordTable.lastUrgeTime] = now
                it[UrgeRecordTable.urgeCount] = UrgeRecordTable.urgeCount + 1
                it.stampUpdated(UrgeRecordTable, actor, now)
            } > 0
        if (advanced) return true
        val exists =
            UrgeRecordTable
                .selectAll()
                .where {
                    (UrgeRecordTable.businessKey eq businessKey) and (UrgeRecordTable.recipientActorKey eq recipientKey)
                }.any()
        if (exists) return false // 行在、窗口未过：频控拦截
        try {
            return UrgeRecordTable
                .insert {
                    it[UrgeRecordTable.businessKey] = businessKey
                    it[UrgeRecordTable.recipientActorKey] = recipientKey
                    it[UrgeRecordTable.lastUrgeTime] = now
                    it[UrgeRecordTable.urgeCount] = 1
                    it.stampCreated(UrgeRecordTable, actor, now)
                }.insertedCount > 0
        } catch (ex: ExposedSQLException) {
            if (ex.sqlState == "23505") {
                // 并发双插落败方：事务已被 PG 中止，不可再续语句——按并发冲突 40950 收口（M3）
                throw KortexException(SlaErrorCodes.URGE_OPERATION_NOT_ALLOWED, "PRECONDITION:催办并发冲突，请重试")
            }
            throw ex
        }
    }

    /** 催办计数（事件载荷 urgeCount——按单取 max；零行 = 0） */
    fun urgeCountOf(businessKey: String): Int =
        UrgeRecordTable
            .selectAll()
            .where { UrgeRecordTable.businessKey eq businessKey }
            .maxOfOrNull { it[UrgeRecordTable.urgeCount] } ?: 0

    /** 按单取频控行（留痕查询面——uk 首列承载，无独立索引） */
    fun rowsOf(businessKey: String): List<UrgeRecordRow> =
        UrgeRecordTable
            .selectAll()
            .where { UrgeRecordTable.businessKey eq businessKey }
            .orderBy(UrgeRecordTable.id)
            .map(UrgeRecordRow.Companion::of)
}
