package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.OrgQueryApi
import dev.yidafu.kortex.dispatch.api.OrgUnitView
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.PersonStatus
import org.springframework.stereotype.Component

/*
 * 关系型共享基元（§2.4.3 共享基元表）：主体主属组织负责人；负责人 = 本人上溯一级
 * （防自批，M-3 办理人解析器同口径——本人即负责人时再上溯父组织）；无主属组织/未设
 * 负责人/画像缺失 → null = 空结果参与组合 → 兜底链。32 层上溯上限防环。
 */

@Component
class OrgSuperiorResolver(
    private val personProfileApi: PersonProfileApi,
    private val orgQueryApi: OrgQueryApi,
) {
    /** 主体直属上级（主属组织负责人；自批防御 = 本人任负责人时取父组织负责人） */
    fun resolveSuperior(username: String): String? {
        val profile = personProfileApi.byUsername(username) ?: return null
        if (profile.status == PersonStatus.RESIGNED) return null
        val orgKey = profile.primaryOrgKey ?: return null
        if (orgKey.isEmpty()) return null
        return walkForSuperior(username, orgKey)
    }

    /** 沿组织树上溯找首个非本人负责人（32 层防环；无命中 = null 进兜底） */
    private fun walkForSuperior(
        username: String,
        startingOrgKey: String,
    ): String? {
        var orgKey: String = startingOrgKey
        var walked = 0
        while (walked < ORG_WALK_LIMIT) {
            val org: OrgUnitView = orgQueryApi.getOrgByKey(orgKey) ?: return null
            val leader = org.leaderUsername
            if (leader != null && leader != username) return leader
            orgKey = org.parentKey ?: return null
            walked++
        }
        return null
    }

    companion object {
        const val ORG_WALK_LIMIT = 32
    }
}

/*
 * 多态目标展开（TargetExpander.kt:16-96）：组织/班组目标按角色分工——组内挂靠成员 =
 * 处置人（HANDLER/CC）、直系负责人 = 主管（REVIEWER；未配置 → 该角色候选空进兜底）；
 * 角色目标 = 展开成员；人员目标 = 本人。映射语义见 §2.3.6 目标解析段。
 */
@Component
class TargetExpander(
    private val orgQueryApi: OrgQueryApi,
    private val personProfileApi: PersonProfileApi,
) {
    /** 目标类型展开器表驱动（when-on-String 哈希合成臂不可覆盖——表查找替之） */
    private val expanders: Map<String, (String, DispatchRole) -> List<String>> =
        mapOf(
            "ORG" to ::expandOrgLike,
            "CREW" to ::expandOrgLike,
            "ROLE" to ::expandRole,
            "PERSON" to { targetKey, _ -> listOf(targetKey) },
        )

    /** 映射目标展开（region-mapping / GRID 生成通道消费；角色分工按 role 分叉） */
    fun expand(
        targetType: String,
        targetKey: String,
        role: DispatchRole,
    ): List<String> = expanders[targetType]?.invoke(targetKey, role).orEmpty()

    /** 角色目标展开（主管面未承载——负责人经组织规则承载，REVIEWER 空候选进兜底） */
    private fun expandRole(
        targetKey: String,
        role: DispatchRole,
    ): List<String> =
        if (role == DispatchRole.REVIEWER) {
            emptyList()
        } else {
            personProfileApi.listByRoleKey(targetKey).map { it.username }
        }

    /** 组织/班组目标：处置人 = 挂靠成员（离职排除）；主管 = 直系负责人（未配置/离职 → 候选空进兜底） */
    private fun expandOrgLike(
        orgKey: String,
        role: DispatchRole,
    ): List<String> {
        val org: OrgUnitView = orgQueryApi.getOrgByKey(orgKey) ?: return emptyList()
        if (role == DispatchRole.REVIEWER) {
            val leader = org.leaderUsername ?: return emptyList()
            val profile = personProfileApi.byUsername(leader) ?: return emptyList()
            return if (profile.status == PersonStatus.RESIGNED) emptyList() else listOf(profile.username)
        }
        return orgQueryApi.listOrgMembers(orgKey).map { it.username }
    }
}
