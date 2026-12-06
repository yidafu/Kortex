package dev.yidafu.kortex.dispatch.api

import dev.yidafu.kortex.common.json.KJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/*
 * kortex:dispatch 配置 DSL 词表与形态校验单源（R15-3——流程表单设计核心设计 §7.1/§7.2/§7.4；
 * kortex-api 手写契约包承载：kortex-design Check19 与 kortex-dispatch 编译端口两侧共用本文件，
 * 禁双源漂移。纯函数零依赖——QuickJS 编译与注册表查询经参数注入（compile / registered），本文件
 * 不触达任何域模块）。
 *
 * 词表对齐注记：
 * - 12 类原子分派器 spec 词表 = 大写下划线（ORG/REGION_MAPPING/...），运行期注册键 = 小写连字符
 *   （DispatchRegistrar.normalizeKey 同语义——本文件 [normalizeDispatcher] 单源，dispatch 域
 *   BuiltinDispatcherKeys 逐键等值；跨域单向依赖禁复制类，仅词表值对齐）；
 * - 多人策略 spec 词表 RR = 分派域 MultiPersonStrategyType.ROUND_ROBIN 的 DSL 简写（§7.1 词表原文）；
 * - 条件 = 结构化条件树（ConditionNode 词表——leaf 判别键 eq/ne/gt/... + var 键）或 QuickJS 脚本
 *   （{"script": "..."} 形态）二选一；§7.2 示例的 op:GT/field 形态为文档示意，实体词表以
 *   ConditionNode 契约为准（单源纪律——示例不进实现）。
 */

// ---- 词表封闭集（§7.1/§7.4 原文；顶层常量——@Serializable 载体缺省参数引用位）----

const val DSL_OP_REPLACE = "REPLACE"
const val DSL_OP_UNION = "UNION"
const val DSL_OP_INTERSECT = "INTERSECT"
const val DSL_RUN_IF_ALWAYS = "ALWAYS"
const val DSL_RUN_IF_ONLY_IF_EMPTY = "ONLY_IF_EMPTY"

/** kx:* 内置上下文变量白名单前缀（§7.4 变量引用集 = 表单快照字段键 + kx:* 前缀白名单） */
const val DSL_KX_VAR_PREFIX = "kx:"

/** kortex:dispatch DSL 步骤（JSON 载体；op/runIf 词表见 [NodeDispatchDsl]，config = 分派器自由载荷） */
@Serializable
data class DispatchDslStep(
    val dispatcher: String,
    val op: String = DSL_OP_REPLACE,
    val runIf: String = DSL_RUN_IF_ALWAYS,
    val config: JsonElement? = null,
)

/** kortex:dispatch DSL 规范（JSON 载体——流程草稿扩展元素文本的解析目标） */
@Serializable
data class DispatchDslSpec(
    val nodeKey: String,
    val steps: List<DispatchDslStep> = emptyList(),
    val multiPersonStrategy: String? = null,
    val fallbackChain: List<String>? = null,
    val condition: JsonElement? = null,
    val enabled: Boolean = true,
)

/** DSL 词表与形态校验（纯函数单源——Check19 / compileForRelease 两侧共用） */
object NodeDispatchDsl {
    val OPS = setOf(DSL_OP_REPLACE, DSL_OP_UNION, DSL_OP_INTERSECT)
    val RUN_IFS = setOf(DSL_RUN_IF_ALWAYS, DSL_RUN_IF_ONLY_IF_EMPTY)
    val MULTI_PERSON_STRATEGIES = setOf("RR", "ALL", "LEAST_LOAD", "RANDOM", "SUPERVISOR_FIRST", "DUTY_SEQUENCE")
    val FALLBACK_STEPS = setOf("REGION", "SUPERIOR", "DISPATCH_CENTER")

    /** form.<fieldKey> 脚本变量引用提取（变量越界臂——结构化叶走 var 键直查，脚本形态走本提取） */
    private val FORM_VAR_REGEX = Regex("""form\.([A-Za-z][A-Za-z0-9_]*)""")

    /** typeKey 归一（小写连字符——DispatchRegistrar.normalizeKey 同语义词表对齐，跨域单向禁复制类） */
    fun normalizeDispatcher(raw: String): String = raw.trim().lowercase().replace('_', '-')

