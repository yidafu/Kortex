package dev.yidafu.kortex.workforce.org.web.mapper

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.workforce.api.model.CrewOrgUnit
import dev.yidafu.kortex.workforce.api.model.CrewTree
import dev.yidafu.kortex.workforce.api.model.CrewTreeCreate
import dev.yidafu.kortex.workforce.api.model.CrewTreeUpdate
import dev.yidafu.kortex.workforce.api.model.CrewTreeWithCount
import dev.yidafu.kortex.workforce.api.model.OrgBlockingItems
import dev.yidafu.kortex.workforce.api.model.OrgBlockingItemsEnabledSubOrgsInner
import dev.yidafu.kortex.workforce.api.model.OrgBlockingItemsPersonsInner
import dev.yidafu.kortex.workforce.api.model.OrgStatus
import dev.yidafu.kortex.workforce.api.model.OrgType
import dev.yidafu.kortex.workforce.api.model.OrgUnit
import dev.yidafu.kortex.workforce.api.model.OrgUnitUpsert
import dev.yidafu.kortex.workforce.api.model.Person
import dev.yidafu.kortex.workforce.api.model.PersonDetail
import dev.yidafu.kortex.workforce.api.model.PersonOrgRelType
import dev.yidafu.kortex.workforce.api.model.PersonOrgRelation
import dev.yidafu.kortex.workforce.api.model.PersonProfile
import dev.yidafu.kortex.workforce.api.model.PersonProfileList
import dev.yidafu.kortex.workforce.api.model.PersonSkill
import dev.yidafu.kortex.workforce.api.model.PersonStatus
import dev.yidafu.kortex.workforce.api.model.PersonUpsert
import dev.yidafu.kortex.workforce.api.model.ProxyConfig
import dev.yidafu.kortex.workforce.api.model.ProxyUpsert
import dev.yidafu.kortex.workforce.api.model.Role
import dev.yidafu.kortex.workforce.api.model.RoleReference
import dev.yidafu.kortex.workforce.api.model.RoleReferences
import dev.yidafu.kortex.workforce.api.model.RoleUpsert
import dev.yidafu.kortex.workforce.api.model.SkillKeyCatalogItem
import dev.yidafu.kortex.workforce.org.core.CreateCrewTreeCommand
import dev.yidafu.kortex.workforce.org.core.CreateOrgCommand
import dev.yidafu.kortex.workforce.org.core.CreatePersonCommand
import dev.yidafu.kortex.workforce.org.core.CreateRoleCommand as DomainCreateRoleCommand
import dev.yidafu.kortex.workforce.org.core.CrewOrgUnitView
import dev.yidafu.kortex.workforce.org.core.CrewTreeWithCount as DomainCrewTreeWithCount
import dev.yidafu.kortex.workforce.org.core.OrgBlockingItems as DomainOrgBlockingItems
import dev.yidafu.kortex.workforce.org.core.PersonDetail as DomainPersonDetail
import dev.yidafu.kortex.workforce.org.core.PersonProfileView
import dev.yidafu.kortex.workforce.org.core.ProxyUpsertCommand
import dev.yidafu.kortex.workforce.org.core.RoleReferencesView as DomainRoleReferencesView
import dev.yidafu.kortex.workforce.org.core.UpdateCrewTreeCommand
import dev.yidafu.kortex.workforce.org.core.UpdateOrgCommand
import dev.yidafu.kortex.workforce.org.core.UpdatePersonCommand
import dev.yidafu.kortex.workforce.org.core.UpdateRoleCommand as DomainUpdateRoleCommand
import dev.yidafu.kortex.workforce.org.domain.table.CrewTreeRow
import dev.yidafu.kortex.workforce.org.domain.table.OrgStatus as DomainOrgStatus
import dev.yidafu.kortex.workforce.org.domain.table.OrgType as DomainOrgType
import dev.yidafu.kortex.workforce.org.domain.table.OrgUnitRow
import dev.yidafu.kortex.workforce.org.domain.table.PersonOrgRelType as DomainPersonOrgRelType
import dev.yidafu.kortex.workforce.org.domain.table.PersonRow
import dev.yidafu.kortex.workforce.org.domain.table.PersonStatus as DomainPersonStatus
import dev.yidafu.kortex.workforce.org.domain.table.ProxyConfigRow
import dev.yidafu.kortex.workforce.org.domain.table.RoleRow
import dev.yidafu.kortex.workforce.org.domain.table.SkillKeyUsageRow
import java.time.Instant as JavaInstant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonElement

/*
 * web 层映射收口（org 子域：组织树/班组树/人员/画像——W1/W2 面；角色/代理/负载 mapper 随 W3/W4 批）：
 * 领域行/命令 ↔ 生成契约模型（dev.yidafu.kortex.workforce.api.model，别名承 Mdl/Wire 口径，规则 6）。
 * controller 只做协议适配，业务语义（命令、错误码、事务边界）留在 core。
 */

