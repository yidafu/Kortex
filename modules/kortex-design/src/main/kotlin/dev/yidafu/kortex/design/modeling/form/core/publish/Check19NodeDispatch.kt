package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.modeling.form.core.port.ScriptEvaluator
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.dispatch.api.DispatchDslStep
import dev.yidafu.kortex.dispatch.api.DispatcherTypeRegistryPort
import dev.yidafu.kortex.dispatch.api.NodeDispatchDsl
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

/*
 * #19 节点分派校验（R15-3——流程表单设计核心设计 §8.1 行 19 / §7.4 八臂，checkId=19，step="6" 分派口径）：
 * ① 用户任务节点无分派配置 ERROR（须有 ≥1 原子分派器步骤；enabled=false 同判——停用即无办理人来源）；
 * ② 分派器类型未注册/停用 ERROR（DispatcherTypeRegistryPort——dispatch 模块缺位 = 臂跳过诚实降级，
 *   @Autowired(required=false)；归一经 NodeDispatchDsl.normalizeDispatcher 单源）；
 * ③–⑦ 步骤 op/runIf 封闭集 / 条件表达式编译失败〔QuickJS 编译注入——ScriptEvaluator 与 #9 同底座〕/
 *   变量越界〔引用集 = 表单快照字段键 + kx:* 白名单〕/ INTERSECT 首步 / 多人策略·兜底链封闭集 /
 *   config 须为 object（空对象合法——configSchema 全部键可选，免配置类即空对象）——全部经 NodeDispatchDsl.validateSpec
 *   单源（发布档口径：compile 注入 + allowedVars = ctx 字段键集；禁双源）；
 * ⑧ 兜底链未声明 ERROR（S1 批——声明链已是运行期权威执行序，空声明 = 把本节点兜底意图交给内置
 *   五级链，动态来源须显式表态）——仅当候选来源可能为空（动态检索）时才拦截；
 *   静态非空来源（person 指名非空）候选在分派器步恒通过存在性过滤，兜底链空属正常配置，静默
 *   （10100 族「审核人 = 指名具体人」不再每个节点背一条噪声 WARN）。形态判定收窄（2026-12-06 评审 F3）：
 *   数组含空白串 / null / 非字符串项 = 保守视为可耗尽照常告警；指名用户的后续离职 / 请假耗尽属存续期风险，
 *   本判定只覆盖建态时点形态（运行期 ActiveSafetyNet 兜底 + degraded 审计可见）。
 * 独立表单零回归：表组空（非流程表单）或未绑流程（userTasks 空）= 本检查跳过。
 */