    /**
     * 形态校验（§7.4 七臂中编译器/注册表无关的臂 + 降级注记臂）：
     * ① steps 空（用户任务须有办理人来源）；② op/runIf 封闭集；③ INTERSECT 首步；
     * ④ 多人策略/兜底链封闭集；⑤ config 须为 object（空对象 / 缺省 null / JSON null 均合法——2026-12-06
     * 「非空 object」一期降级解除：configSchema 全部键可选〔双通道取参：留空 = 读投影同名变量〕，
     * 免配置类〔null schema：ACTIVE / INITIATOR_SUPERIOR〕的合法形态即空对象，configSchema 表单化后
     * 不再有手写假键的旁路；词表外键与值类型校验随分派域注册表端口批——保存面在 design 域不可达注册表）；
     * ⑥ 条件形态/变量越界/脚本编译（[compile] 缺省 null = 跳过编译臂——保存档口径；发布档注入）。
     *
     * @param allowedVars 变量引用集（表单快照字段键；null = 跳过变量越界臂——字段集不可得场景）
     * @return 问题文案列表（空 = 通过；ERROR 级语义由调用方定级）
     */
    fun validateSpec(
        spec: DispatchDslSpec,
        allowedVars: Set<String>? = null,
        compile: ((String) -> String?)? = null,
    ): List<String> {
        val issues = mutableListOf<String>()
        val node = spec.nodeKey
        if (spec.steps.isEmpty()) {
            issues += "节点 $node 无分派配置（用户任务须有 ≥1 原子分派器步骤）"
        }
        spec.steps.forEachIndexed { index, step ->
            if (step.op !in OPS) issues += "节点 $node 步骤 $index op 非法（REPLACE/UNION/INTERSECT 封闭集）：${step.op}"
            if (step.runIf !in RUN_IFS) issues += "节点 $node 步骤 $index runIf 非法（ALWAYS/ONLY_IF_EMPTY 封闭集）：${step.runIf}"
            if (index == 0 && step.op == DSL_OP_INTERSECT) {
                issues += "节点 $node 首步禁用 INTERSECT（池空恒空——分派域既有语义）"
            }
            val config = step.config
            if (config != null && config != JsonNull && config !is JsonObject) {
                issues += "节点 $node 步骤 $index config 须为 object（分派器 configSchema 键值载体）：${config::class.simpleName}"
            }
        }
        spec.multiPersonStrategy?.takeIf { it !in MULTI_PERSON_STRATEGIES }?.let {
            issues += "节点 $node 多人策略非法（RR/ALL/LEAST_LOAD/RANDOM/SUPERVISOR_FIRST/DUTY_SEQUENCE 封闭集）：$it"
        }
        spec.fallbackChain?.forEach { step ->
            if (step !in FALLBACK_STEPS) issues += "节点 $node 兜底链非法（REGION/SUPERIOR/DISPATCH_CENTER 封闭集）：$step"
        }
        issues += conditionIssues(spec.condition, allowedVars, compile).map { "节点 $node 条件：$it" }
        return issues
    }

    /**
     * 条件校验（§7.4 臂④——结构化树变量越界 + 脚本编译失败；形态 = {"script": "..."} 或
     * ConditionNode 词表树二选一；两者皆不像 = 形态非法）。[allowedVars] null = 跳过变量越界臂。
     */
    fun conditionIssues(
        condition: JsonElement?,
        allowedVars: Set<String>?,
        compile: ((String) -> String?)?,
    ): List<String> {
        condition ?: return emptyList()
        val script = (condition as? JsonObject)?.get("script")?.jsonPrimitive?.contentOrNull
        if (script != null) {
            val issues = mutableListOf<String>()
            compile?.invoke(script)?.let { issues += "脚本编译失败：$it" }
            allowedVars?.let { vars -> issues += scriptVarIssues(script, vars) }
            return issues
        }
        val node = decodeCondition(condition)
        return when {
            node == null -> listOf("条件形态非法（ConditionNode 词表树或 {\"script\"} 二选一）")
            allowedVars == null -> emptyList()
            else -> leafVarIssues(node, allowedVars)
        }
    }

    /** 结构化叶变量越界（var ∈ 字段键集 ∪ kx:* 白名单前缀） */
    private fun leafVarIssues(
        node: ConditionNode,
        allowedVars: Set<String>,
    ): List<String> {
        val issues = mutableListOf<String>()

        fun walk(current: ConditionNode) {
            when (current) {
                is ConditionNode.And -> {
                    current.children.forEach(::walk)
                }

                is ConditionNode.Or -> {
                    current.children.forEach(::walk)
                }

                is ConditionNode.Not -> {
                    walk(current.child)
                }

                is ConditionNode.Leaf -> {
                    val varKey = current.`var`
                    if (varKey.isNotBlank() && !varKey.startsWith(DSL_KX_VAR_PREFIX) && varKey !in allowedVars) {
                        issues += "条件变量越界（引用集 = 表单快照字段键 + $DSL_KX_VAR_PREFIX* 白名单）：$varKey"
                    }
                }
            }
        }
        walk(node)
        return issues
    }

    /** 脚本形态变量越界（form.<fieldKey> 引用提取比对；越界键 distinct 去重） */
    fun scriptVarIssues(
        script: String,
        allowedVars: Set<String>,
    ): List<String> =
        FORM_VAR_REGEX
            .findAll(script)
            .map { it.groupValues[1] }
            .filter { it !in allowedVars }
            .distinct()
            .map { "条件变量越界（form.$it 不在表单快照字段集）" }
            .toList()

    /** ConditionNode 词表树解码（失败 = null——形态非法臂；未知键容忍随 KJson 单例） */
    private fun decodeCondition(element: JsonElement): ConditionNode? =
        try {
            KJson.default.decodeFromJsonElement(ConditionNode.serializer(), element)
        } catch (ignored: SerializationException) {
            null
        } catch (ignored: IllegalArgumentException) {
            null
        }
}