// ---------- 枚举互转（生成模型枚举与域内枚举同值集，按 name 对映） ----------

internal fun DomainOrgType.toWire(): OrgType = OrgType.valueOf(name)

internal fun OrgType.toDomain(): DomainOrgType = DomainOrgType.valueOf(name)

internal fun DomainOrgStatus.toWire(): OrgStatus = OrgStatus.valueOf(name)

internal fun OrgStatus.toDomain(): DomainOrgStatus = DomainOrgStatus.valueOf(name)

internal fun DomainPersonStatus.toWire(): PersonStatus = PersonStatus.valueOf(name)

internal fun PersonStatus.toDomain(): DomainPersonStatus = DomainPersonStatus.valueOf(name)

internal fun DomainPersonOrgRelType.toWire(): PersonOrgRelType = PersonOrgRelType.valueOf(name)

internal fun PersonOrgRelType.toDomain(): DomainPersonOrgRelType = DomainPersonOrgRelType.valueOf(name)

// ---------- 组织 ----------

/** leaderName 读侧装配（namesByIds 批查）：缺省 null = leaderId 空或悬空查无此人 */
internal fun OrgUnitRow.toWire(leaderName: String? = null): OrgUnit =
    OrgUnit(
        id = id,
        orgKey = orgKey,
        name = name,
        orgType = orgType.toWire(),
        parentId = parentId,
        path = path,
        crewTreeKey = crewTreeKey,
        crewParentId = crewParentId,
        sortOrder = sortOrder,
        status = status.toWire(),
        dispatchCenterActor = dispatchCenterActor,
        departureHandoverPolicy = departureHandoverPolicy,
        leaderId = leaderId,
        leaderName = leaderName,
        crewGroupRosterEnabled = crewGroupRosterEnabled,
        versionNo = versionNo,
    )

internal fun OrgUnitUpsert.toCreateCommand(): CreateOrgCommand =
    CreateOrgCommand(
        orgKey = orgKey,
        name = name,
        orgType = orgType.toDomain(),
        parentId = parentId,
        crewTreeKey = crewTreeKey,
        crewParentId = crewParentId,
        sortOrder = sortOrder ?: 0,
        dispatchCenterActor = dispatchCenterActor,
        departureHandoverPolicy = departureHandoverPolicy ?: "PROMPT_MANUAL",
        leaderId = leaderId,
        crewGroupRosterEnabled = crewGroupRosterEnabled ?: true,
    )

internal fun OrgUnitUpsert.toUpdateCommand(version: Long): UpdateOrgCommand =
    UpdateOrgCommand(
        name = name,
        orgType = orgType.toDomain(),
        parentId = parentId,
        crewTreeKey = crewTreeKey,
        crewParentId = crewParentId,
        sortOrder = sortOrder ?: 0,
        dispatchCenterActor = dispatchCenterActor,
        departureHandoverPolicy = departureHandoverPolicy ?: "PROMPT_MANUAL",
        leaderId = leaderId,
        crewGroupRosterEnabled = crewGroupRosterEnabled ?: true,
        version = version,
    )

internal fun DomainOrgBlockingItems.toWire(): OrgBlockingItems =
    OrgBlockingItems(
        persons =
            persons.map {
                OrgBlockingItemsPersonsInner(
                    personId = it.personId,
                    username = it.username,
                    name = it.name,
                    status = it.status.name,
                )
            },
        enabledSubOrgs =
            enabledSubOrgs.map {
                OrgBlockingItemsEnabledSubOrgsInner(
                    orgId = it.orgId,
                    orgKey = it.orgKey,
                    name = it.name,
                    orgType = it.orgType.name,
                )
            },
    )

// ---------- 班组树 ----------

internal fun CrewTreeRow.toWire(): CrewTree =
    CrewTree(
        id = id,
        treeKey = treeKey,
        name = name,
        description = description,
        status = status.toWire(),
        versionNo = versionNo,
    )

internal fun CrewTreeCreate.toCommand(): CreateCrewTreeCommand = CreateCrewTreeCommand(treeKey, name, description)

internal fun CrewTreeUpdate.toCommand(): UpdateCrewTreeCommand = UpdateCrewTreeCommand(name, description, version)

internal fun DomainCrewTreeWithCount.toWire(): CrewTreeWithCount = CrewTreeWithCount(tree = tree.toWire(), crewCount = crewCount)

internal fun CrewOrgUnitView.toWire(leaderName: String? = null): CrewOrgUnit =
    CrewOrgUnit(
        orgId = orgId,
        orgKey = orgKey,
        name = name,
        orgType = orgType.toWire(),
        parentId = parentId,
        path = path,
        status = status.toWire(),
        leaderId = leaderId,
        leaderName = leaderName,
        crewTreeKey = crewTreeKey,
        crewParentId = crewParentId,
        sortOrder = sortOrder,
        versionNo = versionNo,
    )

// ---------- 人员 ----------

