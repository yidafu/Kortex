package dev.yidafu.kortex.sla.escalation.core

import dev.yidafu.kortex.sla.policy.domain.table.EscalationTargetSpec
import dev.yidafu.kortex.sla.policy.domain.table.RelativeTo
import dev.yidafu.kortex.sla.policy.domain.table.TargetType
import dev.yidafu.kortex.workforce.api.OrgQueryApi
import dev.yidafu.kortex.workforce.api.OrgStatus
import dev.yidafu.kortex.workforce.api.OrgType
import dev.yidafu.kortex.workforce.api.OrgUnitView
import dev.yidafu.kortex.workforce.api.PersonProfileApi
import dev.yidafu.kortex.workforce.api.PersonProfileView
import dev.yidafu.kortex.workforce.api.PersonStatus
import dev.yidafu.kortex.workforce.api.PersonSummaryView
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.time.Instant
import org.springframework.beans.factory.ObjectProvider

/*
 * 升级目标解析五型矩阵（S4 单测行——workforce fake 注入；SUPERVISOR 防自批上溯 /
 * 空位续上溯至根 / 无解空；调度中心 dispatch_center_actor 缺位回退组织负责人）。
 */
class EscalationTargetResolverTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun person(
            id: Long,
            username: String,
            primaryOrgId: Long? = null,
        ) = PersonProfileView(
            personId = id,
            username = username,
            name = username,
            status = PersonStatus.ACTIVE,
            primaryOrgId = primaryOrgId,
        )

        fun org(
            id: Long,
            key: String,
            parent: Long?,
            leader: Long? = null,
            dispatch: String? = null,
            type: OrgType = OrgType.DEPT,
        ) = OrgUnitView(
            orgId = id,
            orgKey = key,
            name = key,
            orgType = type,
            parentId = parent,
            path = "/$id",
            status = OrgStatus.ENABLED,
            leaderId = leader,
            dispatchCenterActor = dispatch,
        )

        fun resolver(
            orgs: OrgQueryApi,
            persons: PersonProfileApi,
        ) = EscalationTargetResolver(FixedProvider(orgs), FixedProvider(persons))

        fun target(
            type: TargetType,
            ref: String? = null,
            level: Int? = null,
            relativeTo: RelativeTo? = null,
        ) = EscalationTargetSpec(type = type, ref = ref, level = level, relativeTo = relativeTo)

        // ============ 五型矩阵 ============

        test("ROLE——角色键成员集，解析空 = 空集降级") {
            val persons = FakePersons(mapOf("u1" to person(1, "u1")))
            persons.byRole["duty"] = listOf(PersonSummaryView(1, "u1", "u1", PersonStatus.ACTIVE))
            resolver(FakeOrgs(emptyMap()), persons).resolve(target(TargetType.ROLE, "duty"), null) shouldBe listOf("u1")
            resolver(FakeOrgs(emptyMap()), persons).resolve(target(TargetType.ROLE, "no-role"), null).shouldBeEmpty()
        }

        test("ORG——组织挂靠成员集") {
            val orgs = FakeOrgs(mapOf(10L to org(10, "dept-a", null, null)))
            orgs.members[10L] =
                listOf(PersonSummaryView(1, "u1", "u1", PersonStatus.ACTIVE), PersonSummaryView(2, "u2", "u2", PersonStatus.ACTIVE))
            resolver(orgs, FakePersons(emptyMap())).resolve(target(TargetType.ORG, "dept-a"), null) shouldBe listOf("u1", "u2")
        }

        test("SUPERVISOR——level1 主属组织负责人，负责人即本人上溯一级防自批") {
            // 部门 10 负责人 = u1 本人 → 上溯到部门 20 负责人 u2
            val orgs =
                FakeOrgs(
                    mapOf(
                        10L to org(10, "dept-a", 20, leader = 1),
                        20L to org(20, "dept-b", null, leader = 2),
                    ),
                )
            val persons =
                FakePersons(
                    mapOf(
                        "u1" to person(1, "u1", primaryOrgId = 10),
                        "u2" to person(2, "u2", primaryOrgId = 20),
                    ),
                )
            resolver(orgs, persons).resolve(
                target(TargetType.SUPERVISOR, level = 1, relativeTo = RelativeTo.INITIATOR),
                "u1",
            ) shouldBe listOf("u2")
        }

        test("SUPERVISOR——level N 沿父链上溯 N-1 级取负责人，空位续上溯至根，无解空") {
            // 部门 10（无负责人）→ 20（负责人 u2）→ 30（负责人 u3）
            val orgs =
                FakeOrgs(
                    mapOf(
                        10L to org(10, "dept-a", 20, leader = null),
                        20L to org(20, "dept-b", 30, leader = 2),
                        30L to org(30, "dept-c", null, leader = 3),
                    ),
                )
            val persons =
                FakePersons(
                    mapOf(
                        "u1" to person(1, "u1", primaryOrgId = 10),
                        "u2" to person(2, "u2", primaryOrgId = 20),
                        "u3" to person(3, "u3", primaryOrgId = 30),
                    ),
                )
            resolver(orgs, persons).resolve(target(TargetType.SUPERVISOR, level = 2), "u1") shouldBe listOf("u2")
            resolver(orgs, persons).resolve(target(TargetType.SUPERVISOR, level = 3), "u1") shouldBe listOf("u3")
            // level 4 超根：空位续上溯至根——根负责人兜底（u3）
            resolver(orgs, persons).resolve(target(TargetType.SUPERVISOR, level = 4), "u1") shouldBe listOf("u3")
            // 全链无负责人 = 无解空（空位续上溯至根仍空）
            val leaderless = FakeOrgs(mapOf(10L to org(10, "a", 20), 20L to org(20, "b", null)))
            resolver(leaderless, persons).resolve(target(TargetType.SUPERVISOR, level = 2), "u1").shouldBeEmpty()
        }

        test("调度中心——dispatch_center_actor 首选，缺位回退组织负责人；ref 显式组织键可覆盖") {
            val orgs =
                FakeOrgs(
                    mapOf(
                        10L to org(10, "region-a", null, leader = 2, dispatch = "center-1", type = OrgType.GROUP),
                        11L to org(11, "region-b", null, leader = 2, dispatch = null, type = OrgType.GROUP),
                    ),
                )
            val persons = FakePersons(mapOf("u1" to person(1, "u1", primaryOrgId = 11), "u2" to person(2, "u2", primaryOrgId = 11)))
            resolver(orgs, persons).resolve(
                target(TargetType.REGION_DISPATCH_CENTER, "region-a"),
                "u1",
            ) shouldBe listOf("center-1")
            // 缺位回退负责人
            resolver(orgs, persons).resolve(
                target(TargetType.REGION_DISPATCH_CENTER, "region-b"),
                "u1",
            ) shouldBe listOf("u2")
            // COMPANY——归属链 resolveCompany + ref 覆盖
            resolver(orgs, persons).resolve(
                target(TargetType.COMPANY_DISPATCH_CENTER, "region-a"),
                "u1",
            ) shouldBe listOf("center-1")
        }

        test("COMPANY_DISPATCH_CENTER——主体归属公司解析（ref 缺省主体链）") {
            val orgs =
                FakeOrgs(
                    mapOf(
                        10L to org(10, "dept-a", 50),
                        50L to org(50, "company", null, leader = 9, dispatch = "co-center", type = OrgType.COMPANY),
                    ),
                )
            val persons = FakePersons(mapOf("u1" to person(1, "u1", primaryOrgId = 10)))
            resolver(orgs, persons).resolve(
                target(TargetType.COMPANY_DISPATCH_CENTER),
                "u1",
            ) shouldBe listOf("co-center")
        }

        test("subject 缺席——SUPERVISOR 与 COMPANY 主体链空集降级") {
            val orgs = FakeOrgs(emptyMap())
            val persons = FakePersons(emptyMap())
            resolver(orgs, persons).resolve(target(TargetType.SUPERVISOR, level = 1), null).shouldBeEmpty()
        }
    })

