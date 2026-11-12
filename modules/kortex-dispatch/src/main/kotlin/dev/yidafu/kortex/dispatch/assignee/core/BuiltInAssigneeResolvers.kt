package dev.yidafu.kortex.dispatch.assignee.core

import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.ExpressionEvaluator
import dev.yidafu.kortex.dispatch.api.OrgQueryApi
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.dispatcher.core.OrgSuperiorResolver
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.springframework.stereotype.Component

/*
 * 办理人解析器族（§2.4.5 assignee/core——M-3 分支八类，契约对齐 M02 §4.5）：绑定集空时
 * 的解析分支（步 5②），结果同汇安全网/兜底/决策日志。SCRIPT 依赖 D3 QuickJS 栈；
 * CANDIDATE_GROUP/MULTI_INSTANCE_RATIO 为流程域形态（R1 去流程化起步空结果——键面保留）。
 */

/** 解析器 SPI（注册键 = resolverKey；结果恒候选集——下游同汇） */
interface AssigneeResolver {
    val resolverKey: String

    fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): List<ScoredTarget>
}

/** 内置注册键（八类——M-3 分支） */
object BuiltinAssigneeKeys {
    const val FIXED_PERSON = "fixedPerson"
    const val ROLE = "role"
    const val DEPT = "dept"
    const val INITIATOR_SUPERIOR = "initiatorSuperior"
    const val INITIATOR = "initiator"
    const val SCRIPT = "script"
    const val CANDIDATE_GROUP = "candidateGroup"
    const val MULTI_INSTANCE_RATIO = "multiInstanceRatio"
}

@Component
class BuiltInAssigneeResolvers(
    personProfileApi: PersonProfileApi,
    orgQueryApi: OrgQueryApi,
    superiorResolver: OrgSuperiorResolver,
    evaluator: ExpressionEvaluator,
) {
    private val fixedPerson = FixedPersonResolver(personProfileApi)
    private val role = RoleResolver(personProfileApi)
    private val dept = DeptResolver(orgQueryApi)
    private val initiatorSuperior = InitiatorSuperiorResolver(superiorResolver)
    private val initiator = InitiatorResolver()
    private val script = ScriptResolver(evaluator)
    private val candidateGroup = NoopResolver(BuiltinAssigneeKeys.CANDIDATE_GROUP)
    private val multiInstanceRatio = NoopResolver(BuiltinAssigneeKeys.MULTI_INSTANCE_RATIO)

    fun all(): List<AssigneeResolver> =
        listOf(fixedPerson, role, dept, initiatorSuperior, initiator, script, candidateGroup, multiInstanceRatio)
}

/** 双通道取值助手（config 直配 → 投影回落；八类解析器共用） */
internal fun assigneeStr(
    ctx: DispatchStepContext,
    config: JsonObject?,
    key: String,
): String? =
    (config?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: (ctx.ruleInputs[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun assigneeStrs(
    ctx: DispatchStepContext,
    config: JsonObject?,
    key: String,
): List<String> =
    assigneeStr(ctx, config, key)
        ?.split(',')
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()

internal fun kxInitiator(ctx: DispatchStepContext): String? = (ctx.kx["kx:initiator"] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** 固定人（画像存在性过滤——不存在者不进候选） */
private class FixedPersonResolver(
    private val personProfileApi: PersonProfileApi,
) : AssigneeResolver {
    override val resolverKey: String = BuiltinAssigneeKeys.FIXED_PERSON

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): List<ScoredTarget> =
        assigneeStrs(ctx, config, "usernames")
            .filter { username -> personProfileApi.byUsername(username) != null }
            .map { username -> ScoredTarget(username, reason = "assignee:fixedPerson") }
}

/** 角色（角色成员——离职排除由画像供给面承载） */
private class RoleResolver(
    private val personProfileApi: PersonProfileApi,
) : AssigneeResolver {
    override val resolverKey: String = BuiltinAssigneeKeys.ROLE

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): List<ScoredTarget> =
        assigneeStrs(ctx, config, "roleKeys")
            .flatMap { roleKey -> personProfileApi.listByRoleKey(roleKey).map { it.username } }
            .map { username -> ScoredTarget(username, reason = "assignee:role") }
}

/** 部门（组织成员） */
private class DeptResolver(
    private val orgQueryApi: OrgQueryApi,
) : AssigneeResolver {
    override val resolverKey: String = BuiltinAssigneeKeys.DEPT

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): List<ScoredTarget> =
        assigneeStrs(ctx, config, "orgKeys")
            .flatMap { orgKey -> orgQueryApi.listOrgMembers(orgKey).map { it.username } }
            .map { username -> ScoredTarget(username, reason = "assignee:dept") }
}

/** 发起人上级（OrgSuperiorResolver 单人产出） */
private class InitiatorSuperiorResolver(
    private val superiorResolver: OrgSuperiorResolver,
) : AssigneeResolver {
    override val resolverKey: String = BuiltinAssigneeKeys.INITIATOR_SUPERIOR

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): List<ScoredTarget> {
        val initiator = kxInitiator(ctx) ?: return emptyList()
        val superior = superiorResolver.resolveSuperior(initiator) ?: return emptyList()
        return listOf(ScoredTarget(superior, reason = "assignee:initiatorSuperior"))
    }
}

/** 发起人本人 */
private class InitiatorResolver : AssigneeResolver {
    override val resolverKey: String = BuiltinAssigneeKeys.INITIATOR

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): List<ScoredTarget> {
        val initiator = kxInitiator(ctx) ?: return emptyList()
        return listOf(ScoredTarget(initiator, reason = "assignee:initiator"))
    }
}

/** 脚本（QuickJS——求值异常 = 空结果） */
private class ScriptResolver(
    private val evaluator: ExpressionEvaluator,
) : AssigneeResolver {
    override val resolverKey: String = BuiltinAssigneeKeys.SCRIPT

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): List<ScoredTarget> {
        val expression = assigneeStr(ctx, config, "expression") ?: return emptyList()
        return runCatching {
            evaluator.evaluate(expression, "evaluate", emptyMap())
        }.getOrNull()
            ?.toString()
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.map { username -> ScoredTarget(username, reason = "assignee:script") }
            .orEmpty()
    }
}

/** 流程域形态占位（R1 去流程化起步空结果，键面保留——§2.4.5 assignee 注记） */
private class NoopResolver(
    override val resolverKey: String,
) : AssigneeResolver {
    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): List<ScoredTarget> = emptyList()
}

/** 解析器路由（步 5②：resolverKey 路由 + 未注册空结果） */
@Component
class AssigneeResolverRouter(
    resolvers: BuiltInAssigneeResolvers,
) {
    private val registry: Map<String, AssigneeResolver> =
        resolvers.all().associateBy { it.resolverKey }

    fun route(
        resolverKey: String?,
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): List<ScoredTarget> =
        if (resolverKey == null) {
            emptyList()
        } else {
            registry[resolverKey]?.resolve(ctx, config).orEmpty()
        }

    fun availableKeys(): Set<String> = registry.keys
}
