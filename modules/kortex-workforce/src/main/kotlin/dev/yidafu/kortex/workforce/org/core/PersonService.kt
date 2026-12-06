package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.workforce.org.domain.repository.OrgUnitRepository
import dev.yidafu.kortex.workforce.org.domain.repository.PersonRepository
import dev.yidafu.kortex.workforce.org.domain.repository.ProxyRepository
import dev.yidafu.kortex.workforce.org.domain.repository.RoleRepository
import dev.yidafu.kortex.workforce.org.domain.table.OrgType
import dev.yidafu.kortex.workforce.org.domain.table.PersonOrgRelType
import dev.yidafu.kortex.workforce.org.domain.table.PersonRow
import dev.yidafu.kortex.workforce.org.domain.table.PersonSkillRow
import dev.yidafu.kortex.workforce.org.domain.table.ServiceRegionKeys
import dev.yidafu.kortex.workforce.org.domain.table.SkillKeyUsageRow
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 人员应用服务（原仓 PersonService 行为对齐）：属性全集维护（username 不可改 + superior=self 拒 +
 * 工号排除自身查重）、状态机（§2.4.2 迁移表——同态/RESIGNED 源 40901、离职不可逆）、
 * 技能/区域/组织关系/角色四集合替换（PUT 整组删全重插；角色存在性 42201——同步永不覆盖，§2.4.3）、
 * 批量画像（组织/角色/技能一次聚合无 N+1；roleNames 与 roleKeys 同序对齐）、技能键目录。
 * 离职联动换轨 = 事件留痕（person.status.changed afterCommit）；DepartureHandoverPort 缺省 NoOp 随 W4 装配。
 */

