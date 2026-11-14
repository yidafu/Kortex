package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.sla.api.SlaPolicyExistencePort
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

/*
 * #15 SLA 策略键存在性校验（表单域核心设计 §4.5 发布期存在性闸；2026-11-14 评审收口批落码——
 * Check14 明示跨域排除面的姊妹闸）：发布配置声明（publish_config 列）slaKey / escalationKey
 * 引用的策略资产必须在 SLA 域注册表在场（kx_sla_policy / kx_escalation_policy——经
 * SlaPolicyExistencePort 跨域端口，域间零编译依赖）；声明即失效不如发布即拦截（#14 同款口径），
 * 未在场 = ERROR。存在性闸非可用性闸——停用策略在注册表即通过（停用缺位退化由运行期
 * resolveEnabled null 承接）。无声明键 = 跳过；端口 bean 缺位（SLA 域未装配）且声明键在场 =
 * fail-closed ERROR（发布面不静默放行——装配完备期为恒过快路径）。
 */
@Component
class Check15SlaPolicyKeys(
    // 无缺省值——缺省参合成 $default 构造体 Spring 直注路径运行期不可达（DocumentSummaryService C9 残差同款）；
    // required=false 缺 bean 时注入 null = fail-closed 臂
    @Autowired(required = false) private val existence: SlaPolicyExistencePort?,
) : FormPublishCheck {
    override val order: Int = 15

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        val config = ctx.def.publishConfig
        val slaKeys = listOfNotNull(config.slaKey)
        val escalationKeys = listOfNotNull(config.escalationKey)
        if (slaKeys.isEmpty() && escalationKeys.isEmpty()) return emptyList()
        val port = existence
        return if (port != null) {
            port.missingSlaKeys(slaKeys).map { issue("SLA 策略", it, REGISTER_ABSENT) } +
                port.missingEscalationKeys(escalationKeys).map { issue("升级链", it, REGISTER_ABSENT) }
        } else {
            slaKeys.map { issue("SLA 策略", it, PORT_ABSENT) } + escalationKeys.map { issue("升级链", it, PORT_ABSENT) }
        }
    }

    /** 声明键未在场 issue（fail-closed 臂与注册表缺席臂共用形，reason 区分证据面） */
    private fun issue(
        label: String,
        key: String,
        reason: String,
    ): PublishIssueValue = PublishIssueValue.error(CHECK_ID, "${label}键未在场：$key（$reason）")

    companion object {
        const val CHECK_ID = "15"
        private const val REGISTER_ABSENT = "SLA 资产注册表查无此键——发布期存在性闸 §4.5"
        private const val PORT_ABSENT = "SLA 域存在性端口缺位（未装配），声明键无法验证——发布期存在性闸 fail-closed §4.5"
    }
}
