package dev.yidafu.kortex.sla.infra

import dev.yidafu.kortex.sla.api.SlaPolicyExistencePort
import dev.yidafu.kortex.sla.policy.domain.repository.EscalationPolicyRepository
import dev.yidafu.kortex.sla.policy.domain.repository.SlaPolicyRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/*
 * SLA 策略资产存在性端口生产实现（2026-11-14 评审收口批——发布期存在性闸 SLA 侧生产臂；
 * 消费 = kortex-design 发布校验 #15 Check15SlaPolicyKeys）：
 * 声明键直查两注册表键位（kx_sla_policy / kx_escalation_policy——键 UQ 权威，物理删即退场）；
 * 存在性闸非可用性闸——停用行在注册表即在场（停用缺位退化由运行期 resolveEnabled 承接，
 * SLA域核心设计 §2.4）。
 */
@Component
class SlaPolicyExistenceAdapter(
    private val slaPolicyRepository: SlaPolicyRepository,
    private val escalationPolicyRepository: EscalationPolicyRepository,
) : SlaPolicyExistencePort {
    @Transactional(readOnly = true)
    override fun missingSlaKeys(keys: Collection<String>): Set<String> = keys.filter { slaPolicyRepository.findByKey(it) == null }.toSet()

    @Transactional(readOnly = true)
    override fun missingEscalationKeys(keys: Collection<String>): Set<String> =
        keys.filter { escalationPolicyRepository.findByKey(it) == null }.toSet()
}
