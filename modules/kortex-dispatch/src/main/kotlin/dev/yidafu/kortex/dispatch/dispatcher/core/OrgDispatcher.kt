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
 * ORG 分派器（§2.4.3 行为卡——OrgDispatcher.kt:14-105 对齐）：orgKeys 组织键集 →
 * 组内挂靠成员展开（角色分工 TargetExpander）；收窄 = orgKeys 首键为子树根，保留主属
 * 组织在子树内者（子树展开 32 层防环在 OrgQueryApi 供给面）；未声明或限定组织不存在 =
 * candidates 原样。兼职组织收窄面随 W 批画像补齐（画像仅 primaryOrgKey 起步）。
 */

@Component
class OrgDispatcher(
    private val orgQueryApi: OrgQueryApi,
    private val targetExpander: TargetExpander,
    private val personProfileApi: PersonProfileApi,
) : AbstractAtomicDispatcher() {
    override val typeKey: String = BuiltinDispatcherKeys.ORG
    override val title: String = "组织子树圈人"
    override val supportedOps: Set<StepOp> = setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT)
    override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER, DispatchRole.REVIEWER, DispatchRole.CC)
    override val inputSchema: List<VarDecl> =
        listOf(
            VarDecl("orgKeys", "组织键集", RuleInputDataType.ORG, required = false),
        )
    override val configSchema: JsonObject =
        DispatcherConfigSchemas.objectSchema(
            "组织键集",
            mapOf(
                "orgKeys" to DispatcherConfigSchemas.keySet("组织键集", DispatcherKeyCatalogs.ORG),
            ),
        )

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
        candidates: List<ScoredTarget>,
        op: StepOp,
    ): List<ScoredTarget> {
        val orgKeys = stringsConfig(ctx, config, "orgKeys")
        if (orgKeys.isEmpty()) return candidates.also { ctx.note("org 未声明 orgKeys——原样") }
        return when (op) {
            StepOp.INTERSECT -> {
                val subtree = orgQueryApi.listSubtreeOrgKeys(orgKeys.first())
                if (subtree.isEmpty()) {
                    candidates.also { ctx.note("org 限定组织不存在——原样") }
                } else {
                    candidates.filter { candidate ->
                        personProfileApi.byUsername(candidate.username)?.primaryOrgKey in subtree
                    }
                }
            }

            else -> {
                orgKeys
                    .flatMap { orgKey -> targetExpander.expand("ORG", orgKey, ctx.role) }
                    .distinct()
                    .map { username -> ScoredTarget(username, reason = "org:${orgKeys.joinToString(",")}") }
            }
        }
    }
}
