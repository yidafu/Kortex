package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.DispatcherConfigSchemas
import dev.yidafu.kortex.dispatch.api.DispatcherKeyCatalogs
import dev.yidafu.kortex.dispatch.api.ExpressionEvaluator
import dev.yidafu.kortex.dispatch.api.OrgQueryApi
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.RuleInputDataType
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Component

/*
 * EXPRESSION 分派器（ExpressionDispatcher.kt:14-203 对齐）：直配 expression
 * （QuickJS 求值 → username / 逗号分隔集）+ routes 有序路由表（首个 when 命中或常真条目
 * 生效；目标 = usernames/orgKeys/roleKeys）；无收窄分支；表达式异常 = 空结果；
 * 路由目标键按节点类型取（防 toString 脏键，Q-02-01）；REVIEWER 组织路由仅展开成员
 * （负责人经组织规则承载）。
 */

@Component
class ExpressionDispatcher(
    private val evaluator: ExpressionEvaluator,
    private val orgQueryApi: OrgQueryApi,
    private val personProfileApi: PersonProfileApi,
) : AbstractAtomicDispatcher() {
    override val typeKey: String = BuiltinDispatcherKeys.EXPRESSION
    override val title: String = "表达式路由"
    override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER, DispatchRole.REVIEWER, DispatchRole.CC)
    override val inputSchema: List<VarDecl> =
        listOf(
            VarDecl("expression", "表达式（返回 username 或逗号分隔集）", RuleInputDataType.TEXT, required = false),
        )
    override val configSchema: JsonObject =
        DispatcherConfigSchemas.objectSchema(
            "表达式路由",
            mapOf(
                "expression" to DispatcherConfigSchemas.script("脚本表达式（返回 username 或逗号分隔集）"),
                "routes" to
                    DispatcherConfigSchemas.rowsEditor(
                        "有序路由表（首个命中生效）",
                        buildJsonObject {
                            put("when", DispatcherConfigSchemas.script("命中条件（缺省常真）"))
                            put("usernames", DispatcherConfigSchemas.keySet("目标人员", DispatcherKeyCatalogs.PERSON))
                            put("orgKeys", DispatcherConfigSchemas.keySet("目标组织（展开成员）", DispatcherKeyCatalogs.ORG))
                            put("roleKeys", DispatcherConfigSchemas.keySet("目标角色（展开成员）", DispatcherKeyCatalogs.ROLE))
                        },
                    ),
            ),
        )

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
        candidates: List<ScoredTarget>,
        op: StepOp,
    ): List<ScoredTarget> {
        // routes 有序路由：首个 when 命中或常真（when 缺省）条目生效
        val route = firstMatchedRoute(ctx, config)
        if (route != null) return expandRoute(route)
        val rawExpression =
            stringConfig(ctx, config, "expression")
                ?: return candidates.also { ctx.note("expression 未声明 expression——原样") }
        if (op == StepOp.INTERSECT) return candidates.also { ctx.note("expression 无收窄分支——原样") }
        // 裸表达式改写绑 ctx（BareExpressionSupport 原仓同款：非函数形态包一层入口，变量经 ctx 对象取值）
        val expression =
            if (rawExpression.contains("function")) {
                rawExpression
            } else {
                "function $ENTRY_FUNCTION(ctx){ with(ctx){ return ($rawExpression); } }"
            }
        return runCatching { evaluator.evaluate(expression, ENTRY_FUNCTION, variablesOf(ctx)) }
            .getOrElse { return emptyList<ScoredTarget>().also { ctx.note("expression 求值异常——空结果") } }
            ?.let { result -> splitCsvResult(result.toString()) }
            ?.map { username -> ScoredTarget(username, reason = "expression") }
            .orEmpty()
    }

    /** 有序路由表求值：when 命中（或常真缺省）取第一条 */
    private fun firstMatchedRoute(
        ctx: DispatchStepContext,
        config: JsonObject?,
    ): JsonObject? {
        val routes = config?.get("routes") as? JsonArray ?: return null
        for (element in routes) {
            val route = element as? JsonObject ?: continue
            val whenExpression = (route["when"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val matched =
                when (whenExpression) {
                    null -> {
                        true
                    }

                    // 常真条目
                    else -> {
                        runCatching {
                            evaluator.evaluate(whenExpression, ENTRY_FUNCTION, variablesOf(ctx)) as? Boolean
                        }.getOrNull() == true
                    }
                }
            if (matched) return route
        }
        return null
    }

    /** 路由目标展开（usernames / orgKeys / roleKeys，snake 键回落——脏键防御 Q-02-01；
     * REVIEWER 组织路由仅展开成员，负责人经组织规则承载）*/
    private fun expandRoute(route: JsonObject): List<ScoredTarget> {
        val targets = mutableListOf<ScoredTarget>()
        route.stringList("usernames").forEach { username ->
            targets += ScoredTarget(username, reason = "expression:usernames")
        }
        (route.stringList("orgKeys").ifEmpty { route.stringList("org_keys") }).forEach { orgKey ->
            orgQueryApi.listOrgMembers(orgKey).forEach { member ->
                targets += ScoredTarget(member.username, reason = "expression:org:$orgKey")
            }
        }
        (route.stringList("roleKeys").ifEmpty { route.stringList("role_keys") }).forEach { roleKey ->
            personProfileApi.listByRoleKey(roleKey).forEach { member ->
                targets += ScoredTarget(member.username, reason = "expression:role:$roleKey")
            }
        }
        return targets
    }

    private fun variablesOf(ctx: DispatchStepContext): Map<String, Any?> =
        buildMap {
            ctx.ruleInputs.forEach { (key, value) -> put(key, primitiveValue(value)) }
            ctx.variables.forEach { (key, value) -> put(key, primitiveValue(value)) }
            ctx.kx.forEach { (key, value) -> put(key, primitiveValue(value)) }
        }

    private fun primitiveValue(element: JsonElement): Any? =
        when (element) {
            is JsonPrimitive -> {
                when {
                    element.isString -> element.content
                    element.content == "true" -> true
                    element.content == "false" -> false
                    else -> element.content.toDoubleOrNull() ?: element.content
                }
            }

            else -> {
                element.toString()
            }
        }

    private fun splitCsvResult(raw: String): List<String>? =
        raw
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { null }

    companion object {
        const val ENTRY_FUNCTION = "evaluate"
    }
}
