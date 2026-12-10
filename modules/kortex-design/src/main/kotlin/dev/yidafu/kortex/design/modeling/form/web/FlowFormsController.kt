package dev.yidafu.kortex.design.modeling.form.web

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.WorkOrderDispatchRequest
import dev.yidafu.kortex.design.api.WorkOrderDispatchResponse
import dev.yidafu.kortex.design.api.model.FlowFormBlock
import dev.yidafu.kortex.design.api.model.FlowFormDetail
import dev.yidafu.kortex.design.api.model.FlowFormIssue
import dev.yidafu.kortex.design.api.model.FlowFormPage
import dev.yidafu.kortex.design.api.model.FlowFormSummary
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
import dev.yidafu.kortex.design.api.model.ReleaseSummary
import dev.yidafu.kortex.design.api.model.TableGroupSave
import dev.yidafu.kortex.design.api.model.TableGroupView
import dev.yidafu.kortex.design.api.model.WorkOrderDispatchSpec
import dev.yidafu.kortex.design.api.rest.FlowFormsApi
import dev.yidafu.kortex.design.modeling.form.core.FormPublishService
import dev.yidafu.kortex.design.modeling.form.core.flowform.FlowFormListService
import dev.yidafu.kortex.design.modeling.form.core.flowform.FlowFormReadService
import dev.yidafu.kortex.design.modeling.form.core.flowform.NodeBindingService
import dev.yidafu.kortex.design.modeling.form.core.flowform.NodeDispatchService
import dev.yidafu.kortex.design.modeling.form.core.flowform.PreviewService
import dev.yidafu.kortex.design.modeling.form.core.flowform.ProcessLinkService
import dev.yidafu.kortex.design.modeling.form.core.flowform.TableGroupService
import dev.yidafu.kortex.design.modeling.form.core.flowform.WorkOrderDispatchService
import dev.yidafu.kortex.design.modeling.form.web.mapper.releaseBlocksOf
import dev.yidafu.kortex.design.modeling.form.web.mapper.releaseDispatchRefsOf
import dev.yidafu.kortex.design.modeling.form.web.mapper.releaseNodeBindingsOf
import dev.yidafu.kortex.design.modeling.form.web.mapper.releaseTableGroupOf
import dev.yidafu.kortex.design.modeling.form.web.mapper.toDetail
import dev.yidafu.kortex.design.modeling.form.web.mapper.toDsl
import dev.yidafu.kortex.design.modeling.form.web.mapper.toNodeDispatchViews
import dev.yidafu.kortex.design.modeling.form.web.mapper.toTableGroupView
import dev.yidafu.kortex.design.modeling.form.web.mapper.toWire
import dev.yidafu.kortex.flow.api.FlowApiErrorCodes
import dev.yidafu.kortex.flow.api.FlowFormReleasePort
import java.time.OffsetDateTime
import kotlinx.datetime.Instant as KInstant
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * /flow-forms 族协议适配（R15 14 端点；架构规则 1/5：薄控制器委托 core + mapper 收口）。
 * R15-1 批真实现 = 只读聚合两端点（#2 聚合详情 / #3 读表组）；R15-2 增 #4 表组保存；
 * R15-3 增 #5-#9（流程创建/绑定 + 节点绑定/分派读写——草稿轴 CAS 与形态校验归 core 服务）；
 * R15-4 增 #10-#14（校验/联合发布/历史/快照/预览——发布编排归 FlowFormReleasePort 装配桥，
 * 校验 = 表单侧链 #1–#19 + flow 侧编译臂 #20 聚合）+ #1 清单（FlowFormListService 投影）。
 */

