package dev.yidafu.kortex.runtime.formdata.infra.port

import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchOutcome
import dev.yidafu.kortex.runtime.api.DeptRef
import dev.yidafu.kortex.runtime.api.ExtensionApproverApi
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.OrgMembershipPort
import dev.yidafu.kortex.runtime.api.SlaDocumentClockPort
import dev.yidafu.kortex.runtime.api.WorkOrderApprovalPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchTrigger
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/*
 * 运行态端口缺省装配（A4「stub 落池」——§4.11.9 端口族的降级面，@ConditionalOnMissingBean
 * 让位真实实现）：分派 stub = 空结果（落兜底池保持待分派——切片 B 换真 WorkOrderDispatchAdapter）；
 * SLA 时钟 no-op（C4 换真）；审批缺席（D 换真）；组织端口绿地语义（W 批换真——池成员恒 false、
 * 在职恒 true 不阻塞建单）。
 */

@Configuration(proxyBeanMethods = false)
class RuntimePortDefaults {
    /** 分派 stub 落池：恒空结果（无候选 → 落兜底池待人工调度，§4.11.6 结果应用 3） */
    @Bean
    @ConditionalOnMissingBean(WorkOrderDispatchPort::class)
    fun stubWorkOrderDispatchPort(): WorkOrderDispatchPort =
        object : WorkOrderDispatchPort {
            override fun resolveForWorkOrder(trigger: WorkOrderDispatchTrigger): WorkOrderDispatchOutcome =
                WorkOrderDispatchOutcome(
                    decisionId = null,
                    assigneeKey = null,
                    poolKey = null,
                    candidates = emptyList(),
                    degraded = true,
                    fallbackLevel = "STUB",
                )
        }

    /** SLA 时钟 no-op（kortex-sla 装配后 @ConditionalOnMissingBean 让位真实现——本 stub 不算不判不造值） */
    @Bean
    @ConditionalOnMissingBean(SlaDocumentClockPort::class)
    fun noOpSlaClock(): SlaDocumentClockPort =
        object : SlaDocumentClockPort {
            override fun onCreated(
                businessKey: String,
                deadlineAt: String?,
                startedAt: String,
                slaKey: String?,
                docStatus: String,
            ) = Unit

            override fun onApproved(businessKey: String) = Unit

            override fun onProcessingStarted(businessKey: String) = Unit

            override fun onTransferred(businessKey: String) = Unit

            override fun onClosed(
                businessKey: String,
                docStatus: String,
            ) = Unit

            override fun onDeadlineExtended(
                businessKey: String,
                newDeadlineAt: String,
            ) = Unit

            override fun arm(
                businessKey: String,
                expectedResponseAt: String?,
            ) = Unit

            override fun disarm(businessKey: String) = Unit

            override fun expectedResponseAt(businessKey: String): String? = null
        }

    /** 审批缺席：不建闸位审批实例（闸位编排调起即视同已发起——闸位行已落，结论事件缺位期由闸位行状态承载） */
    @Bean
    @ConditionalOnMissingBean(WorkOrderApprovalPort::class)
    fun absentApprovalPort(): WorkOrderApprovalPort =
        object : WorkOrderApprovalPort {
            override fun start(request: dev.yidafu.kortex.runtime.api.GateStartApproval) = Unit

            override fun withdrawGate(
                approvalInstanceId: String,
                actor: String,
            ) = Unit
        }

    /** 快照读端口缺席 stub：app 装配层桥 design 域前，调用即显式失败（不静默造空快照） */
    @Bean
    @ConditionalOnMissingBean(FormSnapshotApi::class)
    fun absentFormSnapshotApi(): FormSnapshotApi =
        object : FormSnapshotApi {
            override fun publishedSnapshot(formKey: String): dev.yidafu.kortex.runtime.api.PublishedSnapshot =
                error("FormSnapshotApi 未装配（app 装配层桥 design 域适配器缺失）")

            override fun snapshotOf(businessKey: String): dev.yidafu.kortex.runtime.api.PublishedSnapshot =
                error("FormSnapshotApi 未装配（app 装配层桥 design 域适配器缺失）")
        }

    /** 工单元数据端口缺席 stub：同上（前缀解析面——WoTypeAdapter 随 app 装配） */
    @Bean
    @ConditionalOnMissingBean(dev.yidafu.kortex.runtime.api.WoTypeApi::class)
    fun absentWoTypeApi(): dev.yidafu.kortex.runtime.api.WoTypeApi =
        object : dev.yidafu.kortex.runtime.api.WoTypeApi {
            override fun getPrefixByForm(formKey: String): String? = error("WoTypeApi 未装配（app 装配层桥 design 域适配器缺失）")
        }

    /** 组织端口绿地语义：池成员恒 false（POOL 可见域为空）、在职恒 true（不阻塞建单） */
    @Bean
    @ConditionalOnMissingBean(OrgMembershipPort::class)
    fun greenFieldOrgMembership(): OrgMembershipPort =
        object : OrgMembershipPort {
            override fun isPoolMember(
                poolKey: String,
                actor: String,
            ): Boolean = false

            override fun poolsOf(actor: String): List<String> = emptyList()

            override fun deptSubtreeOf(actor: String): List<String> = emptyList()

            override fun isActive(actor: String): Boolean = true

            override fun superiorOf(actor: String): String? = null

            override fun deptOf(actor: String): DeptRef? = DeptRef("ROOT", "未解析部门")
        }

    /** 延期审批人缺省解析链（DEFAULT_SUPERIOR）：当前处理人直属上级；缺位 = 空集阻断（无静默自批） */
    @Bean
    @ConditionalOnMissingBean(ExtensionApproverApi::class)
    fun defaultExtensionApprover(
        orgPort: OrgMembershipPort,
        orderRepo: dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository,
    ): ExtensionApproverApi =
        object : ExtensionApproverApi {
            override fun resolveApprovers(
                businessKey: String,
                dispatchRuleKey: String?,
            ): List<String> {
                if (dispatchRuleKey != null) return emptyList() // 规则键声明走分派域规则——缺省装配不解析即阻断
                val handler = orderRepo.findByBusinessKey(businessKey)?.handlerActor ?: return emptyList()
                return listOfNotNull(orgPort.superiorOf(handler))
            }
        }
}
