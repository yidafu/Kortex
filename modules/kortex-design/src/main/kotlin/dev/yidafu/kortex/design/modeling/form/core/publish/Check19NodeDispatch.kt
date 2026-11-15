package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.modeling.form.core.port.ScriptEvaluator
import dev.yidafu.kortex.dispatch.api.DispatcherTypeRegistryPort
import dev.yidafu.kortex.dispatch.api.NodeDispatchDsl
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

/*
 * #19 节点分派校验（R15-3——流程表单设计核心设计 §8.1 行 19 / §7.4 八臂，checkId=19，step="6" 分派口径）：
 * ① 用户任务节点无分派配置 ERROR（须有 ≥1 原子分派器步骤；enabled=false 同判——停用即无办理人来源）；
 * ② 分派器类型未注册/停用 ERROR（DispatcherTypeRegistryPort——dispatch 模块缺位 = 臂跳过诚实降级，
 *   @Autowired(required=false)；归一经 NodeDispatchDsl.normalizeDispatcher 单源）；
 * ③–⑦ 步骤 op/runIf 封闭集 / 条件表达式编译失败〔QuickJS 编译注入——ScriptEvaluator 与 #9 同底座〕/
 *   变量越界〔引用集 = 表单快照字段键 + kx:* 白名单〕/ INTERSECT 首步 / 多人策略·兜底链封闭集 /
 *   config 缺必填（configSchema 词表一期降级为非空 object）——全部经 NodeDispatchDsl.validateSpec
 *   单源（发布档口径：compile 注入 + allowedVars = ctx 字段键集；禁双源）；
 * ⑧ 兜底链全空 WARN（运行时落「未分配」队列，不阻断发布）。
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
        if (ctx.tableGroup.isEmpty() || ctx.userTasks.isEmpty()) return emptyList()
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
            // ③–⑦ validateSpec 单源（空 steps 臂已前置 continue 不会触发；compile 注入发布档口径）
            for (message in NodeDispatchDsl.validateSpec(spec, allowedVars) { source -> scripts.compile(source) }) {
                issues += issue(message, node)
            }
            // ② 分派器类型注册臂（registry 缺位 = 跳过）
            if (registered != null) {
                for (step in spec.steps) {
                    if (NodeDispatchDsl.normalizeDispatcher(step.dispatcher) !in registered) {
                        issues += issue("分派器类型未注册/停用：${step.dispatcher}", node)
                    }
                }
            }
            // ⑧ 兜底链全空 WARN（运行时落「未分配」队列，不阻断发布）
            if (spec.fallbackChain.isNullOrEmpty()) {
                issues +=
                    PublishIssueValue(
                        CHECK_ID,
                        "WARN",
                        null,
                        "兜底链全空（候选耗尽将落「未分配」队列，不阻断发布）：$node",
                        step = STEP,
                        nodeKey = node,
                    )
            }
        }
        return issues
    }

    /** 分派面 issue（step="6" 分派步骤口径——§8.1 issue 定位结构） */
    private fun issue(
        message: String,
        nodeKey: String,
    ): PublishIssueValue = PublishIssueValue(CHECK_ID, "ERROR", null, message, step = STEP, nodeKey = nodeKey)

    companion object {
        const val CHECK_ID = "19"
        const val STEP = "6"
    }
}
