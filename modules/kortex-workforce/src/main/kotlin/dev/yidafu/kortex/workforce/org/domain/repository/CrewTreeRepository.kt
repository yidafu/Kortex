package dev.yidafu.kortex.workforce.org.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.workforce.org.domain.table.CrewTreeRow
import dev.yidafu.kortex.workforce.org.domain.table.CrewTreeTable
import dev.yidafu.kortex.workforce.org.domain.table.OrgStatus
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * kx_crew_tree 仓（原仓 CrewTreeRepository 行为对齐）：逻辑删 deleted 列存在但 W1 面无软删读取分支
 * （删除前置 = 树内无班组后直接物理删行——原仓 deleteById 同构）；软删键占用复活守卫随同步族。
 * 仓不发起新事务（规则 7）；CAS 更新（0 行交 core 抛 40902）。
 */

@Component
class CrewTreeRepository {
    fun findByKey(treeKey: String): CrewTreeRow? =
        CrewTreeTable
            .selectAll()
            .where { (CrewTreeTable.treeKey eq treeKey) and (CrewTreeTable.deleted eq false) }
            .limit(1)
            .firstOrNull()
            ?.let(CrewTreeRow::of)

    fun listAll(): List<CrewTreeRow> =
        CrewTreeTable
            .selectAll()
            .where { CrewTreeTable.deleted eq false }
            .orderBy(CrewTreeTable.id to SortOrder.ASC)
            .map(CrewTreeRow::of)

    fun insert(
        treeKey: String,
        name: String,
        description: String?,
        actor: String,
    ): Long =
        CrewTreeTable
            .insert {
                it[CrewTreeTable.treeKey] = treeKey
                it[CrewTreeTable.name] = name
                it[CrewTreeTable.description] = description
                it[status] = OrgStatus.ENABLED.name
                it.stampCreated(CrewTreeTable, actor)
            }.let { checkNotNull(it)[CrewTreeTable.id].value }

    fun update(
        id: Long,
        name: String,
        description: String?,
        expectedVersion: Long,
        actor: String,
    ): Boolean =
        CrewTreeTable.update({
            (CrewTreeTable.id eq id) and (CrewTreeTable.versionNo eq expectedVersion)
        }) {
            it[CrewTreeTable.name] = name
            it[CrewTreeTable.description] = description
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(CrewTreeTable, actor)
        } > 0

    fun updateStatus(
        id: Long,
        status: OrgStatus,
        expectedVersion: Long,
        actor: String,
    ): Boolean =
        CrewTreeTable.update({
            (CrewTreeTable.id eq id) and (CrewTreeTable.versionNo eq expectedVersion)
        }) {
            it[CrewTreeTable.status] = status.name
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(CrewTreeTable, actor)
        } > 0

    fun deleteById(id: Long) {
        CrewTreeTable.deleteWhere { CrewTreeTable.id eq id }
    }
}
