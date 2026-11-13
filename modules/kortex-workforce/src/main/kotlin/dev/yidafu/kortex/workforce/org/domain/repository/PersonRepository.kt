package dev.yidafu.kortex.workforce.org.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.workforce.org.domain.table.PersonOrgRelType
import dev.yidafu.kortex.workforce.org.domain.table.PersonOrgRow
import dev.yidafu.kortex.workforce.org.domain.table.PersonOrgTable
import dev.yidafu.kortex.workforce.org.domain.table.PersonRoleLink
import dev.yidafu.kortex.workforce.org.domain.table.PersonRoleTable
import dev.yidafu.kortex.workforce.org.domain.table.PersonRow
import dev.yidafu.kortex.workforce.org.domain.table.PersonSkillRow
import dev.yidafu.kortex.workforce.org.domain.table.PersonSkillTable
import dev.yidafu.kortex.workforce.org.domain.table.PersonStatus
import dev.yidafu.kortex.workforce.org.domain.table.PersonTable
import dev.yidafu.kortex.workforce.org.domain.table.ServiceRegionKeys
import dev.yidafu.kortex.workforce.org.domain.table.SkillKeyUsageRow
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.countDistinct
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * kx_person 及其关系/属性子表（kx_person_org / kx_person_skill）仓——W2 面（原仓 PersonRepository
 * 行为对齐，person_role/proxy/role 族随 W3/W4 批）：
 * 分页 filter/sort 白名单在仓侧翻译（DSL 字符串解析在 core PersonPageQuery）；
 * 成员/画像查询 RESIGNED 排除与否按调用面（分页管理面不过滤、成员三查询过滤——W4 端口面）；
 * CAS 更新（0 行交 core 抛 40902）；集合替换整组删全重插（PUT 语义无行级 CAS）。
 */

@Component
class PersonRepository {
    fun findById(id: Long): PersonRow? =
        PersonTable
            .selectAll()
            .where { PersonTable.id eq id }
            .limit(1)
            .firstOrNull()
            ?.let(PersonRow::of)