@RestController
@Suppress("LongParameterList") // 14 端点协议面直注（参数打包躲 detekt 已废止；协作者汇聚 = 控制器面常态）
class FlowFormsController(
    private val readService: FlowFormReadService,
    private val tableGroupService: TableGroupService,
    private val nodeBindings: NodeBindingService,
    private val nodeDispatchers: NodeDispatchService,
    private val workOrderDispatch: WorkOrderDispatchService,
    private val processLinks: ProcessLinkService,
    private val listService: FlowFormListService,
    private val previewService: PreviewService,
    private val publishService: FormPublishService,
    /** 联合发布编排桥（app 装配——缺位 = 50101 诚实可辨） */
    @Autowired(required = false) private val releasePort: FlowFormReleasePort?,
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

    override fun unlinkFlowFormProcess(formKey: String): ResponseEntity<Unit> {
        processLinks.unlink(formKey)
        return ResponseEntity.ok(Unit)
    }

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

    override fun saveWorkOrderDispatch(
        formKey: String,
        workOrderDispatchRequest: WorkOrderDispatchRequest,
    ): ResponseEntity<WorkOrderDispatchResponse> {
        val spec = decodeWorkOrderSpec(workOrderDispatchRequest.spec)
        val nextVersion = workOrderDispatch.save(formKey, workOrderDispatchRequest.versionNo, spec?.toDsl())
        val responseSpec = spec?.let { KJson.default.encodeToJsonElement(WorkOrderDispatchSpec.serializer(), it) } ?: JsonNull
        return ResponseEntity.ok(WorkOrderDispatchResponse(versionNo = nextVersion, spec = responseSpec))
    }

    // ------------------------------------------------------------ R15-4 落位（#1 清单 + #10-#14 校验/发布/历史/快照/预览）

    override fun listFlowForms(
        page: Int,
        size: Int,
        status: String?,
        woType: String?,
    ): ResponseEntity<FlowFormPage> {
        val value = listService.list(page, size, status, woType)
        return ResponseEntity.ok(
            FlowFormPage(
                items =
                    value.items.map {
                        FlowFormSummary(
                            formKey = it.formKey,
                            name = it.name,
                            woTypeCode = it.woTypeCode,
                            processDefKey = it.processDefKey,
                            status = it.status,
                            latestReleaseVersion = it.latestReleaseVersion,
                            updatedAt = toInstant(it.updatedAt),
                        )
                    },
                page = value.page,
                propertySize = value.size,
                total = value.total,
                totalPages = value.totalPages,
            ),
        )
    }

    /** 校验（只读零落行——表单侧链 #1–#19 + flow 侧编译臂 #20；step "3" 归流程诊断） */
    override fun validateFlowForm(
        formKey: String,
        flowFormValidateRequest: FlowFormValidateRequest,
    ): ResponseEntity<FlowFormValidationReport> {
        val formIssues =
            publishService.validate(formKey).map {
                FlowFormIssue(
                    checkId = it.checkId,
                    severity = it.level,
                    step = it.step ?: "2",
                    nodeKey = it.nodeKey,
                    blockKey = it.blockKey,
                    fieldKey = it.fieldKey,
                    tableName = it.tableName,
                    message = it.message,
                )
            }
        val flowIssues =
            releasePort
                ?.validateForRelease(formKey)
                ?.map {
                    FlowFormIssue(
                        checkId = it.checkId,
                        severity = it.severity,
                        step = FLOW_STEP,
                        nodeKey = null,
                        blockKey = null,
                        fieldKey = null,
                        tableName = null,
                        message = it.message,
                    )
                }.orEmpty()
        val issues = formIssues + flowIssues
        val errors = issues.count { it.severity == "ERROR" }
        val warnings = issues.count { it.severity == "WARN" }
        return ResponseEntity.ok(
            FlowFormValidationReport(issues = issues, summary = "$errors errors, $warnings warnings"),
        )
    }

    /** 联合发布（单事务 + 幂等回放归编排服务；缺装配 50101）*/
    override fun publishFlowForm(
        idempotencyKey: String,
        formKey: String,
    ): ResponseEntity<ReleaseResult> {
        val port =
            releasePort ?: throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "联合发布编排未装配（flow 模块缺位）")
        val result = port.release(formKey, idempotencyKey.ifBlank { null }, actor())
        return ResponseEntity.ok(
            ReleaseResult(
                releaseVersion = result.releaseVersion,
                formVersion = result.formVersion,
                processVersion = result.processVersion,
                irHash = result.irHash,
                manifestHash = result.manifestHash,
                firstPublish = result.firstPublish,
                warnings = result.warnings,
            ),
        )
    }

    override fun listFlowFormReleases(
        formKey: String,
        page: Int,
        size: Int,
    ): ResponseEntity<ReleasePage> {
        val port =
            releasePort ?: throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "联合发布编排未装配（flow 模块缺位）")
        val (items, total) = port.listReleases(formKey, page, size)
        return ResponseEntity.ok(
            ReleasePage(
                items =
                    items.map {
                        ReleaseSummary(
                            releaseVersion = it.releaseVersion,
                            formVersion = it.formVersion,
                            processVersion = it.processVersion,
                            irHash = it.irHash,
                            manifestHash = it.manifestHash,
                            publishedBy = it.publishedBy,
                            publishedAt = toInstant(it.publishedAt),
                        )
                    },
                page = page.coerceAtLeast(1),
                propertySize = size.coerceIn(1, 200),
                total = total,
                totalPages = ((total + size - 1) / size).toInt(),
            ),
        )
    }

    override fun getFlowFormRelease(
        formKey: String,
        releaseVersion: Int,
    ): ResponseEntity<ReleaseDetail> {
        val port =
            releasePort ?: throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "联合发布编排未装配（flow 模块缺位）")
        val detail =
            port.releaseDetail(formKey, releaseVersion)
                ?: throw KortexException(FlowApiErrorCodes.RELEASE_NOT_FOUND, "发布快照不存在：$formKey v$releaseVersion")
        return ResponseEntity.ok(
            ReleaseDetail(
                releaseId = detail.releaseId,
                releaseVersion = detail.releaseVersion,
                formKey = detail.formKey,
                processDefKey = detail.processDefKey,
                formVersion = detail.formVersion,
                processVersion = detail.processVersion,
                tableVersions = detail.tableVersions,
                tableGroup = releaseTableGroupOf(detail.tableGroup),
                blocks = releaseBlocksOf(detail.blocks),
                nodeBindings = releaseNodeBindingsOf(detail.nodeBindings),
                dispatchRefs = releaseDispatchRefsOf(detail.dispatchRefs),
                woDispatchRef = detail.woDispatchRef?.toWire(),
                irHash = detail.irHash,
                manifestHash = detail.manifestHash,
                publishedBy = detail.publishedBy,
                publishedAt = toInstant(detail.publishedAt),
            ),
        )
    }

    override fun previewFlowForm(
        formKey: String,
        nodeKey: String?,
        viewMode: String?,
    ): ResponseEntity<PreviewView> {
        val value = previewService.preview(formKey, nodeKey, viewMode)
        return ResponseEntity.ok(
            PreviewView(
                formKey = value.formKey,
                nodeKey = value.nodeKey,
                viewMode = value.viewMode,
                visibleBlocks = value.visibleBlocks.map { FlowFormBlock(blockKey = it.blockKey, title = it.title, sortNo = it.sortNo) },
                editableBlockKeys = value.editableBlockKeys,
                schema = value.schema,
                sampleData = value.sampleData,
            ),
        )
    }
}

