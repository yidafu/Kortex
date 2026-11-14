package dev.yidafu.kortex.workforce.core

import dev.yidafu.kortex.workforce.api.ActorResolution
import dev.yidafu.kortex.workforce.api.ActorResolutionService
import dev.yidafu.kortex.workforce.api.OrgQueryApi
import dev.yidafu.kortex.workforce.api.OrgStatus
import dev.yidafu.kortex.workforce.api.OrgType
import dev.yidafu.kortex.workforce.api.OrgUnitView
import dev.yidafu.kortex.workforce.api.PersonProfileApi
import dev.yidafu.kortex.workforce.api.PersonProfileView
import dev.yidafu.kortex.workforce.api.PersonSearchApi
import dev.yidafu.kortex.workforce.api.PersonSearchItemView
import dev.yidafu.kortex.workforce.api.PersonSearchPageView
import dev.yidafu.kortex.workforce.api.PersonSkillView
import dev.yidafu.kortex.workforce.api.PersonStatus
import dev.yidafu.kortex.workforce.api.PersonSummaryView
import dev.yidafu.kortex.workforce.api.ProxyApi
import dev.yidafu.kortex.workforce.org.core.PersonProfileView as DomainProfileView
import dev.yidafu.kortex.workforce.org.domain.repository.CrewTreeRepository
import dev.yidafu.kortex.workforce.org.domain.repository.OrgUnitRepository
import dev.yidafu.kortex.workforce.org.domain.repository.PersonRepository
import dev.yidafu.kortex.workforce.org.domain.repository.ProxyRepository
import dev.yidafu.kortex.workforce.org.domain.repository.RoleRepository
import dev.yidafu.kortex.workforce.org.domain.table.OrgStatus as DomainOrgStatus
import dev.yidafu.kortex.workforce.org.domain.table.OrgType as DomainOrgType
import dev.yidafu.kortex.workforce.org.domain.table.OrgUnitRow
import dev.yidafu.kortex.workforce.org.domain.table.PersonOrgRelType
import dev.yidafu.kortex.workforce.org.domain.table.PersonStatus as DomainPersonStatus
import dev.yidafu.kortex.workforce.workload.core.WorkloadReadService
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 供给端口内置实现（原仓 WorkforceApiImpl 同名同语义 D13；§2.4.4 端口表全方法面）：
 * OrgQuery / PersonProfile / PersonSearch / Proxy / ActorResolution 五面单类 + WorkloadApi 委托
 * WorkloadReadService（协议视图 ↔ 域内投影逐方法换轨）。读面恒 readOnly 直查（缓存键族
 * DomainCache 随 common 横切面落地批装配——挂账 §2.4.5 infra/WorkforceCaches，缺位期读恒真源，
 * 语义强于失效）；负命中（画像缺员/查无此人）为结果值非 null 穿透面，由契约逐方法语义承载。
 * RESIGNED 排除在成员三查询 / listByRoleKey / 姓名搜索仓储 SQL 侧收口（§2.4.4）。
 * 〔DomainCache 名称两义消歧 2026-11-14〕本域所称 DomainCache = 分派域 §2.6 提案、随 common
 * 横切批定案的读缓存横切件——与 R9 裁撤的表单域元数据子域「声明性无读点缓存」（同名异义，
 * 2026-11-06 裁不建，平台底座测试文档 §12.5 注记）无关；命名随 common 横切批消歧
 * （定案更名〔如 DomainReadCache〕则本域文档与 KDoc 同改）。
 */
