package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.flow.api.ApprovalTemplateReadPort
import dev.yidafu.kortex.runtime.api.WoGateWords
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

/*
 * #20 闸位审批键存在性校验（表单域核心设计 §4.11.13-二/九补全三-1——发布期存在性闸；Check15 SLA 键
 * 同型姊妹闸）：发布配置声明 publishConfig.**approvalGates 数组逐项**（中后置闸位声明——本设计新增面）
 * 引用的审批模板流程定义必须「引用存在 + 已发布 + 未挂起」（经 ApprovalTemplateReadPort 跨域端口，
 * 域间零编译依赖；kortex-flow 供给域 @Component 直挂）。声明即失效不如发布即拦截（#14/#15 同款
 * 口径），三验任一不满足 = ERROR 阻断发布。无声明键 = 跳过；端口 bean 缺位（flow 域未装配）且声明
 * 键在场 = fail-closed ERROR（发布面不静默放行——Check15 先例）。
 *
 * **PRE approvalKey 不入本闸**（§4.11.13-九补全三-1 落码批回归修正——R15-6 联合发布形态下
 * approvalKey = 表单自有流程 def 的自引用键，其「已发布」在联合发布事务内 3c 步才成立，3b 表单校验
 * 先于 3c 流程版本落库，三验前置必然误拦；PRE 键校验权威 = 流程侧发布管线）。
 */
@Component
class Check20GateKeys(
    // 无缺省值——缺省参合成 $default 构造体 Spring 直注路径运行期不可达（Check15 同款）；
    // required=false 缺 bean 时注入 null = fail-closed 臂
    @Autowired(required = false) private val templates: ApprovalTemplateReadPort?,
) : FormPublishCheck {
    override val order: Int = 20

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        val config = ctx.def.publishConfig
        // 显式 for 循环 + 逐条 add（forEach/buildList 合成迭代臂 JaCoCo 残差——kortex-design 双百零钉版
        // 口径下取直测面全量形态）。PRE approvalKey 不入本闸（类头注——联合发布自引用键的「已发布」
        // 随事务内 3c 才成立，三验前置必然误拦 R15-6 形态）。
        val declared = mutableListOf<Pair<String, String>>()
        for (gate in config.approvalGates) {
            declared.add(gate.approvalKey to gate.gate)
        }
        val distinct = declared.distinctBy { it.first }
        if (distinct.isEmpty()) return emptyList()
        val port = templates
        return if (port != null) {
            distinct.flatMap { (defKey, gate) ->
                val ref = port.templateRefOf(defKey)
                when {
                    ref == null -> listOf(issue(gate, defKey, DEF_ABSENT))
                    ref.status != WoGateWords.STATUS_PUBLISHED -> listOf(issue(gate, defKey, NOT_PUBLISHED))
                    ref.suspended -> listOf(issue(gate, defKey, SUSPENDED))
                    else -> emptyList()
                }
            }
        } else {
            distinct.map { (_, gate) -> issue(gate, DECLARED_KEY_REDACTED, PORT_ABSENT) }
        }
    }

    private fun issue(
        gate: String,
        defKey: String,
        reason: String,
    ): PublishIssueValue = PublishIssueValue.error(CHECK_ID, "闸位[$gate] 审批模板键未就绪：$defKey（$reason）")

    companion object {
        const val CHECK_ID = "20"
        private const val DEF_ABSENT = "流程定义查无此键（引用存在性）——发布期存在性闸 §4.11.13"
        private const val NOT_PUBLISHED = "定义无已发布版本（已发布性）——发布期存在性闸 §4.11.13"
        private const val SUSPENDED = "定义已挂起——发布期存在性闸 §4.11.13"
        private const val PORT_ABSENT = "流程域模板读端口缺位（未装配），声明键无法验证——发布期存在性闸 fail-closed §4.11.13"

        /** fail-closed 臂键值掩码（端口缺位时无逐键证据面——declared 集非空即产出，detail 携闸位面） */
        private const val DECLARED_KEY_REDACTED = "(declared)"
    }
}
