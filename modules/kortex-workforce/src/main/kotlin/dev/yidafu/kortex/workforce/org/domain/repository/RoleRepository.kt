package dev.yidafu.kortex.workforce.org.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.workforce.org.domain.table.OrgStatus
import dev.yidafu.kortex.workforce.org.domain.table.RoleRow
import dev.yidafu.kortex.workforce.org.domain.table.RoleTable
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * kx_role 仓（原仓 RoleRepository 行为对齐）：读恒过滤逻辑删除位；role_key UQ 创建后不可改
 * （update 面不含 role_key 列）；低频配置表无 version_no（§2.3.6）——update 整行覆盖无 CAS。
 */

@Component
class RoleRepository {
    fun findById(id: Long): RoleRow? =
        RoleTable
            .selectAll()
            .where { (RoleTable.id eq id) and (RoleTable.deleted eq false) }
            .limit(1)
            .firstOrNull()
            ?.let(RoleRow::of)

    fun findByIds(ids: Collection<Long>): List<RoleRow> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            RoleTable
                .selectAll()
                .where { (RoleTable.id inList ids) and (RoleTable.deleted eq false) }
                .map(RoleRow::of)
        }

    fun findByKey(roleKey: String): RoleRow? =
        RoleTable
            .selectAll()
            .where { (RoleTable.roleKey eq roleKey) and (RoleTable.deleted eq false) }
            .limit(1)
            .firstOrNull()
            ?.let(RoleRow::of)

    /** 分页（filter 白名单 name/status；sort 白名单 name/status/createTime——DSL 解析在 core RolePageQuery） */
    fun page(
        page: Int,
        size: Int,
        filters: List<RoleFilter>,
        sorts: List<Pair<String, Boolean>>,
    ): Pair<List<RoleRow>, Long> {
        val ops = ArrayList<Op<Boolean>>()
        for (f in filters) {
            val column = filterColumns[f.field] ?: error("角色列表不支持该过滤字段：${f.field}")
            ops +=
                when (f.op) {
                    RoleFilterOp.EQ -> column eq f.value
                    RoleFilterOp.CONTAINS -> column like "%${f.value}%"
                }
        }
        val cond = (RoleTable.deleted eq false) and (ops.reduceOrNull { acc, op -> acc and op } ?: Op.TRUE)
        val total = RoleTable.selectAll().where { cond }.count()
        val rows =
            RoleTable
                .selectAll()
                .where { cond }
                .orderByAll(sorts)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(RoleRow::of)
        return rows to total
    }

    private fun Query.orderByAll(sorts: List<Pair<String, Boolean>>): Query {
        if (sorts.isEmpty()) {
            orderBy(RoleTable.id to SortOrder.ASC)
        } else {
            sorts.forEach { (field, asc) ->
                orderBy(sortColumns.getValue(field) to if (asc) SortOrder.ASC else SortOrder.DESC)
            }
        }
        return this
    }

    private val filterColumns: Map<String, Column<String>> =
        mapOf(
            "status" to RoleTable.status,
            "name" to RoleTable.name,
        )

    private val sortColumns: Map<String, Expression<*>> =
        mapOf(
            "name" to RoleTable.name,
            "status" to RoleTable.status,
            "createTime" to RoleTable.createTime,
        )

    fun insert(
        roleKey: String,
        name: String,
        description: String?,
        actor: String,
    ): Long =
        RoleTable
            .insert {
                it[RoleTable.roleKey] = roleKey
                it[RoleTable.name] = name
                it[RoleTable.description] = description
                it[status] = OrgStatus.ENABLED.name
                it.stampCreated(RoleTable, actor)
            }.let { checkNotNull(it)[RoleTable.id].value }

    /** 属性更新（role_key 不可改——列不在更新面；status 变更独立走 [updateStatus]，原仓同构） */
    fun update(
        id: Long,
        name: String,
        description: String?,
        actor: String,
    ) {
        RoleTable.update({ RoleTable.id eq id }) {
            it[RoleTable.name] = name
            it[RoleTable.description] = description
            it.stampUpdated(RoleTable, actor)
        }
    }

    /** 停用 ⇄ 启用（可逆；update「有值才变更」判定在 core） */
    fun updateStatus(
        id: Long,
        status: OrgStatus,
        actor: String,
    ) {
        RoleTable.update({ RoleTable.id eq id }) {
            it[RoleTable.status] = status.name
            it.stampUpdated(RoleTable, actor)
        }
    }
}

/** 角色列表过滤项（解析后形态；白名单 name/status——§2.5.1 #31） */
data class RoleFilter(
    val field: String,
    val op: RoleFilterOp,
    val value: String,
)

enum class RoleFilterOp { EQ, CONTAINS }
