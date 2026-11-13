package dev.yidafu.kortex.workforce.org.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.workforce.org.domain.table.OrgStatus
import dev.yidafu.kortex.workforce.org.domain.table.OrgType
import dev.yidafu.kortex.workforce.org.domain.table.OrgUnitRow
import dev.yidafu.kortex.workforce.org.domain.table.OrgUnitTable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * kx_org_unit 仓（原仓 OrgUnitRepository 行为对齐；结构清理 = Insert/Update 载体收敛为仓内平铺签名）：
 * 树双模型（parent_id 直亲 + path 子树前缀）、CAS 更新（0 行交 core 抛 40902）、
 * 移动子树批量 path 改写（含停用节点——path 是存储内扫描键非引用，§2.4.8①）。
 * 仓不发起新事务（规则 7）；tenant_id 走列缺省不显式写（§2.3.1 D4 不展开）。
 */

@Component
class OrgUnitRepository {
    fun findById(id: Long): OrgUnitRow? =
        OrgUnitTable
            .selectAll()
            .where { OrgUnitTable.id eq id }
            .limit(1)
            .firstOrNull()
            ?.let(OrgUnitRow::of)

    fun findByKey(orgKey: String): OrgUnitRow? =
        OrgUnitTable
            .selectAll()
            .where { OrgUnitTable.orgKey eq orgKey }
            .limit(1)
            .firstOrNull()
            ?.let(OrgUnitRow::of)

