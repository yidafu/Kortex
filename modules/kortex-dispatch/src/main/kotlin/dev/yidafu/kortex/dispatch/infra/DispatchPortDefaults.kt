package dev.yidafu.kortex.dispatch.infra

import dev.yidafu.kortex.dispatch.api.DispatchConfigSource
import dev.yidafu.kortex.dispatch.api.DispatchEvent
import dev.yidafu.kortex.dispatch.api.DispatchEventPublisher
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.dispatch.api.TaskSnapshot
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/*
 * 管道端口缺省装配（§2.4.5 端口表）：
 * - TaskAssignmentPort = 降级注入缺位形态（NoOp：写回仅留痕、getTask 恒 null——决策日志
 *   兜底可见；真实适配器随流程域任务面落码批接入，§7-8）；
 * - DispatchEventPublisher = Spring 事件 afterCommit 尽力而为档（outbox 持久化档随消息域
 *   N1 升档，端口不变）；
 * - DispatchConfigSource = 平台缺省档（@ConfigurationProperties 动态档随配置面落码——
 *   键面 §2.8，三级解析语义 K2 起步恒 rule）。
 */

@Configuration
class DispatchPortDefaults {
    @Bean
    @ConditionalOnMissingBean(TaskAssignmentPort::class)
    fun noOpTaskAssignmentPort(): TaskAssignmentPort =
        object : TaskAssignmentPort {
            override fun setVariables(
                instanceId: String,
                variables: Map<String, Any?>,
            ) = Unit

            override fun addCandidatesIfUnclaimed(
                taskId: String,
                users: List<String>,
                groupKey: String?,
            ): Boolean = true

            override fun addCandidateUser(
                taskId: String,
                username: String,
            ) = Unit

            override fun addCandidateGroup(
                taskId: String,
                groupKey: String,
            ) = Unit

            override fun removeCandidateUser(
                taskId: String,
                username: String,
            ) = Unit

            override fun setAssignee(
                taskId: String,
                username: String,
            ) = Unit

            override fun getTask(taskId: String): TaskSnapshot? = null
        }

    @Bean
    @ConditionalOnMissingBean(DispatchEventPublisher::class)
    fun springDispatchEventPublisher(): DispatchEventPublisher =
        object : DispatchEventPublisher {
            override fun publishAfterCommit(event: DispatchEvent) {
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    TransactionSynchronizationManager.registerSynchronization(
                        object : TransactionSynchronization {
                            override fun afterCommit() {
                                // 尽力而为档：事件丢失 = 决策表聚合权威自愈（§2.6）
                            }
                        },
                    )
                }
                // VT/无事务上下文即时档：无注册面（审计通道随 N1 outbox 升档）
            }
        }

    @Bean
    @ConditionalOnMissingBean(DispatchConfigSource::class)
    fun defaultDispatchConfigSource(): DispatchConfigSource =
        object : DispatchConfigSource {
            override fun resolveStrategy(defKey: String?): String = "RULE"

            override fun ruleBudgetMs(): Long = DEFAULT_RULE_BUDGET_MS

            override fun capacityEnabled(): Boolean = false

            override fun capacityMetric(): String = "IN_FLIGHT"

            override fun capacityMaxInFlight(): Int = DEFAULT_CAPACITY_MAX_IN_FLIGHT

            override fun capacityExempt(): Boolean = true

            override fun maskKeys(): List<String> = emptyList()
        }

    companion object {
        const val DEFAULT_RULE_BUDGET_MS = 500L
        const val DEFAULT_CAPACITY_MAX_IN_FLIGHT = 20
    }
}
