package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.DispatcherConfigSchemas
import dev.yidafu.kortex.dispatch.api.DispatcherKeyCatalogs
import dev.yidafu.kortex.dispatch.api.OrgQueryApi
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.RuleInputDataType
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import kotlinx.serialization.json.JsonObject
import org.springframework.stereotype.Component

/*
 * SKILL 分派器（§2.4.3——SkillDispatcher.kt:14-135 对齐）：skillKeys 必需技能任一命中；
 * 候选域 = orgKeys 子树成员 ∪ roleKeys 角色成员（技能不作全表扫描）；收窄 = 必需技能
 * 任一命中画像 skills 者保留；候选域均空 = 空结果；未声明 = 原样。
 */

@Component
class SkillDispatcher(
    private val orgQueryApi: OrgQueryApi,
    private val personProfileApi: PersonProfileApi,
) : AbstractAtomicDispatcher() {
    override val typeKey: String = BuiltinDispatcherKeys.SKILL
    override val title: String = "技能收窄（组织 ∪ 角色候选域）"
    override val supportedOps: Set<StepOp> = setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT)
    override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER, DispatchRole.REVIEWER, DispatchRole.CC)
    override val inputSchema: List<VarDecl> =
        listOf(
            VarDecl("skillKeys", "必需技能键集（任一命中）", RuleInputDataType.TEXT, required = false),
            VarDecl("orgKeys", "候选组织域", RuleInputDataType.ORG, required = false),
            VarDecl("roleKeys", "候选角色域", RuleInputDataType.TEXT, required = false),
        )
    override val configSchema: JsonObject =
        DispatcherConfigSchemas.objectSchema(
            "技能圈人",
            mapOf(
                "skillKeys" to DispatcherConfigSchemas.keySet("必需技能键集（任一命中）", DispatcherKeyCatalogs.SKILL),
                "orgKeys" to DispatcherConfigSchemas.keySet("候选组织域", DispatcherKeyCatalogs.ORG),
                "roleKeys" to DispatcherConfigSchemas.keySet("候选角色域", DispatcherKeyCatalogs.ROLE),
            ),
        )

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
        candidates: List<ScoredTarget>,
        op: StepOp,
    ): List<ScoredTarget> {
        val skillKeys = stringsConfig(ctx, config, "skillKeys")
        if (skillKeys.isEmpty()) return candidates.also { ctx.note("skill 未声明 skillKeys——原样") }
        return when (op) {
            StepOp.INTERSECT -> {
                candidates.filter { candidate ->
                    val profile = personProfileApi.byUsername(candidate.username)
                    profile != null && profile.skills.any { it in skillKeys }
                }
            }

            else -> {
                val domain =
                    buildList {
                        stringsConfig(ctx, config, "orgKeys").forEach { orgKey ->
                            orgQueryApi.listSubtreeOrgKeys(orgKey).forEach { sub ->
                                addAll(orgQueryApi.listOrgMembers(sub).map { it.username })
                            }
                        }
                        stringsConfig(ctx, config, "roleKeys").forEach { roleKey ->
                            addAll(personProfileApi.listByRoleKey(roleKey).map { it.username })
                        }
                    }.distinct()
                if (domain.isEmpty()) {
                    emptyList<ScoredTarget>().also { ctx.note("skill 候选域均空——空结果") }
                } else {
                    domain
                        .filter { username ->
                            val profile = personProfileApi.byUsername(username)
                            profile != null && profile.skills.any { it in skillKeys }
                        }.map { username -> ScoredTarget(username, reason = "skill:${skillKeys.joinToString(",")}") }
                }
            }
        }
    }
}
