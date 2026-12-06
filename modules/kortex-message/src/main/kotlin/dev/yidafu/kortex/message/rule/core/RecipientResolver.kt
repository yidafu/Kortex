package dev.yidafu.kortex.message.rule.core

import dev.yidafu.kortex.message.api.RecipientRuleDef
import dev.yidafu.kortex.workforce.api.OrgQueryApi
import dev.yidafu.kortex.workforce.api.PersonProfileApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component

/*
 * 接收人解析（消息通知域核心设计 §2.5.1 六类口径 = 七分支 RecipientRuleDef；原仓
 * RecipientRuleDef.kt:19-99 行为基线 = RuleMatcherService.kt:522-689 解析族）：
 * - INITIATOR：payload.initiator（空落 actor 快照兜底，:675-689）
 * - FIXED_USERS：直取人员键集
 * - TASK_ASSIGNEE：payload.assignee（任务面批载荷）
 * - TASK_CANDIDATES：payload.candidates CSV 展开，`group:` 前缀候选组键跳过（:635-647）
 * - DISPATCH_RESULT：取数三序 ①dispatch.<roleKey> → ②targets → ③resolvedApprovers，皆缺即空集（:627-633）
 * - ORG_ROLE：OrgQueryApi.listSubtree（行政树含自身）成员 ∩ PersonProfileApi.listByRoleKey 交集；
 *   契约缺位/异常降级空集（:579-591）
 * - EXPRESSION：QuickJS function evaluate(ctx) 返回人员键数组或 CSV 串，宽容归一；异常 = 空集留痕（:599-616）
 * 入集纪律（:559-564）：LinkedHashSet 去重、空白值剪枝（防 `recipient_id=''` 空收件消息行）。
 * 姓名/联系快照批反查（§2.5.10⑩）：batchByUsername——契约缺位/失败降级空映射（:297-312）。
 */
