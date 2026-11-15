package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.modeling.form.core.flowform.NODE_BINDING_MODES
import org.springframework.stereotype.Component

/*
 * #18 节点 × 块绑定校验（R15-3——流程表单设计核心设计 §8.1 行 18 / §6.2 六臂，checkId=18 severity
 * 逐臂定级，step="5" 绑定口径）：
 * ① 用户任务节点未绑块 ERROR（每个 userTask ≥1 块，R13-f）；
 * ② 引用块不在块目录 ERROR（块 key ∈ 目标 form_version blocks——此处草稿 blocks 段同源）；
 * ③ 模式非法 ERROR（VIEW/EDIT 封闭集）；④ 绑定块为空数组 ERROR（等价未绑定）；
 * ⑤ 未绑定块 WARN（某块未被任何节点引用——仅 START/HISTORY 可见，提示非错误）；
 * ⑥ FOLLOW_LATEST 新块 WARN——一期注记跳过（白名单安全方向 R13：新版本新增块默认不出现在已发布
 * 节点，发布期无「已发布节点」前版本可比对，随 R15-4 联合发布批复评）。
 * START 隐式绑全量块全编辑 / HISTORY 隐式全量只读（R13-e）——都不需要配置，本检查不校验。
 * 独立表单零回归：表组空（非流程表单）或未绑流程（userTasks 空）= 本检查跳过。
 */
@Component
class Check18NodeBindings : FormPublishCheck {
    override val order: Int = 18

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        if (ctx.tableGroup.isEmpty() || ctx.userTasks.isEmpty()) return emptyList()
        val issues = mutableListOf<PublishIssueValue>()
        val knownBlocks = ctx.blocks.map { it.blockKey }.toSet()
        val referencedBlocks = HashSet<String>()
        val boundNodes = HashSet<String>()

        for (binding in ctx.nodeBindings) {
            boundNodes += binding.nodeKey
            if (binding.blocks.isEmpty()) {
                issues += error("节点绑定块为空数组（等价未绑定）：${binding.nodeKey}", nodeKey = binding.nodeKey)
                continue
            }
            for (block in binding.blocks) {
                if (block.mode !in NODE_BINDING_MODES) {
                    issues +=
                        error(
                            "绑定模式非法（VIEW/EDIT 封闭集）：${binding.nodeKey} × ${block.blockKey} = ${block.mode}",
                            nodeKey = binding.nodeKey,
                            blockKey = block.blockKey,
                        )
                }
                if (block.blockKey !in knownBlocks) {
                    issues +=
                        error(
                            "引用块不在块目录：${binding.nodeKey} → ${block.blockKey}",
                            nodeKey = binding.nodeKey,
                            blockKey = block.blockKey,
                        )
                } else {
                    referencedBlocks += block.blockKey
                }
            }
        }
        // ① 用户任务未绑块（绑定语义 = 在 nodeBindings 中出现且 ≥1 块；空数组已在臂④独立报）
        for (node in ctx.userTasks) {
            if (node !in boundNodes) issues += error("用户任务节点未绑块（R13-f——每用户任务 ≥1 块）：$node", nodeKey = node)
        }
        // ⑤ 未绑定块 WARN（某块未被任何节点引用——仅 START/HISTORY 可见）
        for (block in ctx.blocks) {
            if (block.blockKey !in referencedBlocks) {
                issues +=
                    PublishIssueValue(
                        CHECK_ID,
                        "WARN",
                        null,
                        "块未被任何节点绑定（仅发起/历史视图可见）：${block.blockKey}",
                        step = STEP,
                        blockKey = block.blockKey,
                    )
            }
        }
        return issues
    }

    /** 绑定面 issue（step="5" 绑定步骤口径——§8.1 issue 定位结构） */
    private fun error(
        message: String,
        nodeKey: String,
        blockKey: String? = null,
    ): PublishIssueValue = PublishIssueValue(CHECK_ID, "ERROR", null, message, step = STEP, blockKey = blockKey, nodeKey = nodeKey)

    companion object {
        const val CHECK_ID = "18"
        const val STEP = "5"
    }
}
