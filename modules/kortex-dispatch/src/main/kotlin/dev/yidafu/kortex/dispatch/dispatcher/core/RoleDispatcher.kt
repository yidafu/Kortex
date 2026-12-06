package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.DispatcherConfigSchemas
import dev.yidafu.kortex.dispatch.api.DispatcherKeyCatalogs
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.RuleInputDataType
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import kotlinx.serialization.json.JsonObject
import org.springframework.stereotype.Component

/*
 * ROLE 分派器（§2.4.3——RoleDispatcher.kt:14-83 对齐）：roleKeys → 角色成员
 * （listByRoleKey 离职排除）；收窄 = 必需角色任一命中画像 roleKeys 者保留；未声明 = 原样。
 */

@Component
class RoleDispatcher(
    private val personProfileApi: PersonProfileApi,
) : AbstractAtomicDispatcher() {
    override val typeKey: String = BuiltinDispatcherKeys.ROLE
    override val title: String = "角色圈人"
    override val supportedOps: Set<StepOp> = setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT)
    override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER, DispatchRole.REVIEWER, DispatchRole.CC)
    override val inputSchema: List<VarDecl> =
        listOf(
            VarDecl("roleKeys", "角色键集", RuleInputDataType.TEXT, required = false),
        )
    override val configSchema: JsonObject =
        DispatcherConfigSchemas.objectSchema(
            "角色键集",
            mapOf(
                "roleKeys" to DispatcherConfigSchemas.keySet("角色键集", DispatcherKeyCatalogs.ROLE),
            ),
        )

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
        candidates: List<ScoredTarget>,
        op: StepOp,
    ): List<ScoredTarget> {
        val roleKeys = stringsConfig(ctx, config, "roleKeys")
        if (roleKeys.isEmpty()) return candidates.also { ctx.note("role 未声明 roleKeys——原样") }
        return when (op) {
            StepOp.INTERSECT -> {
                candidates.filter { candidate ->
                    val profile = personProfileApi.byUsername(candidate.username)
                    profile != null && profile.roleKeys.any { it in roleKeys }
                }
            }

            else -> {
                roleKeys
                    .flatMap { roleKey -> personProfileApi.listByRoleKey(roleKey).map { it.username } }
                    .distinct()
                    .map { username -> ScoredTarget(username, reason = "role:${roleKeys.joinToString(",")}") }
            }
        }
    }
}
