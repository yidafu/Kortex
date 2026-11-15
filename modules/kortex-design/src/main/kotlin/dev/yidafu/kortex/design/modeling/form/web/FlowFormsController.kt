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
import dev.yidafu.kortex.design.modeling.form.core.flowform.NodeBindingService
import dev.yidafu.kortex.design.modeling.form.core.flowform.NodeDispatchService
import dev.yidafu.kortex.design.modeling.form.core.flowform.ProcessLinkService
import dev.yidafu.kortex.design.modeling.form.core.flowform.TableGroupService
import dev.yidafu.kortex.design.modeling.form.web.mapper.toDetail
import dev.yidafu.kortex.design.modeling.form.web.mapper.toNodeDispatchViews
import dev.yidafu.kortex.design.modeling.form.web.mapper.toTableGroupView
import dev.yidafu.kortex.design.modeling.form.web.mapper.toWire
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * /flow-forms 族协议适配（R15 §12.1 14 端点；架构规则 1/5：薄控制器委托 core + mapper 收口）。
 * R15-1 批真实现 = 只读聚合两端点（#2 聚合详情 / #3 读表组）；R15-2 增 #4 表组保存；
 * R15-3 增 #5-#9（流程创建/绑定 + 节点绑定/分派读写——草稿轴 CAS 与形态校验归 core 服务）；
 * 其余 5 端点（#1 清单 / #10-#14 校验·发布·历史·快照·预览）50101 占位
 * （#10-#14 随 R15-4 联合发布批；#1 清单随 R15-5 前端批收口）。
 */

@RestController
class FlowFormsController(
    private val readService: FlowFormReadService,
    private val tableGroupService: TableGroupService,
    private val nodeBindings: NodeBindingService,
    private val nodeDispatchers: NodeDispatchService,
    private val processLinks: ProcessLinkService,
) : FlowFormsApi {
    override fun getFlowForm(formKey: String): ResponseEntity<FlowFormDetail> = ResponseEntity.ok(readService.getDetail(formKey).toDetail())

    override fun getFlowFormTableGroup(formKey: String): ResponseEntity<TableGroupView> =
        ResponseEntity.ok(readService.getTableGroup(formKey).toTableGroupView())

    override fun saveFlowFormTableGroup(
        formKey: String,
        tableGroupSave: TableGroupSave,
    ): ResponseEntity<TableGroupView> = ResponseEntity.ok(tableGroupService.save(formKey, tableGroupSave).toTableGroupView())

    // ------------------------------------------------------------ R15-3 落位（#5-#9 节点扩展读写）

    override fun linkFlowFormProcess(
        formKey: String,
        processLinkRequest: ProcessLinkRequest,
    ): ResponseEntity<ProcessLinkView> = ResponseEntity.ok(processLinks.link(formKey, processLinkRequest).toWire())

    override fun listFlowFormNodeBindings(formKey: String): ResponseEntity<List<NodeBindingView>> =
        ResponseEntity.ok(nodeBindings.list(formKey))

    override fun saveFlowFormNodeBindings(
        formKey: String,
        nodeBindingSave: NodeBindingSave,
    ): ResponseEntity<List<NodeBindingView>> = ResponseEntity.ok(nodeBindings.save(formKey, nodeBindingSave))

    override fun listFlowFormNodeDispatchers(formKey: String): ResponseEntity<List<NodeDispatchView>> =
        ResponseEntity.ok(nodeDispatchers.list(formKey).toNodeDispatchViews())

    override fun saveFlowFormNodeDispatchers(
        formKey: String,
        nodeDispatchSave: NodeDispatchSave,
    ): ResponseEntity<List<NodeDispatchView>> = ResponseEntity.ok(nodeDispatchers.save(formKey, nodeDispatchSave).toNodeDispatchViews())

    // ------------------------------------------------------------ R15-4/5 批落位占位（50101 显式可辨）

    override fun listFlowForms(
        page: Int,
        size: Int,
        status: String?,
        woType: String?,
    ): ResponseEntity<FlowFormPage> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "流程表单清单随 R15-5 前端批实现（FlowFormListService）")

    override fun validateFlowForm(
        formKey: String,
        flowFormValidateRequest: FlowFormValidateRequest,
    ): ResponseEntity<FlowFormValidationReport> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "发布前校验随 R15-4 批实现（#16–#20 校验链聚合投影）")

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
    ): ResponseEntity<PreviewView> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "按节点预览随 R15-5 前端批实现（R15-j §10.4 结构段裁剪 + 样例数据）")
}
