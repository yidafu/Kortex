package dev.yidafu.kortex.runtime.formdata.infra.port

import dev.yidafu.kortex.runtime.api.DocumentRelApi
import dev.yidafu.kortex.runtime.api.DocumentRelRef
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import org.springframework.stereotype.Component

/*
 * 单据版本链接读端口生产实现（切片 C9——§12.2 rel 链接的 runtime 权威列投影；消费 = design 侧
 * FormSnapshotApi 桥接适配器 businessKey→(formKey, formVersion) 反查锚）。域间零编译依赖经
 * kortex-api 接口——kortex-design 只见本接口，bean 由 app 装配层汇入供给。
 */

@Component
class DocumentRelAdapter(
    private val orderRepo: WorkOrderRepository,
) : DocumentRelApi {
    /** rel 反查（查无单据 = null——调用方按 40490 语义收口；软删位随仓读面恒过滤） */
    override fun relOf(businessKey: String): DocumentRelRef? =
        orderRepo.findByBusinessKey(businessKey)?.let { DocumentRelRef(it.formKey, it.formVersion) }

    /** 批量 rel（页内批装 ≤50 同形——主表 IN 一次装载，缺键不入 map） */
    override fun relsOf(businessKeys: Collection<String>): Map<String, DocumentRelRef> =
        orderRepo
            .findByBusinessKeys(businessKeys)
            .associate { row -> row.businessKey to DocumentRelRef(row.formKey, row.formVersion) }
}