// ============ workforce 域 fake（内存图） ============

private class FakeOrgs(
    val orgs: Map<Long, OrgUnitView>,
) : OrgQueryApi {
    override fun getOrg(orgId: Long): OrgUnitView? = orgs[orgId]

    override fun getOrgByKey(orgKey: String): OrgUnitView? = orgs.values.firstOrNull { it.orgKey == orgKey }

    override fun listChildren(
        parentId: Long?,
        includeDisabled: Boolean,
    ): List<OrgUnitView> = orgs.values.filter { it.parentId == parentId }

    override fun listSubtree(
        orgKey: String,
        includeDisabled: Boolean,
    ): List<OrgUnitView> = emptyList()

    override fun resolveCompany(orgId: Long): OrgUnitView? {
        var cur = orgs[orgId]
        var hops = 0
        while (cur != null && hops < 64) {
            if (cur.orgType == OrgType.COMPANY) return cur
            cur = cur.parentId?.let { orgs[it] }
            hops++
        }
        return null
    }

    override fun listCrewMembers(crewOrgId: Long): List<PersonSummaryView> = emptyList()

    override fun listOrgMembers(orgId: Long): List<PersonSummaryView> = members[orgId].orEmpty()

    override fun listOrgMembersByOrgIds(orgIds: Collection<Long>): List<PersonSummaryView> =
        orgIds.flatMap { members[it].orEmpty() }.distinctBy { it.username }

    override fun listByCrewTree(
        treeKey: String,
        includeDisabled: Boolean,
    ): List<OrgUnitView> = emptyList()

    val members: MutableMap<Long, List<PersonSummaryView>> = mutableMapOf()
}

private class FakePersons(
    val profiles: Map<String, PersonProfileView>,
) : PersonProfileApi {
    override fun byUsername(username: String): PersonProfileView? = profiles[username]

    override fun batchProfile(
        personIds: List<Long>,
        moment: Instant?,
    ): List<PersonProfileView> = profiles.values.filter { it.personId in personIds }

    override fun listByRoleKey(roleKey: String): List<PersonSummaryView> = byRole[roleKey].orEmpty()

    override fun batchByUsername(usernames: Collection<String>): List<PersonSummaryView> =
        profiles.values.filter { it.username in usernames }.map { PersonSummaryView(it.personId, it.username, it.name, it.status) }

    val byRole: MutableMap<String, List<PersonSummaryView>> = mutableMapOf()
}

/** 极简 ObjectProvider 桩（同 SlaCoreIT 形） */
private class FixedProvider<T : Any>(
    private val value: T,
) : ObjectProvider<T> {
    override fun getObject(): T = value

    override fun getIfAvailable(): T? = value

    override fun getIfUnique(): T? = value
}
