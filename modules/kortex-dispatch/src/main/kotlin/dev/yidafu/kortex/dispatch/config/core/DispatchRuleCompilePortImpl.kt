package dev.yidafu.kortex.dispatch.config.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.dispatch.api.CompiledRuleRef
import dev.yidafu.kortex.dispatch.api.ConditionNode
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.dispatch.api.DispatchDslStep
import dev.yidafu.kortex.dispatch.api.DispatchRuleCompilePort
import dev.yidafu.kortex.dispatch.api.ExpressionEvaluator
import dev.yidafu.kortex.dispatch.api.NodeDispatchDsl
import dev.yidafu.kortex.dispatch.api.NodeDispatchSpec
import dev.yidafu.kortex.dispatch.api.RunIf
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatchRuleStore
import dev.yidafu.kortex.dispatch.config.domain.table.ConditionNodeCarrier
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleSource
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleStatus
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStep
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStepsCarrier
import dev.yidafu.kortex.dispatch.core.DispatchErrorCodes
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Objects
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/*
 * 节点分派编译端口实现（R15-3——流程表单设计核心设计 §7.3 编译与版本 / §7.4 校验）：
 * - MANDATORY 同事务语义（§8.2）：本类零 @Transactional 零自开事务零自提交——调用方（流程域联合
 *   发布，R15-4 经 app 装配桥）单事务内直调，行写随调用方事务整体提交/回滚；
 * - rule_key = "ff:" + sha256(formKey:nodeKey) hex 前 32 位（35 字符 ≤ varchar(64)）——确定性稳定，
 *   节点 → 键映射由 release dispatchRefs 保留可追溯；
 * - 版本推进 = spec 内容三元（steps_json + 条件树 + 条件脚本，规范化载体编码）与该 rule_key 当前
 *   最新版本行比对：同 = 复用当前版本号（同版本重发幂等），异 = max+1 新版本行（取号含逻辑删除行，
 *   §7-15 口径）；
 * - 校验单源 NodeDispatchDsl.validateSpec（allowedVars=null = 变量越界臂随 Check19 表单快照字段集
 *   口径、编译端口跳过）+ 发布档注入脚本编译臂（condition_script 运行期同款 "evaluate" 入口求值底座）；
 *   条件拆分先行于形态校验——script 载体非标量等形态硬错在未拒收输入上就地聚合（校验逻辑零复制）；
 * - 任一节点失败全群聚合抛出（42253 问题列表随 data）+ 两段式（校验段先于任何仓写）——零行落库双保险；
 * - 多人策略/兜底链不进 rule 表（§7.3）——经 CompiledRuleRef 原词表值携带进 release dispatchRefs；
 * - enabled 词表 = 生命周期落点：true → PUBLISHED（解析参与），false → DISABLED（资产保留不参与，
 *   §2.4.7 状态正交语义）；复用路径状态漂移经 CAS 同步。
 */

/** 已解析的 DSL 与条件拆分产物；零 issue 才进持久化段。 */
private data class NodeCompileInput(
    val nodeName: String?,
    val dsl: DispatchDslSpec,
    val condition: ConditionNode?,
    val conditionScript: String?,
)

