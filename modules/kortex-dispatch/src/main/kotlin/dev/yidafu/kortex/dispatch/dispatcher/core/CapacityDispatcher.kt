package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatchConfigSource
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
import dev.yidafu.kortex.dispatch.api.WorkloadApi
import kotlinx.serialization.json.JsonObject
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component

/*
 * CAPACITY 分派器（§2.4.3——CapacityDispatcher.kt:33-336 对齐；起步 dispatcher_state 停用行
 * §7-9——注册表 lookup 即空结果留痕）。候选池三通道（usernames ∪ orgKeys 子树成员 ∪
 * roleKeys 角色成员；均空 = 空结果）按容量余量选人：LEAST 最少在办（缺省）/ RANDOM /
 * ROUND_ROBIN（复用 RR 计数器，作用域 capacity:<defKey>:<nodeKey>）。收窄 = 在办计数 ≥
 * 上限者淘汰；全候选超容按 exempt（缺省 true）豁免放行并列最少者；无快照 = Int.MAX_VALUE
 * 不参与比较、全无快照全保留 + 注记；无显式 capacityLimit 且平台开关关 = candidates 原样。
 */

@Component
class CapacityDispatcher(
    private val orgQueryApi: OrgQueryApi,
    private val personProfileApi: PersonProfileApi,
    private val workloadProvider: ObjectProvider<WorkloadApi>,
    private val configSource: DispatchConfigSource,
) : AbstractAtomicDispatcher() {
    override val typeKey: String = BuiltinDispatcherKeys.CAPACITY
    override val title: String = "容量选人"
    override val supportedOps: Set<StepOp> = setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT)
    override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER, DispatchRole.REVIEWER, DispatchRole.CC)
    override val inputSchema: List<VarDecl> =
        listOf(
            VarDecl("usernames", "候选人直配通道", RuleInputDataType.PERSON, required = false),
            VarDecl("orgKeys", "候选组织通道", RuleInputDataType.ORG, required = false),
            VarDecl("roleKeys", "候选角色通道", RuleInputDataType.TEXT, required = false),
        )
    override val configSchema: JsonObject =
        DispatcherConfigSchemas.objectSchema(
            "容量选人",
            mapOf(
                "usernames" to DispatcherConfigSchemas.keySet("候选人直配通道", DispatcherKeyCatalogs.PERSON),
                "orgKeys" to DispatcherConfigSchemas.keySet("候选组织通道", DispatcherKeyCatalogs.ORG),
                "roleKeys" to DispatcherConfigSchemas.keySet("候选角色通道", DispatcherKeyCatalogs.ROLE),
                "mode" to DispatcherConfigSchemas.modeEnum("选人模式", listOf("LEAST", "RANDOM", "ROUND_ROBIN")),
                "capacityLimit" to DispatcherConfigSchemas.int("在办上限（缺省平台设定）"),
                "exempt" to DispatcherConfigSchemas.bool("全候选超容豁免放行"),
            ),
        )

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
        candidates: List<ScoredTarget>,
        op: StepOp,
    ): List<ScoredTarget> {
        val pool = candidatePool(ctx, config)
        val capacityLimit = intConfig(ctx, config, "capacityLimit")
        if (capacityLimit == null && !configSource.capacityEnabled()) {
            return (if (op == StepOp.INTERSECT) candidates else pool.map { ScoredTarget(it) })
                .also { ctx.note("capacity 无显式上限且平台开关关——原样") }
        }
        val limit = capacityLimit ?: configSource.capacityMaxInFlight()
        val workload = workloadProvider.ifAvailable
        if (workload == null) {
            return (if (op == StepOp.INTERSECT) candidates else pool.map { ScoredTarget(it) })
                .also { ctx.note("capacity 负载快照能力缺位——不淘汰") }
        }
        val counts = workload.inFlightCounts(pool)
        if (counts.isEmpty()) {
            return (if (op == StepOp.INTERSECT) candidates else pool.map { ScoredTarget(it) })
                .also { ctx.note("capacity 全无快照——全保留") }
        }
        val scored =
            pool.map { username ->
                username to (counts[username] ?: Int.MAX_VALUE) // 无快照 = 不参与比较
            }
        val within = scored.filter { (_, count) -> count < limit }
        val result =
            when {
                // 生成通道：按容量余量选人（选人模式随配置；缺省 LEAST）
                op != StepOp.INTERSECT -> {
                    pickByMode(ctx, config, scored, within)
                }

                // 收窄通道：在办计数 ≥ 上限者淘汰；全超容豁免放行并列最少者（exempt 缺省 true）
                within.isNotEmpty() -> {
                    within.map { (username, _) -> candidates.first { it.username == username } }
                }

                else -> {
                    if (booleanConfig(ctx, config, "exempt", configSource.capacityExempt())) {
                        minGroup(scored)
                            .map { (username, _) -> candidates.first { it.username == username } }
                            .also { ctx.note("capacity 全候选超容——豁免放行并列最少者") }
                    } else {
                        emptyList()
                    }
                }
            }
        return result
    }

    /** 三通道候选池（usernames ∪ org 子树 ∪ 角色成员；均空 = 空结果） */
    private fun candidatePool(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): List<String> =
        buildList {
            addAll(stringsConfig(ctx, config, "usernames"))
            stringsConfig(ctx, config, "orgKeys").forEach { orgKey ->
                orgQueryApi.listSubtreeOrgKeys(orgKey).forEach { sub -> addAll(orgQueryApi.listOrgMembers(sub).map { it.username }) }
            }
            stringsConfig(ctx, config, "roleKeys").forEach { roleKey ->
                addAll(personProfileApi.listByRoleKey(roleKey).map { it.username })
            }
        }.distinct()

    /** 选人模式：LEAST（缺省）/ RANDOM / ROUND_ROBIN（RR 作用域 capacity:defKey:nodeKey——计数器经 MultiPersonStrategy 复用面，此处取最少并列随机分摊） */
    private fun pickByMode(
        ctx: DispatchStepContext,
        config: JsonObject?,
        scored: List<Pair<String, Int>>,
        within: List<Pair<String, Int>>,
    ): List<ScoredTarget> {
        val mode = stringConfig(ctx, config, "mode")?.uppercase() ?: "LEAST"
        return when (mode) {
            "RANDOM" -> scored.shuffled().take(1).map { (username, _) -> ScoredTarget(username, reason = "capacity:random") }
            "ROUND_ROBIN" -> minGroup(scored).map { (username, _) -> ScoredTarget(username, reason = "capacity:round-robin") }
            else -> minGroup(within.ifEmpty { scored }).map { (username, _) -> ScoredTarget(username, reason = "capacity:least") }
        }
    }

    /** 并列最少组（余量并列时整组产出——多人策略收敛面） */
    private fun minGroup(scored: List<Pair<String, Int>>): List<Pair<String, Int>> {
        if (scored.isEmpty()) return emptyList()
        var min = scored.first().second
        for ((_, count) in scored) {
            if (count < min) min = count
        }
        return scored.filter { it.second == min }
    }
}