    fun findByIds(ids: Collection<Long>): List<PersonRow> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            PersonTable.selectAll().where { PersonTable.id inList ids }.map(PersonRow::of)
        }

    fun findByUsername(username: String): PersonRow? =
        PersonTable
            .selectAll()
            .where { PersonTable.username eq username }
            .limit(1)
            .firstOrNull()
            ?.let(PersonRow::of)

    /** username 集合批查（CounterApi/分派管道批转消费——同名单值命中即收，无去重语义面） */
    fun findByUsernames(usernames: Collection<String>): List<PersonRow> =
        if (usernames.isEmpty()) {
            emptyList()
        } else {
            PersonTable.selectAll().where { PersonTable.username inList usernames }.map(PersonRow::of)
        }

    fun existsByUsername(username: String): Boolean =
        PersonTable
            .selectAll()
            .where { PersonTable.username eq username }
            .limit(1)
            .any()

    fun existsByEmployeeNo(
        employeeNo: String,
        excludeId: Long? = null,
    ): Boolean =
        PersonTable
            .selectAll()
            .where(
                combine(
                    PersonTable.employeeNo eq employeeNo,
                    excludeId?.let { PersonTable.id neq it },
                ),
            ).limit(1)
            .any()

    /** 姓名 contains 分页搜索（运行态执行人候选取数面；keyword 空 = 全量候选；RESIGNED 硬排除） */
    fun pageByNameContains(
        keyword: String,
        page: Int,
        size: Int,
    ): Pair<List<PersonRow>, Long> {
        val cond =
            combine(
                keyword
                    .takeIf { it.isNotBlank() }
                    ?.let { kw -> PersonTable.name like "%$kw%" },
                PersonTable.status neq PersonStatus.RESIGNED.name,
            )
        val total = PersonTable.selectAll().where { cond }.count()
        val rows =
            PersonTable
                .selectAll()
                .where { cond }
                .orderBy(PersonTable.id to SortOrder.ASC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(PersonRow::of)
        return rows to total
    }

    /**
     * 分页（filter 白名单 name/status/employeeNo/username eq + contains；orgId eq = 挂靠组织过滤
     * 主属 ∪ 兼职任一命中，kx_person_org 预收敛；sort 白名单 name/status/employeeNo/createTime）。
     */
    fun page(
        page: Int,
        size: Int,
        filters: List<PersonFilter>,
        sorts: List<Pair<String, Boolean>>,
    ): Pair<List<PersonRow>, Long> {
        val ops = ArrayList<Op<Boolean>>()
        for (f in filters) {
            if (f.field == "orgId") {
                val orgId = f.value.toLongOrNull()
                val personIds =
                    if (orgId == null) {
                        emptyList()
                    } else {
                        PersonOrgTable
                            .selectAll()
                            .where { PersonOrgTable.orgId eq orgId }
                            .map { it[PersonOrgTable.personId] }
                    }
                ops += if (personIds.isEmpty()) Op.FALSE else PersonTable.id inList personIds
                continue
            }
            val column = filterColumns[f.field] ?: f.reportUnknown()
            ops +=
                when (f.op) {
                    PersonFilterOp.EQ -> column eq f.value
                    PersonFilterOp.CONTAINS -> column like "%${f.value}%"
                }
        }
        val cond = ops.reduceOrNull { acc, op -> acc and op } ?: Op.TRUE
        val total = PersonTable.selectAll().where { cond }.count()
        val rows =
            PersonTable
                .selectAll()
                .where { cond }
                .orderByAll(sorts)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(PersonRow::of)
        return rows to total
    }

    private fun Query.orderByAll(sorts: List<Pair<String, Boolean>>): Query {
        if (sorts.isEmpty()) {
            orderBy(PersonTable.id to SortOrder.ASC)
        } else {
            sorts.forEach { (field, asc) ->
                orderBy(sortColumns.getValue(field) to if (asc) SortOrder.ASC else SortOrder.DESC)
            }
        }
        return this
    }

    /** 过滤字段白名单（employee_no 列可空，过滤匹配按字符串列——与原仓同构） */
    private val filterColumns: Map<String, Column<String>> =
        mapOf(
            "status" to PersonTable.status,
            "name" to PersonTable.name,
            "employeeNo" to PersonTable.employeeNo as Column<String>,
            "username" to PersonTable.username,
        )

    /** 排序字段白名单 */
    private val sortColumns: Map<String, Expression<*>> =
        mapOf(
            "name" to PersonTable.name,
            "status" to PersonTable.status,
            "employeeNo" to PersonTable.employeeNo,
            "createTime" to PersonTable.createTime,
        )

    @Suppress("LongParameterList") // 仓签名 = 业务列平铺 + 审计尾参（dict 批同款口径）
    fun insert(
        username: String,
        employeeNo: String?,
        name: String,
        superiorId: Long?,
        homeRegionKey: String?,
        serviceRegionKeys: ServiceRegionKeys?,
        mobile: String?,
        email: String?,
        extJson: JsonElement?,
        actor: String,
    ): Long =
        PersonTable
            .insert {
                it[PersonTable.username] = username
                it[PersonTable.employeeNo] = employeeNo
                it[PersonTable.name] = name
                it[status] = PersonStatus.ACTIVE.name
                it[PersonTable.superiorId] = superiorId
                it[PersonTable.homeRegionKey] = homeRegionKey
                it[PersonTable.serviceRegionKeys] = serviceRegionKeys
                it[PersonTable.mobile] = mobile
                it[PersonTable.email] = email
                it[PersonTable.extJson] = extJson
                it.stampCreated(PersonTable, actor)
            }.let { checkNotNull(it)[PersonTable.id].value }

    /** 属性全集 CAS 更新（username 不可改——列不在更新面；0 行 = 版本冲突交 core 抛 40902） */
    @Suppress("LongParameterList") // 仓签名 = 业务列平铺 + 审计尾参（dict 批同款口径）
    fun update(
        id: Long,
        employeeNo: String?,
        name: String,
        superiorId: Long?,
        homeRegionKey: String?,
        serviceRegionKeys: ServiceRegionKeys?,
        mobile: String?,
        email: String?,
        extJson: JsonElement?,
        expectedVersion: Long,
        actor: String,
    ): Boolean =
        PersonTable.update({
            (PersonTable.id eq id) and (PersonTable.versionNo eq expectedVersion)
        }) {
            it[PersonTable.employeeNo] = employeeNo
            it[PersonTable.name] = name
            it[PersonTable.superiorId] = superiorId
            it[PersonTable.homeRegionKey] = homeRegionKey
            it[PersonTable.serviceRegionKeys] = serviceRegionKeys
            it[PersonTable.mobile] = mobile
            it[PersonTable.email] = email
            it[PersonTable.extJson] = extJson
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(PersonTable, actor)
        } > 0

    /** 状态变迁 CAS（同态/终态源守卫在 core 前置） */
    fun updateStatus(
        id: Long,
        status: PersonStatus,
        expectedVersion: Long,
        actor: String,
    ): Boolean =
        PersonTable.update({
            (PersonTable.id eq id) and (PersonTable.versionNo eq expectedVersion)
        }) {
            it[PersonTable.status] = status.name
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(PersonTable, actor)
        } > 0

    /** 可服务区域集合替换 CAS（空集 = 列置 NULL；非托管字段——同步永不覆盖） */
    fun updateServiceRegions(
        id: Long,
        keys: ServiceRegionKeys?,
        expectedVersion: Long,
        actor: String,
    ): Boolean =
        PersonTable.update({
            (PersonTable.id eq id) and (PersonTable.versionNo eq expectedVersion)
        }) {
            it[serviceRegionKeys] = keys
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(PersonTable, actor)
        } > 0

    // ------------------------------------------------------------ kx_person_org

    fun listOrgRelations(personId: Long): List<PersonOrgRow> =
        PersonOrgTable.selectAll().where { PersonOrgTable.personId eq personId }.map(PersonOrgRow::of)

    fun listByOrg(orgId: Long): List<PersonOrgRow> =
        PersonOrgTable.selectAll().where { PersonOrgTable.orgId eq orgId }.map(PersonOrgRow::of)

    /** 组织集合内人员关系 IN 批查（停用前置检查子树人员面——无 N+1） */
    fun listByOrgIn(orgIds: Collection<Long>): List<PersonOrgRow> =
        if (orgIds.isEmpty()) {
            emptyList()
        } else {
            PersonOrgTable.selectAll().where { PersonOrgTable.orgId inList orgIds }.map(PersonOrgRow::of)
        }

    /** 批量画像（person-profiles 一次聚合，无 N+1） */
    fun listOrgRelationsByPersonIds(ids: Collection<Long>): List<PersonOrgRow> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            PersonOrgTable.selectAll().where { PersonOrgTable.personId inList ids }.map(PersonOrgRow::of)
        }

    fun insertOrgRelation(
        personId: Long,
        orgId: Long,
        relType: PersonOrgRelType,
        actor: String,
    ) {
        PersonOrgTable.insert {
            it[PersonOrgTable.personId] = personId
            it[PersonOrgTable.orgId] = orgId
            it[PersonOrgTable.relType] = relType.name
            it.stampCreated(PersonOrgTable, actor)
        }
    }

    /** 子资源集合替换（PUT 语义：全删后重建；并发双主属由 uk_person_org_primary 部分唯一索引拦一） */
    fun replaceOrgRelations(
        personId: Long,
        relations: List<Pair<Long, PersonOrgRelType>>,
        actor: String,
    ) {
        PersonOrgTable.deleteWhere { PersonOrgTable.personId eq personId }
        for ((orgId, relType) in relations) {
            insertOrgRelation(personId, orgId, relType, actor)
        }
    }

    // ------------------------------------------------------------ kx_person_role

    fun listRoleLinks(personId: Long): List<PersonRoleLink> =
        PersonRoleTable.selectAll().where { PersonRoleTable.personId eq personId }.map(PersonRoleLink::of)

    fun listRoleLinksByPersonIds(ids: Collection<Long>): List<PersonRoleLink> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            PersonRoleTable.selectAll().where { PersonRoleTable.personId inList ids }.map(PersonRoleLink::of)
        }

    /** 角色面圈人链（listByRoleKey——角色 id → 链行；RESIGNED 排除在 core 收口） */
    fun listRoleLinksByRole(roleId: Long): List<PersonRoleLink> =
        PersonRoleTable.selectAll().where { PersonRoleTable.roleId eq roleId }.map(PersonRoleLink::of)

    /** 角色分配集合替换（PUT 语义整组删全重插，无行级 CAS——§2.4.6 集合替换定式） */
    fun replaceRoles(
        personId: Long,
        roleIds: List<Long>,
        actor: String,
    ) {
        PersonRoleTable.deleteWhere { PersonRoleTable.personId eq personId }
        for (roleId in roleIds) {
            PersonRoleTable.insert {
                it[PersonRoleTable.personId] = personId
                it[PersonRoleTable.roleId] = roleId
                it.stampCreated(PersonRoleTable, actor)
            }
        }
    }

    // ------------------------------------------------------------ kx_person_skill

    fun listSkills(personId: Long): List<PersonSkillRow> =
        PersonSkillTable
            .selectAll()
            .where { PersonSkillTable.personId eq personId }
            .map(PersonSkillRow::of)

    fun listSkillsByPersonIds(ids: Collection<Long>): List<PersonSkillRow> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            PersonSkillTable
                .selectAll()
                .where { PersonSkillTable.personId inList ids }
                .map(PersonSkillRow::of)
        }

    /** 技能键目录：按 skill_key 去重聚合持有人数，键字典序（技能无主数据表，在册画像键集即目录） */
    fun listSkillKeyUsage(): List<SkillKeyUsageRow> {
        val personCountExpr = PersonSkillTable.personId.countDistinct()
        return PersonSkillTable
            .select(PersonSkillTable.skillKey, personCountExpr)
            .groupBy(PersonSkillTable.skillKey)
            .orderBy(PersonSkillTable.skillKey to SortOrder.ASC)
            .map { SkillKeyUsageRow(it[PersonSkillTable.skillKey], it[personCountExpr]) }
    }

    fun replaceSkills(
        personId: Long,
        skills: List<PersonSkillRow>,
        actor: String,
    ) {
        PersonSkillTable.deleteWhere { PersonSkillTable.personId eq personId }
        for (skill in skills) {
            PersonSkillTable.insert {
                it[PersonSkillTable.personId] = personId
                it[PersonSkillTable.skillKey] = skill.skillKey
                it[level] = skill.level
                it.stampCreated(PersonSkillTable, actor)
            }
        }
    }
}

/** 人员列表过滤项（解析后形态；op 白名单 = eq/contains——§2.5.1 #19） */
data class PersonFilter(
    val field: String,
    val op: PersonFilterOp,
    val value: String,
)

enum class PersonFilterOp { EQ, CONTAINS }

private fun PersonFilter.reportUnknown(): Nothing = throw IllegalArgumentException("人员列表不支持该过滤字段：$field")

private fun combine(vararg ops: Op<Boolean>?): Op<Boolean> = ops.filterNotNull().reduceOrNull { acc, op -> acc and op } ?: Op.TRUE
