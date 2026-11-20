package dev.yidafu.kortex.flow.infra

import dev.yidafu.kortex.flow.api.ApprovalTemplateReadPort
import dev.yidafu.kortex.flow.api.ApprovalTemplateRef
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import org.springframework.stereotype.Component

/*
 * 审批模板定义读适配器（§4.11.13-九补全三-1——发布校验第二十号 Check20GateKeys 跨域存在性闸供给源；
 * @Component 组件扫描直挂——FlowFormReleaseRepository 同款供给域形态，设计域零编译依赖经 kortex-api
 * 接口消费）。事务语义：只读直查（发布校验链只读面调用，事务上下文由调用方携带——Exposed DSL 无事务
 * 上下文 50001 实证坑，校验管线 @Transactional(readOnly=true) 内运行）。
 */
@Component
class ApprovalTemplateReadAdapter(
    private val defRepo: ProcessDefinitionRepository,
) : ApprovalTemplateReadPort {
    override fun templateRefOf(defKey: String): ApprovalTemplateRef? =
        defRepo.findDef(defKey)?.let {
            ApprovalTemplateRef(defKey = it.processDefKey, status = it.status, suspended = it.suspended)
        }
}
