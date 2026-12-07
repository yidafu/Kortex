package dev.yidafu.kortex.workforce.core

import dev.yidafu.kortex.runtime.api.DeptRef
import dev.yidafu.kortex.runtime.api.OrgMembershipPort
import dev.yidafu.kortex.workforce.org.domain.repository.OrgUnitRepository
import dev.yidafu.kortex.workforce.org.domain.repository.PersonRepository
import dev.yidafu.kortex.workforce.org.domain.repository.RoleRepository
import dev.yidafu.kortex.workforce.org.domain.table.OrgStatus
import dev.yidafu.kortex.workforce.org.domain.table.PersonOrgRelType
import dev.yidafu.kortex.workforce.org.domain.table.PersonRow
import dev.yidafu.kortex.workforce.org.domain.table.PersonStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 组织成员解析端口生产实现（表单域核心设计 §4.11.9——原 A4 绿地 stub 的 W 批换真）：
 * 池成员 / 池键集 / 部门子树 / 在职 / 直属上级 / 归属部门六面全部落到人员组织域真表。
 *
 * 池键口径（分派域 §2.4.8⑦）：工单池键 = 分派映射首个组织型目标键 = kx_org_unit.org_key
 * （班组也是 org_type=CREW 的组织行），故成员判定以「人员-组织关系」为权威；同时兼容
 * ORG:/ROLE:/SKILL: 显式前缀（规则作者显式圈定时）与裸角色 / 技能键回落。
 * poolsOf 只返回组织键——kx_work_order.pool_key 列存的就是组织键，返回角色/技能键会造成
 * POOL 可见域谓词永不命中（假空列表）。
 */
@Service
@Transactional(readOnly = true, rollbackFor = [Exception::class])
class OrgMembershipAdapter(
    private val personRepo: PersonRepository,
    private val orgRepo: OrgUnitRepository,
    private val roleRepo: RoleRepository,
) : OrgMembershipPort {
    override fun isPoolMember(
        poolKey: String,
        actor: String,
    ): Boolean {
        if (poolKey.isBlank()) return false
        val person = activePerson(actor) ?: return false
        return explicitPoolMatch(poolKey, person) ?: barePoolMatch(poolKey, person)
    }

    override fun poolsOf(actor: String): List<String> {
        val person = activePerson(actor) ?: return emptyList()
        val orgIds = personRepo.listOrgRelations(person.id).map { it.orgId }.distinct()
        return orgRepo
            .findByIds(orgIds)
            .filter { it.status == OrgStatus.ENABLED }
            .map { it.orgKey }
    }

    override fun deptSubtreeOf(actor: String): List<String> {
        val person = activePerson(actor) ?: return emptyList()
        // 非主管空集：仅本人担任负责人的组织才展开子树（DEPT 可见域与主管 guard 的资格来源）
        val led =
            orgRepo
                .findByIds(personRepo.listOrgRelations(person.id).map { it.orgId }.distinct())
                .filter { it.leaderId == person.id && it.status == OrgStatus.ENABLED }
        if (led.isEmpty()) return emptyList()
        return led
            .flatMap { orgRepo.findSubtree(it.path, includeDisabled = true) }
            .map { it.orgKey }
            .distinct()
    }

    override fun isActive(actor: String): Boolean = activePerson(actor) != null

    override fun superiorOf(actor: String): String? {
        val person = personRepo.findByUsername(actor) ?: return null
        val superiorId = person.superiorId ?: return null
        val superior = personRepo.findById(superiorId) ?: return null
        return superior.username.takeIf { superior.status != PersonStatus.RESIGNED }
    }

    override fun deptOf(actor: String): DeptRef? {
        val person = personRepo.findByUsername(actor) ?: return null
        val relations = personRepo.listOrgRelations(person.id)
        val primary = relations.firstOrNull { it.relType == PersonOrgRelType.PRIMARY } ?: relations.firstOrNull()
        val orgId = primary?.orgId ?: return null
        val org = orgRepo.findById(orgId) ?: return null
        return DeptRef(org.orgKey, org.name)
    }

    // ------------------------------------------------------------ 内部

    /** 在职 = 未离职（LEAVE 仍属在职；RESIGNED 终态排除） */
    private fun activePerson(actor: String): PersonRow? = personRepo.findByUsername(actor)?.takeIf { it.status != PersonStatus.RESIGNED }

    /** 显式前缀池键（ORG:/ROLE:/SKILL:）——前缀不存在时返回 null 走裸键回落 */
    private fun explicitPoolMatch(
        poolKey: String,
        person: PersonRow,
    ): Boolean? {
        val separator = poolKey.indexOf(':')
        if (separator <= 0) return null
        val type = poolKey.substring(0, separator).uppercase()
        val key = poolKey.substring(separator + 1)
        if (key.isBlank()) return false
        return when (type) {
            ORG_PREFIX -> orgRepo.findByKey(key)?.let { it.status == OrgStatus.ENABLED && isOrgMember(person.id, it.id) } ?: false
            ROLE_PREFIX -> roleRepo.findByKey(key)?.let { it.status == OrgStatus.ENABLED && isRoleMember(person.id, it.id) } ?: false
            SKILL_PREFIX -> isSkillHolder(person.id, key)
            else -> null
        }
    }

    /** 裸键回落：组织键 → 角色键 → 技能键（分派派生产物恒组织键；后两档兼容手工规则键） */
    private fun barePoolMatch(
        poolKey: String,
        person: PersonRow,
    ): Boolean =
        orgRepo.findByKey(poolKey)?.let { it.status == OrgStatus.ENABLED && isOrgMember(person.id, it.id) }
            ?: roleRepo.findByKey(poolKey)?.let { it.status == OrgStatus.ENABLED && isRoleMember(person.id, it.id) }
            ?: isSkillHolder(person.id, poolKey)

    private fun isOrgMember(
        personId: Long,
        orgId: Long,
    ): Boolean = personRepo.listOrgRelations(personId).any { it.orgId == orgId }

    private fun isRoleMember(
        personId: Long,
        roleId: Long,
    ): Boolean = personRepo.listRoleLinks(personId).any { it.roleId == roleId }

    private fun isSkillHolder(
        personId: Long,
        skillKey: String,
    ): Boolean = personRepo.listSkills(personId).any { it.skillKey == skillKey }

    companion object {
        private const val ORG_PREFIX = "ORG"
        private const val ROLE_PREFIX = "ROLE"
        private const val SKILL_PREFIX = "SKILL"
    }
}