private fun decodeWorkOrderSpec(value: JsonElement): WorkOrderDispatchSpec? {
    if (value == JsonNull) return null
    val spec =
        try {
            KJson.default.decodeFromJsonElement(WorkOrderDispatchSpec.serializer(), value)
        } catch (ex: SerializationException) {
            throw KortexException(ErrorCodes.BAD_REQUEST, "工单族分派 spec 载荷无效").also { it.initCause(ex) }
        }
    // 明确停用不是合法配置；清除须传 null。
    if ((value as? JsonObject)?.get("enabled") == JsonPrimitive(false)) {
        throw KortexException(ErrorCodes.VALIDATION_FAILED, "工单族分派不可停用；不配置时请清除草稿")
    }
    return spec
}

/** OffsetDateTime → kotlinx Instant（wire 侧时间载体——生成契约 kotlinx.datetime.Instant） */
private fun toInstant(value: OffsetDateTime): KInstant = KInstant.fromEpochMilliseconds(value.toInstant().toEpochMilli())

/** actor 面最小载体（X-Actor-Id 横切回填——缺省匿名透传放行既有语义） */
private fun actor(): String =
    runCatching {
        ActorContext
            .require()
            .username
    }.getOrDefault("anonymous")

/** flow 侧编译诊断的 step 定位（流程图为第 ③ 步）*/
private const val FLOW_STEP = "3"