@Component
class Check19NodeDispatch(
    private val scripts: ScriptEvaluator,
    /** dispatch 模块缺位（独立 design 运行面）= null：类型注册臂跳过（诚实降级注记如头注②） */
    @Autowired(required = false) private val dispatcherTypes: DispatcherTypeRegistryPort?,
) : FormPublishCheck {
    override val order: Int = 19

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        val workOrderIssues =
            ctx.def.woDispatchSpec
                ?.let { checkWorkOrder(it, ctx.rows) }
                .orEmpty()
        if (ctx.tableGroup.isEmpty() || ctx.userTasks.isEmpty()) return workOrderIssues
        val issues = mutableListOf<PublishIssueValue>()
        val allowedVars = ctx.rows.map { it.fieldKey }.toSet()
        val registered = dispatcherTypes?.registered()
        val specByNode = ctx.nodeDispatchSpecs.associateBy { it.nodeKey }

        for (node in ctx.userTasks) {
            val spec = specByNode[node]
            if (spec == null || !spec.enabled || spec.steps.isEmpty()) {
                issues += issue("用户任务节点无分派配置（须有 ≥1 原子分派器步骤）", node)
                continue
            }
            issues += checkSpec(spec, allowedVars, registered).map { issue(it, node) }
        }
        return issues + workOrderIssues
    }

    /** 工单族与节点共享校验，但只允许工单主表/表单主段变量，不引用任务节点。 */
    fun checkWorkOrder(
        spec: DispatchDslSpec,
        rows: List<FormFieldRow>,
    ): List<PublishIssueValue> {
        val allowedVars =
            rows
                .filter { !it.deprecated && it.parentFieldKey == null && it.dataType != FieldKeySpecs.DATA_TYPE_SUBTABLE }
                .mapTo(WORK_ORDER_FIELDS.toMutableSet()) { it.fieldKey }
        val condition = spec.condition
        val invalidCondition = condition != null && (condition !is JsonObject || hasInvalidScript(condition))
        return buildList {
            if (!spec.enabled) add(issue("工单族分派不可停用；不配置时请清除草稿", null))
            if (invalidCondition) add(issue("工单族分派条件须为条件对象或包含字符串脚本的对象", null))
            val validated = if (invalidCondition) spec.copy(condition = null) else spec
            addAll(checkSpec(validated, allowedVars, dispatcherTypes?.registered()).map { issue(it, null) })
        }
    }

    // 共享 DSL 读取 script 前要求 primitive；拒绝 JSON 数组/对象等而非让转换异常变成 500。
    private fun hasInvalidScript(condition: JsonObject): Boolean =
        "script" in condition && (condition["script"] as? JsonPrimitive)?.isString != true

    private fun checkSpec(
        spec: DispatchDslSpec,
        allowedVars: Set<String>,
        registered: Set<String>?,
    ): List<String> =
        buildList {
            addAll(NodeDispatchDsl.validateSpec(spec, allowedVars, scripts::compile))
            if (registered != null) {
                for (step in spec.steps) {
                    if (NodeDispatchDsl.normalizeDispatcher(step.dispatcher) !in registered) {
                        add("分派器类型未注册/停用：${step.dispatcher}")
                    }
                }
            }
            if (spec.fallbackChain.isNullOrEmpty() && hasDepletableSource(spec)) {
                add("兜底链未声明（动态候选来源须显式声明级别序；空 = 依赖内置五级链，本节点兜底意图不可见）：${spec.nodeKey}")
            }
        }

    /**
     * 兜底链必要性：任一步骤的候选来源「可能耗尽」（动态检索：org/role/crew/skill/region-mapping…）
     * 即为 true；全部步骤都是静态非空来源（指名人员非空白）时为 false。
     */
    private fun hasDepletableSource(spec: DispatchDslSpec): Boolean = spec.steps.any { step -> !isStaticSource(step) }

    /**
     * 静态非空来源判定（评审 F3 收窄 + F4 摘死键）：usernames / target_username 为 JSON 数组时须
     * 全部项为非空白字符串——形态垃圾（空白串 / null / 非字符串项）保守视为可耗尽照常告警；
     * 曾有的 fieldKey/field 必填字段臂摘除——12 类分派器 configSchema 无此键消费方，存在期只产生
     * false-suppression（消费方随分派域注册表端口批就位后再议）。
     */
    private fun isStaticSource(step: DispatchDslStep): Boolean {
        val config = step.config as? JsonObject ?: return false
        val declared = config["usernames"] ?: config["target_username"] ?: return false
        if (declared is JsonPrimitive) return !declared.contentOrNull.isNullOrBlank()
        if (declared !is JsonArray) return false
        // all 在前 + isNotEmpty 在后：stdlib all 的 isEmpty 快路（前置 isNotEmpty 守卫下恒不可达的
        // 死臂——kover-100 手册「库内联死防御臂」族）经换序变为可达臂；空数组语义不变（false = 可耗尽）
        return declared.all { it is JsonPrimitive && !it.contentOrNull.isNullOrBlank() } && declared.isNotEmpty()
    }

    /** 分派面 issue（step="6" 分派步骤口径——§8.1 issue 定位结构） */
    private fun issue(
        message: String,
        nodeKey: String?,
    ): PublishIssueValue = PublishIssueValue(CHECK_ID, "ERROR", null, message, step = STEP, nodeKey = nodeKey)

    companion object {
        const val CHECK_ID = "19"
        const val STEP = "6"
        private val WORK_ORDER_FIELDS = setOf("title", "priority", "deadlineAt", "woTypeCode")
    }
}