class DispatchRuleCompilePortImpl(
    private val store: DispatchRuleStore,
    private val evaluator: ExpressionEvaluator,
) : DispatchRuleCompilePort {
    override fun compileForRelease(
        formKey: String,
        nodeSpecs: List<NodeDispatchSpec>,
    ): List<CompiledRuleRef> {
        if (nodeSpecs.isEmpty()) return emptyList()
        // 校验段（纯读零仓写）：解析 → 条件拆分 → 形态校验逐节点聚合——任一 issue 即全群拒绝
        val issues = mutableListOf<String>()
        val validated = nodeSpecs.mapNotNull { spec -> validateNode(spec, issues) }
        rejectIssues(issues, FIELD_NODE_DISPATCH)
        // 持久化段（调用方事务内）：内容三元比对 → 复用当前版本 / max+1 新版本行
        return validated.map { input -> persistOne(formKey, input, ruleKeyOf(formKey, input.dsl.nodeKey)) }
    }

    override fun compileWorkOrderForRelease(
        formKey: String,
        spec: DispatchDslSpec,
    ): CompiledRuleRef? {
        val issues = mutableListOf<String>()
        val input = validateDsl("工单分派", spec, issues)
        rejectIssues(issues, FIELD_WORK_ORDER_DISPATCH)
        if (!spec.enabled) return null
        return persistOne(formKey, Objects.requireNonNull<NodeCompileInput>(input), workOrderRuleKeyOf(formKey))
    }

    private fun rejectIssues(
        issues: List<String>,
        field: String,
    ) {
        if (issues.isNotEmpty()) {
            throw KortexException(
                DispatchErrorCodes.DISPATCH_RULE_CONDITION_INVALID,
                "分派编译失败（${issues.size} 项）：${issues.joinToString("; ")}",
                issues.map { FieldIssue(field = field, message = it) },
            )
        }
    }

    /** 单节点校验段（解析 + 条件拆分 + 形态校验；任一臂失败即记 issue 并弃该节点产物） */
    private fun validateNode(
        spec: NodeDispatchSpec,
        issues: MutableList<String>,
    ): NodeCompileInput? {
        val dsl = parseDsl(spec, issues) ?: return null
        return validateDsl(spec.nodeName, dsl, issues)
    }

    private fun validateDsl(
        nodeName: String?,
        dsl: DispatchDslSpec,
        issues: MutableList<String>,
    ): NodeCompileInput? {
        val conditionPair =
            try {
                splitCondition(dsl.condition)
            } catch (ex: IllegalArgumentException) {
                issues += "节点 ${dsl.nodeKey} 条件形态非法（script 须为字符串字面量）：${ex.message}"
                return null
            }
        issues += NodeDispatchDsl.validateSpec(dsl, allowedVars = null, compile = ::compileConditionScript)
        return NodeCompileInput(nodeName, dsl, conditionPair.first, conditionPair.second)
    }

    /** DSL 解析（KJson 单例——未知键容忍随全局口径；失败聚合为该节点 issue） */
    private fun parseDsl(
        spec: NodeDispatchSpec,
        issues: MutableList<String>,
    ): DispatchDslSpec? =
        try {
            KJson.default.decodeFromString(DispatchDslSpec.serializer(), spec.specJson)
        } catch (ex: IllegalArgumentException) {
            issues += "节点 ${spec.nodeKey} kortex:dispatch DSL 解析失败：${ex.message}"
            null
        }

    /**
     * 条件两形态拆分（{"script": "..."} → condition_script；ConditionNode 词表树 → condition_json——
     * 两列互斥既有语义）。形态硬错（script 非标量 / 非词表树）= IAE 抛出，调用面就地聚合——本函数
     * 运行在校验段（未拒收输入），非 object 载体臂可达。
     */
    private fun splitCondition(element: JsonElement?): Pair<ConditionNode?, String?> {
        element ?: return null to null
        val script = (element as? JsonObject)?.get("script")?.jsonPrimitive?.contentOrNull
        if (script != null) return null to script
        return KJson.default.decodeFromJsonElement(ConditionNode.serializer(), element) to null
    }

    /** 脚本编译臂（D2 单栈——condition_script 运行期同款 "evaluate" 入口求值底座；null = 通过） */
    private fun compileConditionScript(script: String): String? = evaluator.compile(script, ENTRY_FUNCTION)

    /** 单节点落库（rule_key 确定性生成 → 内容三元比对 → 复用当前版本 / max+1 新版本行） */
    private fun persistOne(
        formKey: String,
        input: NodeCompileInput,
        ruleKey: String,
    ): CompiledRuleRef {
        val dsl = input.dsl
        val steps = dsl.steps.map(::toDispatchStep)
        val desiredStatus = if (dsl.enabled) DispatchRuleStatus.PUBLISHED else DispatchRuleStatus.DISABLED
        val latest = store.listVersions(ruleKey).firstOrNull()
        if (latest != null && sameContent(latest, steps, input.condition, input.conditionScript)) {
            // 同版本重发幂等：版本号复用；enabled 词表驱动的状态漂移 CAS 同步（内容不变仅生命周期挪动）
            if (latest.status != desiredStatus &&
                !store.casTransition(latest.id, latest.versionNo, desiredStatus, ACTOR, OffsetDateTime.now(ZoneOffset.UTC))
            ) {
                throw KortexException(ErrorCodes.VERSION_CONFLICT, "分派规则版本冲突（复用状态同步失败）：$ruleKey")
            }
            return refOf(dsl, ruleKey, latest.version)
        }
        val nextVersion = store.maxVersionIncludingDeleted(ruleKey) + 1
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        store.insert(
            DispatchRuleRow(
                id = 0,
                ruleKey = ruleKey,
                version = nextVersion,
                name = nameOf(formKey, input.nodeName, dsl.nodeKey),
                status = desiredStatus,
                source = DispatchRuleSource.CUSTOM,
                decisionVisible = false,
                steps = steps,
                inputVars = emptyList(),
                condition = input.condition,
                conditionScript = input.conditionScript,
                geoListKeys = null,
                effectiveFrom = null,
                effectiveTo = null,
                deleted = false,
                versionNo = 0,
                createBy = ACTOR,
                createTime = now,
                updateBy = ACTOR,
                updateTime = now,
            ),
        )
        return refOf(dsl, ruleKey, nextVersion)
    }

    /** 内容三元比对（steps/条件树/条件脚本——规范化载体编码，语义等价即等内容；运行期策略/兜底链不参与） */
    private fun sameContent(
        latest: DispatchRuleRow,
        steps: List<DispatchStep>,
        condition: ConditionNode?,
        conditionScript: String?,
    ): Boolean =
        DispatchStepsCarrier.encode(latest.steps) == DispatchStepsCarrier.encode(steps) &&
            ConditionNodeCarrier.encode(latest.condition) == ConditionNodeCarrier.encode(condition) &&
            latest.conditionScript == conditionScript

    /** DSL 步骤 → 规则领域步骤（typeKey 归一小写连字符——运行期 registrar lookup 同语义） */
    private fun toDispatchStep(step: DispatchDslStep): DispatchStep =
        DispatchStep(
            dispatcher = NodeDispatchDsl.normalizeDispatcher(step.dispatcher),
            // 校验段保证 config 为 object / null / JSON null（免配置类 / 全部留空）——安全转型归 null；
            // 分派器取值助手全 null 安全（原「非空 object 直转」随一期降级解除退役）
            config = step.config as? JsonObject,
            op = StepOp.valueOf(step.op),
            runIf = RunIf.valueOf(step.runIf),
        )

    /** CompiledRuleRef（multiPersonStrategy/fallbackChain 原词表值直带——不进 rule 表） */
    private fun refOf(
        dsl: DispatchDslSpec,
        ruleKey: String,
        version: Int,
    ): CompiledRuleRef =
        CompiledRuleRef(
            nodeKey = dsl.nodeKey,
            ruleKey = ruleKey,
            ruleVersion = version,
            multiPersonStrategy = dsl.multiPersonStrategy,
            fallbackChain = dsl.fallbackChain.orEmpty(),
        )

    /** 人读名（§7.3——nodeName 缺席回落 nodeKey） */
    private fun nameOf(
        formKey: String,
        nodeName: String?,
        nodeKey: String,
    ): String = "流程表单 $formKey / ${nodeName ?: nodeKey}"

    companion object {
        /** 系统主体盖戳（联合发布无用户 actor 形参——设计态 seeder 同口径） */
        private const val ACTOR = "system"

        /** 条件脚本入口函数（condition_script 运行期求值同款——RuleResolver / EXPRESSION 分派器同值） */
        private const val ENTRY_FUNCTION = "evaluate"

        /** rule_key 哈希截断位（"ff:" + 32 hex = 35 字符，§7.3） */
        private const val RULE_KEY_HASH_CHARS = 32

        /** 编译失败 FieldIssue 字段位（问题列表分组锚） */
        private const val FIELD_NODE_DISPATCH = "nodeDispatch"
        private const val FIELD_WORK_ORDER_DISPATCH = "workOrderDispatch"

        internal const val WORK_ORDER_RULE_PREFIX = "ff-wo:"

        /** 每个表单独立于节点 rule_key，且不受配置内容或承载键影响。 */
        fun workOrderRuleKeyOf(formKey: String): String = WORK_ORDER_RULE_PREFIX + keyDigest(formKey)

        /** rule_key 确定性生成（"ff:" + sha256(formKey:nodeKey) hex 前 32 位——负字节 and 0xFF 口径防符号扩展） */
        fun ruleKeyOf(
            formKey: String,
            nodeKey: String,
        ): String = "ff:" + keyDigest("$formKey:$nodeKey")

        private fun keyDigest(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            val hex = digest.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
            return hex.take(RULE_KEY_HASH_CHARS)
        }
    }
}
