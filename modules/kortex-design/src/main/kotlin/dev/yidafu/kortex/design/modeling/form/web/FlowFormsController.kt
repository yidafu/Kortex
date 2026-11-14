package dev.yidafu.kortex.design.modeling.form.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.FlowFormDetail
import dev.yidafu.kortex.design.api.model.FlowFormPage
import dev.yidafu.kortex.design.api.model.FlowFormValidateRequest
import dev.yidafu.kortex.design.api.model.FlowFormValidationReport
import dev.yidafu.kortex.design.api.model.NodeBindingSave
import dev.yidafu.kortex.design.api.model.NodeBindingView
import dev.yidafu.kortex.design.api.model.NodeDispatchSave
import dev.yidafu.kortex.design.api.model.NodeDispatchView
import dev.yidafu.kortex.design.api.model.PreviewView
import dev.yidafu.kortex.design.api.model.ProcessLinkRequest
import dev.yidafu.kortex.design.api.model.ProcessLinkView
import dev.yidafu.kortex.design.api.model.ReleaseDetail
import dev.yidafu.kortex.design.api.model.ReleasePage
import dev.yidafu.kortex.design.api.model.ReleaseResult
import dev.yidafu.kortex.design.api.model.TableGroupSave
import dev.yidafu.kortex.design.api.model.TableGroupView
import dev.yidafu.kortex.design.api.rest.FlowFormsApi
import dev.yidafu.kortex.design.modeling.form.core.flowform.FlowFormReadService
import dev.yidafu.kortex.design.modeling.form.core.flowform.TableGroupService
import dev.yidafu.kortex.design.modeling.form.web.mapper.toDetail
import dev.yidafu.kortex.design.modeling.form.web.mapper.toTableGroupView
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * /flow-forms 族协议适配（R15 §12.1 14 端点；架构规则 1/5：薄控制器委托 core + mapper 收口）。
 * R15-1 批真实现 = 只读聚合两端点（#2 工作台聚合详情 / #3 读表组）；R15-2 增 #4 表组保存
 * （全量替换 + CAS + 一表一次 + 块生成）；其余 11 端点 50101 占位（写面随 R15-3/4 批落位——
 * 绑定/分派/校验 R15-3、联合发布 R15-4，清单/历史/预览随对应批收口）。
 */

@RestController
class FlowFormsController(
    private val readService: FlowFormReadService,
    private val tableGroupService: TableGroupService,
) : FlowFormsApi {
    override fun getFlowForm(formKey: String): ResponseEntity<FlowFormDetail> = ResponseEntity.ok(readService.getDetail(formKey).toDetail())

    override fun getFlowFormTableGroup(formKey: String): ResponseEntity<TableGroupView> =
        ResponseEntity.ok(readService.getTableGroup(formKey).toTableGroupView())

    override fun saveFlowFormTableGroup(
        formKey: String,
        tableGroupSave: TableGroupSave,
    ): ResponseEntity<TableGroupView> = ResponseEntity.ok(tableGroupService.save(formKey, tableGroupSave).toTableGroupView())

    // ------------------------------------------------------------ R15-3/4 批落位占位（50101 显式可辨）

    override fun listFlowForms(
        page: Int,
        size: Int,
        status: String?,
        woType: String?,
    ): ResponseEntity<FlowFormPage> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "流程表单清单随 R15-3 批实现（FlowFormListService）")

    override fun linkFlowFormProcess(
        formKey: String,
        processLinkRequest: ProcessLinkRequest,
    ): ResponseEntity<ProcessLinkView> =
        throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "流程创建/绑定随 R15-3 批实现（ProcessLinkService——1:1 绑定 + publishConfig.approvalKey 写面）")

    override fun listFlowFormNodeBindings(formKey: String): ResponseEntity<List<NodeBindingView>> =
        throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "节点绑定读随 R15-3 批实现（NodeBindingService——设计态草稿集）")

    override fun saveFlowFormNodeBindings(
        formKey: String,
        nodeBindingSave: NodeBindingSave,
    ): ResponseEntity<List<NodeBindingView>> =
        throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "节点绑定保存随 R15-3 批实现（NodeBindingService——全量替换 + CAS）")

    override fun listFlowFormNodeDispatchers(formKey: String): ResponseEntity<List<NodeDispatchView>> =
        throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "节点分派读随 R15-3 批实现（NodeDispatchService——设计态草稿集）")

    override fun saveFlowFormNodeDispatchers(
        formKey: String,
        nodeDispatchSave: NodeDispatchSave,
    ): ResponseEntity<List<NodeDispatchView>> =
        throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "节点分派保存随 R15-3 批实现（NodeDispatchService——步骤管道 + 组合规则）")

    override fun validateFlowForm(
        formKey: String,
        flowFormValidateRequest: FlowFormValidateRequest,
    ): ResponseEntity<FlowFormValidationReport> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "发布前校验随 R15-3/4 批实现（#16–#20 校验链）")

    override fun publishFlowForm(
        idempotencyKey: String,
        formKey: String,
    ): ResponseEntity<ReleaseResult> =
        throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "联合发布随 R15-4 批实现（FlowFormReleaseService——单事务 + 幂等回放）")

    override fun listFlowFormReleases(
        formKey: String,
        page: Int,
        size: Int,
    ): ResponseEntity<ReleasePage> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "发布历史随 R15-4 批实现（release 台账读面）")

    override fun getFlowFormRelease(
        formKey: String,
        releaseVersion: Int,
    ): ResponseEntity<ReleaseDetail> =
        throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "发布快照详情随 R15-4 批实现（release manifest 只读投影，40440 收口）")

    override fun previewFlowForm(
        formKey: String,
        nodeKey: String?,
        viewMode: String?,
    ): ResponseEntity<PreviewView> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "按节点预览随 R15-3/5 批实现（R15-j §10.4 结构段裁剪 + 样例数据）")
}
