package dev.yidafu.kortex.audit.core.query

import dev.yidafu.kortex.audit.api.AuditRolePort
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/*
 * AuditRolePort 域内缺省实现（审计域核心设计 §2-1-5 / §2-10 端口表）：恒 false → 数据视角恒
 * PARTICIPANT（安全缺省窄面——审计员判定端口化，装配层绑定人员组织域角色面 D24 时经
 * @ConditionalOnMissingBean 退位，不阻断装配）。降级语义与 common 侧 NoOpAuditRecorder
 * 装配形态对称（§2-1-3：Impl bean 装配优先，缺席降级不阻断）。
 */

/** 缺省适配器：恒非审计员（PARTICIPANT 安全缺省） */
object DefaultAuditRoleAdapter : AuditRolePort {
    override fun isAuditor(): Boolean = false
}

/** 装配面：绑定侧真实现（人员组织域角色面）优先；缺席落缺省——不阻断 */
@Configuration(proxyBeanMethods = false)
class AuditRoleAdapterConfiguration {
    @Bean
    @ConditionalOnMissingBean(AuditRolePort::class)
    fun defaultAuditRoleAdapter(): AuditRolePort = DefaultAuditRoleAdapter
}