@Service
@Suppress("LongParameterList") // 五端口实现单类构造注入（§2.4.5 不建手工装配——端口面固有的宽注入形）
class WorkforceApiImpl(
    private val orgRepo: OrgUnitRepository,
    private val crewTreeRepo: CrewTreeRepository,
    private val personRepo: PersonRepository,
    private val roleRepo: RoleRepository,
    private val proxyRepo: ProxyRepository,
    private val workloadRead: WorkloadReadService,
    private val personService: dev.yidafu.kortex.workforce.org.core.PersonService,
) : OrgQueryApi,
    PersonProfileApi,
    PersonSearchApi,
    ProxyApi,
    ActorResolutionService {
    // ------------------------------------------------------------ OrgQueryApi（分派 ORG/CREW + TargetExpander + DeptResolver 消费面）

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun getOrg(orgId: Long): OrgUnitView? = orgRepo.findById(orgId)?.toView()

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun getOrgByKey(orgKey: String): OrgUnitView? = orgRepo.findByKey(orgKey)?.toView()

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun listChildren(
        parentId: Long?,
        includeDisabled: Boolean,
    ): List<OrgUnitView> = orgRepo.findChildren(parentId, includeDisabled).map { it.toView() }

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun listSubtree(
        orgKey: String,
        includeDisabled: Boolean,
    ): List<OrgUnitView> {
        val root = orgRepo.findByKey(orgKey) ?: return emptyList()
        return orgRepo.findSubtree(root.path, includeDisabled).map { it.toView() }
    }

    /** 沿 parent_id 上溯 ≤64 层首个 COMPANY（断链/越界 → null——DISPATCH_CENTER 兜底级降级语义） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun resolveCompany(orgId: Long): OrgUnitView? {
        var current = orgRepo.findById(orgId) ?: return null
        var depth = 0
        while (depth < MAX_ORG_CHAIN_DEPTH) {
            if (current.orgType == DomainOrgType.COMPANY) return current.toView()
            val parentId = current.parentId ?: return null
            current = orgRepo.findById(parentId) ?: return null
            depth++
        }
        return null
    }

    /** 班组当前兼职成员（rel_type=CONCURRENT；成员变更即时生效——无缓存缺位期恒真源） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun listCrewMembers(crewOrgId: Long): List<PersonSummaryView> =
        personsOf(personRepo.listByOrg(crewOrgId).filter { it.relType == PersonOrgRelType.CONCURRENT }.map { it.personId })

    /** 组织挂靠成员（主属 ∪ 兼职任一命中；RESIGNED 排除在收口处） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun listOrgMembers(orgId: Long): List<PersonSummaryView> = personsOf(personRepo.listByOrg(orgId).map { it.personId })

    /** 组织挂靠成员批量版（多组织一次 IN 取全，同人多重挂靠去重；RESIGNED 排除——无 N+1） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun listOrgMembersByOrgIds(orgIds: Collection<Long>): List<PersonSummaryView> =
        personsOf(personRepo.listByOrgIn(orgIds).map { it.personId }.distinct())

    /** 按班组树取班组集（D17）：停用树返回空集即「整树退出分派候选」；includeDisabled 含停用（管理面用） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun listByCrewTree(
        treeKey: String,
        includeDisabled: Boolean,
    ): List<OrgUnitView> {
        if (!includeDisabled) {
            val tree = crewTreeRepo.findByKey(treeKey) ?: return emptyList()
            if (tree.status != DomainOrgStatus.ENABLED) return emptyList()
        }
        return orgRepo.findCrewsByTree(treeKey, includeDisabled).map { it.toView() }
    }

    // ------------------------------------------------------------ PersonProfileApi（ACTIVE/SKILL/ROLE 分派器 + OrgSuperiorResolver 消费面）

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun byUsername(username: String): PersonProfileView? = personRepo.findByUsername(username)?.let { singleProfile(it.id) }

    /** 批量画像（组织/角色/技能/区域一次聚合）；moment 携带时附当班 + 负载——排班缺位期 onDuty=null（不落假值） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun batchProfile(
        personIds: List<Long>,
        moment: Instant?,
    ): List<PersonProfileView> {
        val profiles = personService.profiles(personIds)
        if (moment == null) return profiles.map { it.toView(onDuty = null, workload = null) }
        val workloads = workloadRead.snapshots(personIds)
        return profiles.map { it.toView(onDuty = null, workload = workloads[it.personId]) }
    }

    /** 角色键 → 人员摘要（ROLE 分派器圈人；角色停用即排除，RESIGNED 排除） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun listByRoleKey(roleKey: String): List<PersonSummaryView> {
        val role = roleRepo.findByKey(roleKey) ?: return emptyList()
        if (role.status != DomainOrgStatus.ENABLED) return emptyList()
        return personsOf(personRepo.listRoleLinksByRole(role.id).map { it.personId })
    }

    /** username 批量反查摘要（分派管道 username→id 批转前置；不存在用户名不出现于结果） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun batchByUsername(usernames: Collection<String>): List<PersonSummaryView> =
        personRepo
            .findByUsernames(usernames)
            .filter { it.status != DomainPersonStatus.RESIGNED }
            .map { it.toSummary() }

    // ------------------------------------------------------------ PersonSearchApi（表单运行态选人/执行人候选取数面）

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun searchByName(
        keyword: String,
        page: Int,
        size: Int,
    ): PersonSearchPageView {
        val (rows, total) = personRepo.pageByNameContains(keyword, page, size)
        return PersonSearchPageView(items = rows.map { it.toSearchItem() }, total = total)
    }

    // ------------------------------------------------------------ ProxyApi（ActiveSafetyNet LEAVE 档消费面）

    /** [at] 时刻生效的唯一代理（'[)' 区间命中；代理人 RESIGNED → null——不二次替换，§2.4.8⑧） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun findActiveProxy(
        personId: Long,
        at: Instant,
    ): PersonSummaryView? {
        val atTime = OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(at.toEpochMilliseconds()), ZoneOffset.UTC)
        val row = proxyRepo.listByPerson(personId).firstOrNull { coversInterval(it.startAt, it.endAt, atTime) } ?: return null
        val proxy = personRepo.findById(row.proxyPersonId) ?: return null
        if (proxy.status == DomainPersonStatus.RESIGNED) return null
        return proxy.toSummary()
    }

    // ------------------------------------------------------------ ActorResolutionService（kortex-common actor 拦截器消费面，§2.6）

    /** 双标识解析（username 优先 → person_id 回落——纯数字 username 防错人 U2-6；出口恒 username D23） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun resolve(actorId: String): ActorResolution {
        val person = personRepo.findByUsername(actorId) ?: actorId.toLongOrNull()?.let { personRepo.findById(it) }
        // 回落命中了纯数字 username 他人行 = U2-6 防错人反面——username 面恒优先，仅双面皆未命中才 NotFound
        return when {
            person == null -> ActorResolution.NotFound
            person.status == DomainPersonStatus.RESIGNED -> ActorResolution.Resigned
            else -> ActorResolution.ResolvedActor(resolvedSnapshot(person))
        }
    }

    // ------------------------------------------------------------ 内部

    /** 规范快照组装（username 规范键出口 + 主属 org_key；roles = 平台身份组装位恒缺省——D24 §7-2 后置） */
    private fun resolvedSnapshot(
        person: dev.yidafu.kortex.workforce.org.domain.table.PersonRow,
    ): dev.yidafu.kortex.common.actor.ActorSnapshot {
        val primaryOrgId = personRepo.listOrgRelations(person.id).firstOrNull { it.relType == PersonOrgRelType.PRIMARY }?.orgId
        val orgKey = primaryOrgId?.let { orgRepo.findById(it)?.orgKey }
        return dev.yidafu.kortex.common.actor.ActorSnapshot(
            username = person.username,
            personId = person.id.toString(),
            name = person.name,
            orgId = orgKey,
        )
    }

    /** 成员面收口：id 批查 + RESIGNED 排除（声明键不存在 = 空结果参与组合——兜底链语义） */
    private fun personsOf(personIds: List<Long>): List<PersonSummaryView> =
        personRepo
            .findByIds(personIds)
            .filter { it.status != DomainPersonStatus.RESIGNED }
            .map { it.toSummary() }

    private fun singleProfile(personId: Long): PersonProfileView =
        personService.profiles(listOf(personId)).first().toView(onDuty = null, workload = null)

    private fun OrgUnitRow.toView(): OrgUnitView =
        OrgUnitView(
            orgId = id,
            orgKey = orgKey,
            name = name,
            orgType = OrgType.valueOf(orgType.name),
            parentId = parentId,
            path = path,
            status = OrgStatus.valueOf(status.name),
            leaderId = leaderId,
            crewTreeKey = crewTreeKey,
            crewParentId = crewParentId,
            sortOrder = sortOrder,
            versionNo = versionNo,
            dispatchCenterActor = dispatchCenterActor,
        )

    private fun DomainProfileView.toView(
        onDuty: Boolean?,
        workload: dev.yidafu.kortex.workforce.api.WorkloadSnapshotView?,
    ): PersonProfileView =
        PersonProfileView(
            personId = personId,
            username = username,
            name = name,
            status = PersonStatus.valueOf(status.name),
            employeeNo = employeeNo,
            primaryOrgId = primaryOrgId,
            concurrentOrgIds = concurrentOrgIds,
            roleIds = roleIds,
            roleKeys = roleKeys,
            skills = skills.map { PersonSkillView(skillKey = it.skillKey, level = it.level) },
            homeRegionKey = homeRegionKey,
            serviceRegionKeys = serviceRegionKeys,
            onDuty = onDuty,
            workload = workload,
        )

    private fun dev.yidafu.kortex.workforce.org.domain.table.PersonRow.toSummary() =
        PersonSummaryView(personId = id, username = username, name = name, status = PersonStatus.valueOf(status.name))

    private fun dev.yidafu.kortex.workforce.org.domain.table.PersonRow.toSearchItem() =
        PersonSearchItemView(username = username, name = name, status = PersonStatus.valueOf(status.name))

    companion object {
        /** 上溯深度防御上界（数据侧成环已被层级矩阵拦截；§2.4.8③） */
        const val MAX_ORG_CHAIN_DEPTH = 64

        /** '[)' 区间命中判定（end null = 长期——infinity 上界口径；findActiveProxy 读面语义锚 §2.4.8⑧） */
        internal fun coversInterval(
            startAt: OffsetDateTime,
            endAt: OffsetDateTime?,
            at: OffsetDateTime,
        ): Boolean = !startAt.isAfter(at) && (endAt == null || at.isBefore(endAt))
    }
}
