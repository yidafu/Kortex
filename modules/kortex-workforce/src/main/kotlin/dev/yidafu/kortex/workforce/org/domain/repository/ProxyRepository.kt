package dev.yidafu.kortex.workforce.org.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.workforce.org.domain.table.ProxyConfigRow
import dev.yidafu.kortex.workforce.org.domain.table.ProxyConfigTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * kx_proxy_config 仓（原仓 ProxyRepository 行为对齐）：区间重叠前置校验查询（'[)' 边界——
 * 与 btree_gist 排他约束同口径，§2.4.8⑧）；区间行整行更新无 version_no；并发兜底 = 23P01 排他约束
 * （服务层收码同文案 42201）。
 */

@Component
class ProxyRepository {
    fun findById(id: Long): ProxyConfigRow? =
        ProxyConfigTable
            .selectAll()
            .where { ProxyConfigTable.id eq id }
            .limit(1)
            .firstOrNull()
            ?.let(ProxyConfigRow::of)

    fun listByPerson(personId: Long): List<ProxyConfigRow> =
        ProxyConfigTable.selectAll().where { ProxyConfigTable.personId eq personId }.map(ProxyConfigRow::of)

    /**
     * 同 person 的重叠区间（「同时段仅一个有效代理」前置校验面；'[)' 语义：start ≤ 存量 end 且 存量 start < end，
     * end 为空视为长期——FAR_FUTURE 上界对齐排他约束 coalesce(infinity) 口径）
     */
    fun listOverlapping(
        personId: Long,
        startAt: OffsetDateTime,
        endAt: OffsetDateTime?,
        excludeId: Long? = null,
    ): List<ProxyConfigRow> {
        var cond =
            (ProxyConfigTable.personId eq personId) and
                (ProxyConfigTable.startAt less (endAt ?: FAR_FUTURE)) and
                ((ProxyConfigTable.endAt greater startAt) or ProxyConfigTable.endAt.isNull())
        if (excludeId != null) cond = cond and (ProxyConfigTable.id neq excludeId)
        return ProxyConfigTable.selectAll().where(cond).map(ProxyConfigRow::of)
    }

    @Suppress("LongParameterList") // 仓签名 = 业务列平铺 + 审计尾参（dict 批同款口径）
    fun insert(
        personId: Long,
        proxyPersonId: Long,
        startAt: OffsetDateTime,
        endAt: OffsetDateTime?,
        reason: String?,
        actor: String,
    ): Long =
        ProxyConfigTable
            .insert {
                it[ProxyConfigTable.personId] = personId
                it[ProxyConfigTable.proxyPersonId] = proxyPersonId
                it[ProxyConfigTable.startAt] = startAt
                it[ProxyConfigTable.endAt] = endAt
                it[ProxyConfigTable.reason] = reason
                it.stampCreated(ProxyConfigTable, actor)
            }[ProxyConfigTable.id]
            .value

    @Suppress("LongParameterList") // 仓签名 = 业务列平铺 + 审计尾参（dict 批同款口径）
    fun update(
        id: Long,
        proxyPersonId: Long,
        startAt: OffsetDateTime,
        endAt: OffsetDateTime?,
        reason: String?,
        actor: String,
    ) {
        ProxyConfigTable.update({ ProxyConfigTable.id eq id }) {
            it[ProxyConfigTable.proxyPersonId] = proxyPersonId
            it[ProxyConfigTable.startAt] = startAt
            it[ProxyConfigTable.endAt] = endAt
            it[ProxyConfigTable.reason] = reason
            it.stampUpdated(ProxyConfigTable, actor)
        }
    }

    private companion object {
        /** end 为空（长期代理）参与重叠判定的比较上界（PG timestamp 可表示范围内的远期值，对齐 infinity 口径） */
        val FAR_FUTURE: OffsetDateTime = OffsetDateTime.parse("9999-12-31T23:59:59+00:00")
    }
}