internal fun PersonRow.toWire(): Person =
    Person(
        id = id,
        username = username,
        employeeNo = employeeNo,
        name = name,
        status = status.toWire(),
        superiorId = superiorId,
        homeRegionKey = homeRegionKey,
        serviceRegionKeys = serviceRegionKeys?.values.orEmpty(),
        mobile = mobile,
        email = email,
        extJson = extJson?.toString(),
        versionNo = versionNo,
    )

/** extJson wire→domain：JSON 文本 → JsonElement（非法 JSON 由 parseToJsonElement 抛错 → 400 兜底） */
internal fun String?.toExtJson(): JsonElement? = this?.let { KJson.default.parseToJsonElement(it) }

internal fun PersonUpsert.toCreateCommand(): CreatePersonCommand =
    CreatePersonCommand(
        username = username,
        employeeNo = employeeNo,
        name = name,
        superiorId = superiorId,
        homeRegionKey = homeRegionKey,
        serviceRegionKeys = serviceRegionKeys.orEmpty(),
        mobile = mobile,
        email = email,
        extJson = extJson.toExtJson(),
    )

internal fun PersonUpsert.toUpdateCommand(version: Long): UpdatePersonCommand =
    UpdatePersonCommand(
        employeeNo = employeeNo,
        name = name,
        superiorId = superiorId,
        homeRegionKey = homeRegionKey,
        serviceRegionKeys = serviceRegionKeys.orEmpty(),
        mobile = mobile,
        email = email,
        extJson = extJson.toExtJson(),
        version = version,
    )

internal fun DomainPersonDetail.toWire(): PersonDetail =
    PersonDetail(
        person = person.toWire(),
        orgRelations =
            orgRelations.map {
                PersonOrgRelation(
                    id = it.id,
                    personId = it.personId,
                    orgId = it.orgId,
                    relType = it.relType.toWire(),
                )
            },
        orgs = orgs.map { it.toWire() },
        roleIds = roleIds,
        skills = skills.map { PersonSkill(skillKey = it.skillKey, level = it.level) },
        proxies = proxies.map { it.toWire() },
    )

internal fun PersonProfileView.toWire(): PersonProfile =
    PersonProfile(
        personId = personId,
        username = username,
        name = name,
        status = status.toWire(),
        employeeNo = employeeNo,
        primaryOrgId = primaryOrgId,
        concurrentOrgIds = concurrentOrgIds,
        roleIds = roleIds,
        roleKeys = roleKeys,
        roleNames = roleNames,
        skills = skills.map { PersonSkill(skillKey = it.skillKey, level = it.level) },
        homeRegionKey = homeRegionKey,
        serviceRegionKeys = serviceRegionKeys,
        onDuty = null,
        workload = null,
    )

internal fun List<PersonProfileView>.toProfileList(): PersonProfileList = PersonProfileList(profiles = map { it.toWire() })

internal fun SkillKeyUsageRow.toWire(): SkillKeyCatalogItem = SkillKeyCatalogItem(skillKey = skillKey, personCount = personCount)

// ---------- 角色 / 代理（W3 面 mapper 收口——org 子域单文件收口既定；负载投影在 workload/web/mapper） ----------

/** kotlinx.datetime.Instant → java.time OffsetDateTime（UTC 轴；契约时间载体换轨换算单点） */
internal fun Instant.toOffsetDateTime(): OffsetDateTime =
    OffsetDateTime.ofInstant(JavaInstant.ofEpochMilli(toEpochMilliseconds()), ZoneOffset.UTC)

/** java.time OffsetDateTime → kotlinx.datetime.Instant（UTC 轴；同上反向） */
internal fun OffsetDateTime.toKotlinInstant(): Instant = Instant.fromEpochMilliseconds(toInstant().toEpochMilli())

internal fun RoleRow.toWire(): Role =
    Role(
        id = id,
        roleKey = roleKey,
        name = name,
        description = description,
        status = status.toWire(),
    )

internal fun DomainRoleReferencesView.toWire(): RoleReferences =
    RoleReferences(references = references.map { RoleReference(domain = it.domain, type = it.type, key = it.key, name = it.name) })

internal fun RoleUpsert.toCreateCommand(): DomainCreateRoleCommand =
    DomainCreateRoleCommand(roleKey = roleKey, name = name, description = description)

internal fun RoleUpsert.toUpdateCommand(): DomainUpdateRoleCommand =
    DomainUpdateRoleCommand(name = name, description = description, status = status?.toDomain())

internal fun ProxyUpsert.toCommand(): ProxyUpsertCommand =
    ProxyUpsertCommand(
        proxyPersonId = proxyPersonId,
        startAt = startAt.toOffsetDateTime(),
        endAt = endAt?.toOffsetDateTime(),
        reason = reason,
    )

internal fun ProxyConfigRow.toWire(): ProxyConfig =
    ProxyConfig(
        id = id,
        personId = personId,
        proxyPersonId = proxyPersonId,
        startAt = startAt.toKotlinInstant(),
        endAt = endAt?.toKotlinInstant(),
        reason = reason,
    )
