package dev.yidafu.kortex.runtime.formdata.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGateRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGateStatus
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGateTable
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.dao.DuplicateKeyException
import org.springframework.stereotype.Component

/*
 * 闸位行仓（表单域核心设计 §4.11.13——闸位行状态机承载；append + CAS 两类写面）：
 * - 不变式 1 同闸位在途唯一 = 部分唯一索引 uk_wo_gate_inflight（V24）——并发重复发起 23505 由
 *   Spring 转 DuplicateKeyException，服务层 rethrowMapped 40929（与 approval_instance_id uk
 *   双保险——后者理论不可达（id 随机），仅作数据完整性锚）；
 * - 不变式 2 闸位行不可复活 = 本仓只提供 IN_FLIGHT 起点出边的 CAS 方法（终态出边零，历史只增）；
 * - 不变式 4 结论幂等 = casConclude 失配 0 行（IN_FLIGHT 已走）→ 服务层按幂等重放收口。
 */
@Component
class WoGateRepository {
    @Suppress("LongParameterList") // 闸位行 = §4.11.13 列集平铺（仓层 INSERT 直映面——runtime 同款口径）
    fun insert(
        id: String,
        businessKey: String,
        gate: String,
        defKey: String,
        approvalInstanceId: String,
        submitDocVersion: Int,
        requestPayload: JsonElement?,
        actor: String,
        now: OffsetDateTime,
    ) {
        WoGateTable.insert {
            it[WoGateTable.id] = id
            it[WoGateTable.businessKey] = businessKey
            it[WoGateTable.gate] = gate
            it[WoGateTable.defKey] = defKey
            it[WoGateTable.approvalInstanceId] = approvalInstanceId
            it[WoGateTable.submitDocVersion] = submitDocVersion
            it[WoGateTable.requestPayload] = requestPayload
            it[WoGateTable.status] = WoGateStatus.IN_FLIGHT.name
            it.stampCreated(WoGateTable, actor, now)
        }
    }

    fun findByApprovalInstanceId(approvalInstanceId: String): WoGateRow? =
        WoGateTable
            .selectAll()
            .where { WoGateTable.approvalInstanceId eq approvalInstanceId }
            .singleOrNull()
            ?.let(WoGateRow::of)

    fun findById(id: String): WoGateRow? =
        WoGateTable
            .selectAll()
            .where { WoGateTable.id eq id }
            .singleOrNull()
            ?.let(WoGateRow::of)

    fun listByBusinessKey(businessKey: String): List<WoGateRow> =
        WoGateTable
            .selectAll()
            .where { WoGateTable.businessKey eq businessKey }
            .orderBy(WoGateTable.createTime to SortOrder.ASC)
            .map(WoGateRow::of)

    fun findInFlight(
        businessKey: String,
        gate: String,
    ): WoGateRow? =
        WoGateTable
            .selectAll()
            .where {
                (WoGateTable.businessKey eq businessKey) and (WoGateTable.gate eq gate) and
                    (WoGateTable.status eq WoGateStatus.IN_FLIGHT.name)
            }.singleOrNull()
            ?.let(WoGateRow::of)

    /**
     * 裁定④互斥判据：办结闸（COMPLETION）在途存在性——命令入口查
     * `(business_key, gate='COMPLETION', status='IN_FLIGHT')`。
     */
    fun hasCompletionInFlight(businessKey: String): Boolean = findInFlight(businessKey, "COMPLETION") != null

    /**
     * 结论 CAS（不变式 4——闸位行 status 迁移 + 结论固化同语句；IN_FLIGHT → 结论态单出边）。
     * 失配（行已终态 / 并发结论先落）= false → 服务层按幂等重放收口。ABANDONED 兜底同走本方法
     * （decidedBy 恒 null——工单先到终态、结论后到的机器兜底位）。
     */
    @Suppress("LongParameterList") // 结论 CAS 六参 = 行锚 + 结论四件 + 盖戳（行级直映面——仓层同款口径）
    fun casConclude(
        id: String,
        toStatus: WoGateStatus,
        decidedBy: String?,
        decidedAt: OffsetDateTime,
        comment: String?,
        actor: String,
    ): Boolean =
        WoGateTable
            .update({
                (WoGateTable.id eq id) and (WoGateTable.status eq WoGateStatus.IN_FLIGHT.name)
            }) {
                it[WoGateTable.status] = toStatus.name
                it[WoGateTable.decidedBy] = decidedBy
                it[WoGateTable.decidedAt] = decidedAt
                it[WoGateTable.comment] = comment
                it.stampUpdated(WoGateTable, actor, decidedAt)
            } > 0

    /**
     * 23505 冲突判别（部分唯一索引 uk_wo_gate_inflight / uk 唯一锚）：Exposed 抛
     * ExposedSQLException（不经 Spring JDBC 翻译——DuplicateKeyException 分支为防御位），
     * 沿 cause 链找 java.sql.SQLException SQLState 23505。
     */
    fun isInflightConflict(ex: Exception): Boolean =
        generateSequence(ex as Throwable?) { it.cause }.any {
            it is DuplicateKeyException ||
                (it is java.sql.SQLException && it.sqlState == SQLSTATE_UNIQUE_VIOLATION)
        }

    private companion object {
        /** PG 唯一约束违反 SQLState（23505——不变式 1 部分唯一索引 / approval_instance_id uk） */
        const val SQLSTATE_UNIQUE_VIOLATION = "23505"
    }
}
