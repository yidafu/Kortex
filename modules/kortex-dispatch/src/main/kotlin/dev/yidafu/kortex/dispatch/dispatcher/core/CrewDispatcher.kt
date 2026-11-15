package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.DispatcherConfigSchemas
import dev.yidafu.kortex.dispatch.api.DispatcherKeyCatalogs
import dev.yidafu.kortex.dispatch.api.OrgQueryApi
import dev.yidafu.kortex.dispatch.api.OrgStatus
import dev.yidafu.kortex.dispatch.api.RuleInputDataType
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import kotlinx.serialization.json.JsonObject
import org.springframework.stereotype.Component

/*
 * CREW 分派器（§2.4.3——CrewDispatcher.kt:14-84 对齐）：crewKeys 班组键集 + crewTreeKeys
 * 树限定（非空时候选班组收窄至所选启用树内，同配取交集）→ 展开成员；无候选池分支——
 * INTERSECT 以本步展开集为白名单（管道层 combine）。树外键 = 发布校验拒绝（42255）；
 * 停用树空集 = 整树退出候选（OrgQueryApi.listByCrewTree 仅回启用树启用班组）。
 */

@Component
class CrewDispatcher(
    private val orgQueryApi: OrgQueryApi,
    private val targetExpander: TargetExpander,
) : AbstractAtomicDispatcher() {
    override val typeKey: String = BuiltinDispatcherKeys.CREW
    override val title: String = "班组圈人（可限班组树）"
    override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER, DispatchRole.REVIEWER, DispatchRole.CC)
    override val inputSchema: List<VarDecl> =
        listOf(
            VarDecl("crewKeys", "班组键集", RuleInputDataType.ORG, required = false),
            VarDecl("crewTreeKeys", "班组树键集（D17 树限定）", RuleInputDataType.TEXT, required = false),
        )
    override val configSchema: JsonObject =
        DispatcherConfigSchemas.objectSchema(
            "班组圈人",
            mapOf(
                "crewKeys" to DispatcherConfigSchemas.keySet("班组键集", DispatcherKeyCatalogs.CREW),
                "crewTreeKeys" to DispatcherConfigSchemas.treeKeySet("班组树限定键集", DispatcherKeyCatalogs.CREW_TREE),
            ),
        )

    /** 有效班组集：直配 crewKeys ∩ 树限定启用班组（树限定空 = 直配全量） */
    private fun effectiveCrews(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): List<String> {
        val crewKeys = stringsConfig(ctx, config, "crewKeys")
        val treeKeys = stringsConfig(ctx, config, "crewTreeKeys")
        if (treeKeys.isEmpty()) return crewKeys
        val inTrees: Set<String> =
            treeKeys
                .flatMap { treeKey -> orgQueryApi.listByCrewTree(treeKey).filter { it.status == OrgStatus.ENABLED }.map { it.orgKey } }
                .toSet()
        return crewKeys.filter { it in inTrees } // 同配取交集（树外键——发布校验 42255 拒）
    }

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
        candidates: List<ScoredTarget>,
        op: StepOp,
    ): List<ScoredTarget> {
        val crews = effectiveCrews(ctx, config)
        if (crews.isEmpty()) {
            return if (op == StepOp.INTERSECT) {
                emptyList() // 白名单空 = 收窄恒空（整树退出候选语义）
            } else {
                emptyList<ScoredTarget>().also { ctx.note("crew 无有效班组——空结果") }
            }
        }
        // 生成与收窄同集：展开成员即白名单（§2.4.3「无候选池分支」——交集由管道 combine 承载）
        return crews
            .flatMap { crewKey -> targetExpander.expand("CREW", crewKey, ctx.role) }
            .distinct()
            .map { username -> ScoredTarget(username, reason = "crew:${crews.joinToString(",")}") }
    }
}
