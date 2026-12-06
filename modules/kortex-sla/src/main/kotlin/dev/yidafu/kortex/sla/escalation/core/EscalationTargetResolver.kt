package dev.yidafu.kortex.sla.escalation.core

import dev.yidafu.kortex.sla.policy.domain.table.EscalationTargetSpec
import dev.yidafu.kortex.workforce.api.OrgQueryApi
import dev.yidafu.kortex.workforce.api.OrgUnitView
import dev.yidafu.kortex.workforce.api.PersonProfileApi
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component

/*
 * 升级链档位目标解析（D27 目标五型，§2.5.7-⑩；域内自持实现——与分派域 OrgSuperiorResolver
 * 同算法不同实例，域间零依赖代价 §6-10；workforce 端口缺位 = 空目标降级）：
 * - ROLE：角色键 → 人员集（PersonProfileApi.listByRoleKey，离职排除）
 * - ORG：组织键 → 组内挂靠成员（OrgQueryApi.listOrgMembers，主属 ∪ 兼职）
 * - SUPERVISOR：上级链第 N 级（相对 [subject]——发起人或当前处理人）：主体主属组织负责人起，
 *   负责人 = 本人则上溯一级（防自批，M06 关系型分派器同口径），N 级沿行政父链逐级取负责人、
 *   空位继续上溯至根
 * - REGION_DISPATCH_CENTER：ref = 区域调度中心组织键 → dispatch_center_actor
 *   （区域键→组织映射契约未开放，管理面经组织直接登记——tech M08 §4.14 口径，CODE_STATUS 挂账）
 * - COMPANY_DISPATCH_CENTER：主体归属公司（resolveCompany）→ dispatch_center_actor，ref 显式组织键可覆盖
 *
 * 契约缺席/解析空 → 空集（调用方按档位降级：提醒类空目标 = 仅留痕，转派类走兜底语义）。
 * 解析仅 TARGETED_ACTIONS 付费读契约，其余动作免解析（§2.5.3）。
 */
@Component
class EscalationTargetResolver(
    private val orgQueryApi: ObjectProvider<OrgQueryApi>,
    private val personProfileApi: ObjectProvider<PersonProfileApi>,
) {
    private val log = LoggerFactory.getLogger(EscalationTargetResolver::class.java)

    fun resolve(
        target: EscalationTargetSpec,
        subject: String?,
    ): List<String> =
        runCatching { doResolve(target, subject) }
            .onFailure { log.warn("升级链目标解析失败（空目标降级）target={} ref={}", target.type, target.ref, it) }
            .getOrDefault(emptyList())
            .distinct()

    @Suppress("ReturnCount") // 分支守卫式解析（TaskLifecycleGuard 同款口径——每型一早退）
    private fun doResolve(
        target: EscalationTargetSpec,
        subject: String?,
    ): List<String> {
        val orgs = orgQueryApi.ifAvailable ?: return emptyList()
        val persons = personProfileApi.ifAvailable ?: return emptyList()
        return when (target.type) {
            dev.yidafu.kortex.sla.policy.domain.table.TargetType.ROLE -> {
                persons.listByRoleKey(target.ref ?: return emptyList()).map { it.username }
            }

            dev.yidafu.kortex.sla.policy.domain.table.TargetType.ORG -> {
                val org = orgs.getOrgByKey(target.ref ?: return emptyList()) ?: return emptyList()
                orgs.listOrgMembers(org.orgId).map { it.username }
            }

            dev.yidafu.kortex.sla.policy.domain.table.TargetType.SUPERVISOR -> {
                listOfNotNull(superiorOf(subject, target.level ?: 1, persons, orgs))
            }

            dev.yidafu.kortex.sla.policy.domain.table.TargetType.REGION_DISPATCH_CENTER -> {
                centerOf(orgs, persons, orgs.getOrgByKey(target.ref ?: return emptyList())?.orgId)
            }

            dev.yidafu.kortex.sla.policy.domain.table.TargetType.COMPANY_DISPATCH_CENTER -> {
                val overrideOrg = target.ref?.let { orgs.getOrgByKey(it) }
                val orgId =
                    overrideOrg?.orgId
                        ?: subject
                            ?.let { persons.byUsername(it)?.primaryOrgId }
                            ?.let { orgs.resolveCompany(it)?.orgId }
                centerOf(orgs, persons, orgId)
            }
        }
    }

    /**
     * 上级链第 N 级（行政父链组织负责人）：level1 = 主属组织负责人（负责人 = 本人 → 上溯一级防自批）；
     * level N 沿父链上溯 N-1 级取目标组织负责人；目标组织未设负责人继续上溯至根，无解 = 空。
     */
    @Suppress("ReturnCount") // 上溯链逐级守卫（同上）
    private fun superiorOf(
        subject: String?,
        level: Int,
        persons: PersonProfileApi,
        orgs: OrgQueryApi,
    ): String? {
        if (subject.isNullOrBlank()) return null
        val profile = persons.byUsername(subject) ?: return null
        var targetOrg: OrgUnitView? = profile.primaryOrgId?.let { orgs.getOrg(it) } ?: return null
        var hops = level - 1
        while (hops > 0) {
            val parentId = targetOrg?.parentId ?: break
            targetOrg = orgs.getOrg(parentId) ?: return null
            hops -= 1
        }
        while (true) {
            val current = targetOrg ?: break
            val leader = current.leaderId?.let { persons.batchProfile(listOf(it)).firstOrNull() }
            if (leader != null && leader.username != subject) return leader.username
            targetOrg = current.parentId?.let { orgs.getOrg(it) }
        }
        return null
    }

    /** 调度中心账号（组织 dispatch_center_actor 缺位回退组织负责人——通知触达不空，§2.5.7-⑩） */
    private fun centerOf(
        orgs: OrgQueryApi,
        persons: PersonProfileApi,
        orgId: Long?,
    ): List<String> {
        if (orgId == null) return emptyList()
        val org = orgs.getOrg(orgId) ?: return emptyList()
        org.dispatchCenterActor?.takeIf { it.isNotBlank() }?.let { return listOf(it) }
        return org.leaderId
            ?.let { persons.batchProfile(listOf(it)).firstOrNull()?.username }
            ?.let { listOf(it) }
            .orEmpty()
    }
}