@Service
class PersonService(
    private val personRepo: PersonRepository,
    private val orgRepo: OrgUnitRepository,
    private val roleRepo: RoleRepository,
    private val proxyRepo: ProxyRepository,
    private val notifier: WorkforceEventNotifier,
) {
    // ------------------------------------------------------------ 查询

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun page(query: PersonPageQuery): Pair<List<PersonRow>, Long> = personRepo.page(query.page, query.size, query.filters, query.sorts)

    /** 详情聚合五面（组织关系/组织/角色/技能/代理——W3 起角色与代理回填真值） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun get(id: Long): PersonDetail {
        val person = requirePerson(id)
        val relations = personRepo.listOrgRelations(person.id)
        val orgs = orgRepo.findByIds(relations.map { it.orgId })
        return PersonDetail(
            person = person,
            orgRelations = relations.map { OrgRelationView(it.id, it.personId, it.orgId, it.relType) },
            orgs = orgs,
            roleIds = personRepo.listRoleLinks(person.id).map { it.roleId },
            skills = personRepo.listSkills(person.id),
            proxies = proxyRepo.listByPerson(person.id),
        )
    }

    /** 人员姓名批查（组织读面 leaderName 装配；悬空 id 不出现在结果） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun namesByIds(ids: Collection<Long>): Map<Long, String> = personRepo.findByIds(ids).associate { it.id to it.name }

    /** 技能键目录（设计器下拉取数）：在册画像技能键去重 + 持有人数，键字典序 */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun listSkillKeys(): List<SkillKeyUsageRow> = personRepo.listSkillKeyUsage()

    /** 批量画像（组织/技能一次聚合；不存在者不出现；onDuty/workload 随 W4/排班域供给——W2 恒 null） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun profiles(personIds: List<Long>): List<PersonProfileView> {
        if (personIds.isEmpty()) return emptyList()
        val persons = personRepo.findByIds(personIds)
        val relationsByPerson = personRepo.listOrgRelationsByPersonIds(persons.map { it.id }).groupBy { it.personId }
        val skillsByPerson = personRepo.listSkillsByPersonIds(persons.map { it.id }).groupBy { it.personId }
        // 角色三面批装配（roleIds/roleKeys/roleNames 同序对齐；悬空链——角色已逻辑删——整链不出现，
        // 三面恒等长；replaceRoles 存在性校验使悬空链为脏数据态，聚合面以沉默丢弃而非占位补假）
        val linksByPerson = personRepo.listRoleLinksByPersonIds(persons.map { it.id }).groupBy { it.personId }
        val rolesById = roleRepo.findByIds(linksByPerson.values.flatten().map { it.roleId }).associateBy { it.id }
        return persons.map { person ->
            val relations = relationsByPerson[person.id].orEmpty()
            val roles = linksByPerson[person.id].orEmpty().mapNotNull { rolesById[it.roleId] }
            PersonProfileView(
                personId = person.id,
                username = person.username,
                name = person.name,
                status = person.status,
                employeeNo = person.employeeNo,
                primaryOrgId = relations.firstOrNull { it.relType == PersonOrgRelType.PRIMARY }?.orgId,
                concurrentOrgIds = relations.filter { it.relType == PersonOrgRelType.CONCURRENT }.map { it.orgId },
                roleIds = roles.map { it.id },
                roleKeys = roles.map { it.roleKey },
                roleNames = roles.map { it.name },
                skills = skillsByPerson[person.id].orEmpty().map { PersonSkillView(it.skillKey, it.level) },
                homeRegionKey = person.homeRegionKey,
                serviceRegionKeys = person.serviceRegionKeys?.values.orEmpty(),
            )
        }
    }

    // ------------------------------------------------------------ 写路径

    @Transactional(rollbackFor = [Exception::class])
    fun create(cmd: CreatePersonCommand): PersonRow {
        val username = cmd.username.trim()
        requireField(username.isNotEmpty() && username.length <= 64, "username", "username 必填且 ≤64")
        requireField(cmd.name.isNotBlank(), "name", "姓名不可为空")
        if (personRepo.existsByUsername(username)) {
            throw fieldError("username", "username 已存在：$username")
        }
        cmd.employeeNo
            ?.takeIf { it.isNotBlank() }
            ?.let {
                if (personRepo.existsByEmployeeNo(it)) throw fieldError("employeeNo", "工号已存在：$it")
            }
        cmd.superiorId?.let { requirePerson(it) }
        val id =
            personRepo.insert(
                username = username,
                employeeNo = cmd.employeeNo?.trim(),
                name = cmd.name.trim(),
                superiorId = cmd.superiorId,
                homeRegionKey = cmd.homeRegionKey,
                serviceRegionKeys = toRegionKeys(cmd.serviceRegionKeys),
                mobile = cmd.mobile,
                email = cmd.email,
                extJson = cmd.extJson,
                actor = currentActor(),
            )
        val row = requirePerson(id)
        notifier.personEdited(id, username)
        return row
    }

    @Transactional(rollbackFor = [Exception::class])
    fun update(
        id: Long,
        cmd: UpdatePersonCommand,
    ): PersonRow {
        val person = requirePerson(id)
        requireField(cmd.name.isNotBlank(), "name", "姓名不可为空")
        cmd.employeeNo
            ?.takeIf { it.isNotBlank() }
            ?.let {
                if (personRepo.existsByEmployeeNo(it, excludeId = id)) {
                    throw fieldError("employeeNo", "工号已存在：$it")
                }
            }
        cmd.superiorId?.let { superior ->
            if (superior == id) throw fieldError("superiorId", "直属上级不可为自身")
            requirePerson(superior)
        }
        val updated =
            personRepo.update(
                id = id,
                employeeNo = cmd.employeeNo?.trim(),
                name = cmd.name.trim(),
                superiorId = cmd.superiorId,
                homeRegionKey = cmd.homeRegionKey,
                serviceRegionKeys = toRegionKeys(cmd.serviceRegionKeys),
                mobile = cmd.mobile,
                email = cmd.email,
                extJson = cmd.extJson,
                expectedVersion = cmd.version,
                actor = currentActor(),
            )
        if (!updated) throw versionConflict(person.username)
        notifier.personEdited(id, person.username)
        return requirePerson(id)
    }

    /**
     * 状态变迁（§2.4.2 迁移表）：同态 40901 / RESIGNED 终态源 40901（离职不可逆，二次确认在前端）；
     * 事件 afterCommit（载荷 {personId, username, status}——分派动态重派唯一零漏发消费方事件）。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun changeStatus(
        id: Long,
        cmd: PersonStatusChangeCommand,
    ): PersonRow {
        val person = requirePerson(id)
        val current = person.status
        val target = cmd.status
        when (checkStatusTransition(current, target)) {
            StatusTransitionCheck.SAME_STATE -> {
                throw KortexException(ErrorCodes.STATE_CONFLICT, "状态未变化：$current")
            }

            StatusTransitionCheck.TERMINAL_SOURCE -> {
                throw KortexException(ErrorCodes.STATE_CONFLICT, "离职为终态，不可逆")
            }

            StatusTransitionCheck.OK -> {
                Unit
            }
        }
        val updated = personRepo.updateStatus(id, target, cmd.version, currentActor())
        if (!updated) throw versionConflict(person.username)
        notifier.personStatusChanged(id, person.username, target.name)
        return requirePerson(id)
    }

    // ------------------------------------------------------------ 子资源集合替换（PUT 语义）

    /** 技能集合替换：键去重 + level 1–5 服务层钳制（同步永不覆盖——非托管字段） */
    @Transactional(rollbackFor = [Exception::class])
    fun replaceSkills(
        id: Long,
        skills: List<PersonSkillView>,
    ) {
        requirePerson(id)
        requireField(skills.size == skills.map { it.skillKey }.distinct().size, "skills", "技能键不可重复")
        skills.forEach {
            requireField(it.skillKey.isNotBlank(), "skills", "技能键不可为空")
            requireField(it.level in 1..5, "skills", "技能等级须为 1–5：${it.skillKey}=${it.level}")
        }
        personRepo.replaceSkills(
            id,
            skills.map { PersonSkillRow(id, it.skillKey.trim(), it.level) },
            currentActor(),
        )
    }

    /** 可服务区域集合替换（CAS；空集 → 列置 NULL） */
    @Transactional(rollbackFor = [Exception::class])
    fun replaceServiceRegions(
        id: Long,
        regionKeys: List<String>,
        version: Long,
    ) {
        val person = requirePerson(id)
        val updated =
            personRepo.updateServiceRegions(
                id = id,
                keys = if (regionKeys.isEmpty()) null else ServiceRegionKeys(regionKeys.map { it.trim() }),
                expectedVersion = version,
                actor = currentActor(),
            )
        if (!updated) throw versionConflict(person.username)
    }

    /**
     * 组织关系替换 = 调动语义（§2.4.6 伪代码）：≥1 主属 / 唯一主属 / 主属非班组 42201；
     * 并发双主属由 uk_person_org_primary 部分唯一索引拦一（W2 IT 必检位）；不发 PERSON_STATUS_CHANGED。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun replaceOrgRelations(
        id: Long,
        relations: List<Pair<Long, PersonOrgRelType>>,
    ) {
        requirePerson(id)
        requireField(relations.isNotEmpty(), "orgRelations", "至少需要一个主属组织")
        val primaryCount = relations.count { it.second == PersonOrgRelType.PRIMARY }
        requireField(primaryCount == 1, "orgRelations", "主属组织必须且只能有一个")
        val orgIds = relations.map { it.first }.distinct()
        val orgs = orgRepo.findByIds(orgIds)
        if (orgs.size != orgIds.size) throw fieldError("orgRelations", "组织不存在或含停用外组织")
        val orgById = orgs.associateBy { it.id }
        relations.forEach { (orgId, relType) ->
            val org = orgById.getValue(orgId)
            if (relType == PersonOrgRelType.PRIMARY && org.orgType == OrgType.CREW) {
                throw fieldError("orgRelations", "主属组织不可为班组（班组经兼职加入）：${org.orgKey}")
            }
        }
        personRepo.replaceOrgRelations(id, relations, currentActor())
        notifier.personEdited(id, requirePerson(id).username)
    }

    /**
     * 角色分配集合替换（批量勾选；角色存在性 42201——同步永不覆盖，§2.4.3/§2.5.1 #26）：
     * 整组删全重插无行级 CAS（PUT 语义）；事件仅 person 缓存族面（不发 STATUS_CHANGED——非状态变迁）。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun replaceRoles(
        id: Long,
        roleIds: List<Long>,
    ) {
        requirePerson(id)
        val distinct = roleIds.distinct()
        val roles = roleRepo.findByIds(distinct)
        if (roles.size != distinct.size) {
            val missing = distinct - roles.map { it.id }.toSet()
            throw fieldError("roleIds", "角色不存在：$missing")
        }
        personRepo.replaceRoles(id, distinct, currentActor())
        notifier.personEdited(id, requirePerson(id).username)
    }

    // ------------------------------------------------------------ 内部

    private fun toRegionKeys(keys: List<String>): ServiceRegionKeys? = if (keys.isEmpty()) null else ServiceRegionKeys(keys)

    private fun requirePerson(id: Long): PersonRow = personRepo.findById(id) ?: throw KortexException(ErrorCodes.NOT_FOUND, "人员不存在")

    private fun requireField(
        ok: Boolean,
        field: String,
        message: String,
    ) {
        if (!ok) throw fieldError(field, message)
    }

    private fun fieldError(
        field: String,
        message: String,
    ): KortexException = KortexException(ErrorCodes.VALIDATION_FAILED, message, listOf(FieldIssue(field, message)))

    private fun versionConflict(username: String): KortexException = KortexException(ErrorCodes.VERSION_CONFLICT, "人员版本冲突：$username")

    private fun currentActor(): String = ActorContext.get()?.username ?: "system"
}