@Component
class RecipientResolver(
    private val evaluator: ExpressionEvaluator,
    orgQueryProvider: ObjectProvider<OrgQueryApi>,
    personProfileProvider: ObjectProvider<PersonProfileApi>,
) {
    private val log = LoggerFactory.getLogger(RecipientResolver::class.java)

    /** 圈人端口（人员组织域 W4 供给——缺位降级空集 EMPTY_RECIPIENTS 排查口径，不炸管线） */
    private val orgQuery: OrgQueryApi? = orgQueryProvider.ifAvailable
    private val personProfile: PersonProfileApi? = personProfileProvider.ifAvailable

    /**
     * 七分支解析（TO 与 CC 共用入口——CC 独立配置块传 cc_rules）。
     * 单分支异常不塌整规则：解析面内部降级空集，只有意外形态向上抛由决策段逐规则隔离
     * （§2.5.7 RouteKernel 异常分层）。
     */
    fun resolve(
        defs: List<RecipientRuleDef>,
        event: MessageRoutingEvent,
    ): Set<String> {
        val recipients = LinkedHashSet<String>()
        for (def in defs) {
            when (def) {
                is RecipientRuleDef.Initiator -> initiatorOf(event)?.let { recipients.add(it) }
                is RecipientRuleDef.FixedUsers -> recipients.addAll(def.users)
                is RecipientRuleDef.TaskAssignee -> payloadText(event.payload, KEY_ASSIGNEE)?.let { recipients.add(it) }
                is RecipientRuleDef.TaskCandidates -> recipients.addAll(candidatesOf(event))
                is RecipientRuleDef.DispatchResult -> recipients.addAll(dispatchResultOf(def.roleKey, event))
                is RecipientRuleDef.OrgRole -> recipients.addAll(orgRoleOf(def.orgKey, def.roleKey))
                is RecipientRuleDef.Expression -> recipients.addAll(expressionOf(def.script, event))
            }
        }
        // 入集纪律（:559-564）：trim 归一 + 空白值剪枝——防空收件消息行 + 空收件通知行；
        // LinkedHashSet 去重（FIXED_USERS 直取面同样归一，防 " alice " 与 "alice" 双行）
        return recipients
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toCollection(LinkedHashSet())
    }

    /** 姓名快照批反查（落库时点固化防主数据漂移；契约缺位/失败降级空映射，§2.5.10⑩） */
    fun resolveNames(usernames: Collection<String>): Map<String, String> {
        if (usernames.isEmpty()) return emptyMap()
        val profile = personProfile ?: return emptyMap()
        return runCatching {
            profile.batchByUsername(usernames).associate { it.username to it.name }
        }.getOrElse { ex ->
            log.warn("接收人姓名快照批反查降级空映射（契约异常/缺位）size={}", usernames.size, ex)
            emptyMap()
        }
    }

    // ------------------------------------------------------------------ 分支取数族

    /** INITIATOR：payload.initiator → actor 快照兜底（:675-689） */
    private fun initiatorOf(event: MessageRoutingEvent): String? =
        payloadText(event.payload, KEY_INITIATOR) ?: event.actorUsername?.takeIf { it.isNotBlank() }

    /** TASK_CANDIDATES：CSV 展开 + `group:` 前缀候选组键跳过（:635-647） */
    private fun candidatesOf(event: MessageRoutingEvent): List<String> =
        payloadText(event.payload, KEY_CANDIDATES)
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith(GROUP_PREFIX) }

    /**
     * DISPATCH_RESULT 取数三序（:627-633——2026-10-15 修复锚 M10 §4.5）：
     * ① `dispatch.<roleKey>` → ② targets → ③ resolvedApprovers；键值兼收字符串与数组两形态，
     * 有值即止（前序键在但无人员值 = 视同缺位顺延）。
     */
    private fun dispatchResultOf(
        roleKey: String,
        event: MessageRoutingEvent,
    ): List<String> =
        sequenceOf("dispatch.$roleKey", KEY_TARGETS, KEY_RESOLVED_APPROVERS)
            .map { key -> payloadUsernames(event.payload, key) }
            .firstOrNull { it != null && it.isNotEmpty() }
            .orEmpty()

    /** ORG_ROLE：子树成员 ∩ 角色成员（契约缺位/异常降级空集，:579-591） */
    private fun orgRoleOf(
        orgKey: String,
        roleKey: String,
    ): List<String> {
        val org =
            orgQuery ?: run {
                warnPortMissing("OrgQueryApi")
                return emptyList()
            }
        val profile =
            personProfile ?: run {
                warnPortMissing("PersonProfileApi")
                return emptyList()
            }
        return runCatching {
            val subtreeOrgIds = org.listSubtree(orgKey).map { it.orgId }
            if (subtreeOrgIds.isEmpty()) return@runCatching emptyList()
            val orgUsernames = org.listOrgMembersByOrgIds(subtreeOrgIds).map { it.username }.toSet()
            val roleUsernames = profile.listByRoleKey(roleKey).map { it.username }.toSet()
            orgUsernames.intersect(roleUsernames).sorted()
        }.getOrElse { ex ->
            log.warn("ORG_ROLE 圈人降级空集 orgKey={} roleKey={}", orgKey, roleKey, ex)
            emptyList()
        }
    }

    /** EXPRESSION：QuickJS 求值 → 数组/CSV 宽容归一；异常 = 空集留痕（:599-616） */
    private fun expressionOf(
        script: String,
        event: MessageRoutingEvent,
    ): List<String> =
        runCatching {
            normalizeUsernames(evaluator.evaluate(script, RuleMatcher.conditionContextOf(event)))
        }.getOrElse { ex ->
            log.warn("EXPRESSION 接收人求值失败降级空集（EMPTY_RECIPIENTS 留痕）", ex)
            emptyList()
        }

    private fun warnPortMissing(port: String) {
        log.warn("圈人端口 {} 缺位——解析降级空集（EMPTY_RECIPIENTS 排查口径）", port)
    }

    // ------------------------------------------------------------------ 载荷取数原语

    private fun payloadText(
        payload: JsonObject,
        key: String,
    ): String? = (payload[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }

    /** 键值兼容取人集：字符串（CSV）/ 数组（逐元素文本）两形态；对象形态不取人（防误发） */
    private fun payloadUsernames(
        payload: JsonObject,
        key: String,
    ): List<String>? {
        val element: JsonElement = payload[key] ?: return null
        return when (element) {
            is JsonPrimitive -> normalizeUsernames(element.content)
            is JsonArray -> normalizeUsernames(element.mapNotNull { (it as? JsonPrimitive)?.content }.joinToString(","))
            else -> null
        }
    }

    /** 人集宽容归一（数组 / CSV 双形态单源；空白剪枝同入集纪律） */
    internal fun normalizeUsernames(raw: Any?): List<String> {
        val joined =
            when (raw) {
                null -> ""
                is Collection<*> -> raw.joinToString(",") { it?.toString().orEmpty() }
                is Array<*> -> raw.joinToString(",") { it?.toString().orEmpty() }
                else -> raw.toString()
            }
        return joined.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    private companion object {
        const val KEY_INITIATOR = "initiator"
        const val KEY_ASSIGNEE = "assignee"
        const val KEY_CANDIDATES = "candidates"
        const val KEY_TARGETS = "targets"
        const val KEY_RESOLVED_APPROVERS = "resolvedApprovers"
        const val GROUP_PREFIX = "group:"
    }
}

/**
 * 扁平面投影（§2.4.2——值节点 asText；数组逗号 join；对象展开 `name.role` 键逗号 join；
 * 超深对象整体串化降级）。条件 ctx 与模板渲染上下文同源取数（RuleMatcherService.kt:658-673 实码口径）。
 */
internal fun flattenPayload(
    payload: JsonObject,
    prefix: String = "",
    depth: Int = 0,
): Map<String, String> =
    buildMap {
        for ((key, value) in payload) {
            val flatKey = if (prefix.isEmpty()) key else "$prefix.$key"
            when (value) {
                is JsonNull -> {
                    Unit
                }

                is JsonObject -> {
                    if (depth < FLATTEN_MAX_DEPTH) {
                        putAll(flattenPayload(value, flatKey, depth + 1))
                    } else {
                        put(flatKey, value.toString())
                    }
                }

                is JsonArray -> {
                    put(
                        flatKey,
                        value.filter { it !is JsonNull }.map { (it as? JsonPrimitive)?.content.orEmpty() }.joinToString(","),
                    )
                }

                is JsonPrimitive -> {
                    put(flatKey, value.content)
                }
            }
        }
    }

private const val FLATTEN_MAX_DEPTH = 3