    fun findByIds(ids: Collection<Long>): List<OrgUnitRow> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            OrgUnitTable
                .selectAll()
                .where { OrgUnitTable.id inList ids }
                .orderBy(OrgUnitTable.sortOrder to SortOrder.ASC, OrgUnitTable.id to SortOrder.ASC)
                .map(OrgUnitRow::of)
        }

    /** 直亲层懒加载；parentId=null 返回根层；tree() 无过滤面恒含停用（管理面浏览口径） */
    fun findChildren(
        parentId: Long?,
        includeDisabled: Boolean,
    ): List<OrgUnitRow> =
        OrgUnitTable
            .selectAll()
            .where(
                combine(
                    if (parentId == null) OrgUnitTable.parentId.isNull() else OrgUnitTable.parentId eq parentId,
                    (OrgUnitTable.status eq OrgStatus.ENABLED.name).takeIf { !includeDisabled },
                ),
            ).orderBy(OrgUnitTable.sortOrder to SortOrder.ASC, OrgUnitTable.id to SortOrder.ASC)
            .map(OrgUnitRow::of)

    /** 子树查询（含自身），path 前缀扫描，path 序即 DFS 序 */
    fun findSubtree(
        path: String,
        includeDisabled: Boolean,
    ): List<OrgUnitRow> =
        OrgUnitTable
            .selectAll()
            .where(
                combine(
                    OrgUnitTable.path like "$path%",
                    (OrgUnitTable.status eq OrgStatus.ENABLED.name).takeIf { !includeDisabled },
                ),
            ).orderBy(OrgUnitTable.path to SortOrder.ASC)
            .map(OrgUnitRow::of)

    /** 按关键字/类型过滤（树浏览 keyword 定位，含停用——管理面浏览）；命中 name 或 org_key */
    fun search(
        type: OrgType?,
        keyword: String?,
    ): List<OrgUnitRow> =
        OrgUnitTable
            .selectAll()
            .where(
                combine(
                    type?.let { OrgUnitTable.orgType eq it.name },
                    keyword
                        ?.takeIf { kw -> kw.isNotBlank() }
                        ?.let { kw -> (OrgUnitTable.name like "%$kw%") or (OrgUnitTable.orgKey like "%$kw%") },
                ),
            ).orderBy(OrgUnitTable.path to SortOrder.ASC)
            .limit(200)
            .map(OrgUnitRow::of)

    /** 树内班组（crew_tree_key 圈定，D17）；crewCount 统计与树内层级消费 */
    fun findCrewsByTree(
        treeKey: String,
        includeDisabled: Boolean,
    ): List<OrgUnitRow> =
        OrgUnitTable
            .selectAll()
            .where(
                combine(
                    (OrgUnitTable.orgType eq OrgType.CREW.name) and (OrgUnitTable.crewTreeKey eq treeKey),
                    (OrgUnitTable.status eq OrgStatus.ENABLED.name).takeIf { !includeDisabled },
                ),
            ).orderBy(OrgUnitTable.id to SortOrder.ASC)
            .map(OrgUnitRow::of)

    @Suppress("LongParameterList") // 仓签名 = 业务列平铺 + 审计尾参（dict 批同款口径）
    fun insert(
        orgKey: String,
        name: String,
        orgType: OrgType,
        parentId: Long?,
        path: String,
        crewTreeKey: String?,
        crewParentId: Long?,
        sortOrder: Int,
        dispatchCenterActor: String?,
        departureHandoverPolicy: String,
        leaderId: Long?,
        crewGroupRosterEnabled: Boolean,
        actor: String,
    ): Long =
        OrgUnitTable
            .insert {
                it[OrgUnitTable.orgKey] = orgKey
                it[OrgUnitTable.name] = name
                it[OrgUnitTable.orgType] = orgType.name
                it[OrgUnitTable.parentId] = parentId
                it[OrgUnitTable.path] = path
                it[OrgUnitTable.crewTreeKey] = crewTreeKey
                it[OrgUnitTable.crewParentId] = crewParentId
                it[OrgUnitTable.sortOrder] = sortOrder
                it[status] = OrgStatus.ENABLED.name
                it[OrgUnitTable.dispatchCenterActor] = dispatchCenterActor
                it[OrgUnitTable.departureHandoverPolicy] = departureHandoverPolicy
                it[OrgUnitTable.leaderId] = leaderId
                it[OrgUnitTable.crewGroupRosterEnabled] = crewGroupRosterEnabled
                it.stampCreated(OrgUnitTable, actor)
            }.let { checkNotNull(it)[OrgUnitTable.id].value }

    /** 全列 CAS 更新（update/move/company-config/leader/crew-config 共用；override 语义在 core 侧收敛） */
    @Suppress("LongParameterList") // 仓签名 = 业务列平铺 + 审计尾参（dict 批同款口径）
    fun update(
        id: Long,
        name: String,
        orgType: OrgType,
        parentId: Long?,
        path: String,
        crewTreeKey: String?,
        crewParentId: Long?,
        sortOrder: Int,
        dispatchCenterActor: String?,
        departureHandoverPolicy: String,
        leaderId: Long?,
        crewGroupRosterEnabled: Boolean,
        expectedVersion: Long,
        actor: String,
    ): Boolean =
        OrgUnitTable.update({
            (OrgUnitTable.id eq id) and (OrgUnitTable.versionNo eq expectedVersion)
        }) {
            it[OrgUnitTable.name] = name
            it[OrgUnitTable.orgType] = orgType.name
            it[OrgUnitTable.parentId] = parentId
            it[OrgUnitTable.path] = path
            it[OrgUnitTable.crewTreeKey] = crewTreeKey
            it[OrgUnitTable.crewParentId] = crewParentId
            it[OrgUnitTable.sortOrder] = sortOrder
            it[OrgUnitTable.dispatchCenterActor] = dispatchCenterActor
            it[OrgUnitTable.departureHandoverPolicy] = departureHandoverPolicy
            it[OrgUnitTable.leaderId] = leaderId
            it[OrgUnitTable.crewGroupRosterEnabled] = crewGroupRosterEnabled
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(OrgUnitTable, actor)
        } > 0

    fun updateStatus(
        id: Long,
        status: OrgStatus,
        expectedVersion: Long,
        actor: String,
    ): Boolean =
        OrgUnitTable.update({
            (OrgUnitTable.id eq id) and (OrgUnitTable.versionNo eq expectedVersion)
        }) {
            it[OrgUnitTable.status] = status.name
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(OrgUnitTable, actor)
        } > 0

    /**
     * 移动子树 path 批量改写：应用层按前缀计算各节点新路径后逐行更新（子树规模受控，单事务内完成）。
     * 路径改写真写操作——行内 version_no 自增（并发持旧版本的读改写由此可检，原仓 P2 缺陷二口径）。
     */
    fun updatePaths(
        newPathsById: Map<Long, String>,
        actor: String,
    ): Int =
        newPathsById.entries.sumOf { (id, newPath) ->
            OrgUnitTable.update({ OrgUnitTable.id eq id }) {
                it[path] = newPath
                it[versionNo] = versionNo + 1
                it.stampUpdated(OrgUnitTable, actor)
            }
        }

    /** 同级排序全序重排（orderedIds 序即 sort_order 值；无 CAS——全序覆盖语义） */
    fun updateSortOrder(
        orderedIds: List<Long>,
        actor: String,
    ): Int =
        orderedIds
            .mapIndexed { index, id ->
                OrgUnitTable.update({ OrgUnitTable.id eq id }) {
                    it[sortOrder] = index
                    it.stampUpdated(OrgUnitTable, actor)
                }
            }.sum()

    fun deleteById(id: Long) {
        OrgUnitTable.deleteWhere { OrgUnitTable.id eq id }
    }
}

private fun combine(vararg ops: Op<Boolean>?): Op<Boolean> = ops.filterNotNull().reduceOrNull { acc, op -> acc and op } ?: Op.TRUE
