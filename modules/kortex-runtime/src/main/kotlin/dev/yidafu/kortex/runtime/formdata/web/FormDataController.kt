package dev.yidafu.kortex.runtime.formdata.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.model.DataRowSort
import dev.yidafu.kortex.runtime.api.model.DataRowsPage
import dev.yidafu.kortex.runtime.api.model.DataRowsQueryRequest
import dev.yidafu.kortex.runtime.api.model.DataSchema
import dev.yidafu.kortex.runtime.api.model.DeadlineFilter
import dev.yidafu.kortex.runtime.api.model.DeadlineMark
import dev.yidafu.kortex.runtime.api.model.DocumentSummary
import dev.yidafu.kortex.runtime.api.model.DraftDocument
import dev.yidafu.kortex.runtime.api.model.DraftPage
import dev.yidafu.kortex.runtime.api.model.DraftRow
import dev.yidafu.kortex.runtime.api.model.DraftSaveRequest
import dev.yidafu.kortex.runtime.api.model.ExtensionCreateRequest
import dev.yidafu.kortex.runtime.api.model.ExtensionOperationRequest
import dev.yidafu.kortex.runtime.api.model.ExtensionView
import dev.yidafu.kortex.runtime.api.model.FormDataDetail
import dev.yidafu.kortex.runtime.api.model.FormDataDocument
import dev.yidafu.kortex.runtime.api.model.FormDataMutationResult
import dev.yidafu.kortex.runtime.api.model.FormDataPage
import dev.yidafu.kortex.runtime.api.model.FormDataSubmitRequest
import dev.yidafu.kortex.runtime.api.model.GateCreateRequest
import dev.yidafu.kortex.runtime.api.model.GateOperationRequest
import dev.yidafu.kortex.runtime.api.model.GateView
import dev.yidafu.kortex.runtime.api.model.ListSort
import dev.yidafu.kortex.runtime.api.model.LoadSummaryEntry
import dev.yidafu.kortex.runtime.api.model.TransitionEntry
import dev.yidafu.kortex.runtime.api.model.TransitionPage
import dev.yidafu.kortex.runtime.api.model.VersionMeta
import dev.yidafu.kortex.runtime.api.model.WorkOrderActionRequest
import dev.yidafu.kortex.runtime.api.model.WorkOrderActionResult
import dev.yidafu.kortex.runtime.api.model.WorkOrderStatus
import dev.yidafu.kortex.runtime.api.rest.FormDataApi
import dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitCommand
import dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitService
import dev.yidafu.kortex.runtime.formdata.core.extension.ExtensionService
import dev.yidafu.kortex.runtime.formdata.core.instantToOdt
import dev.yidafu.kortex.runtime.formdata.core.odtOf
import dev.yidafu.kortex.runtime.formdata.core.odtToInstant
import dev.yidafu.kortex.runtime.formdata.core.parseSubmitPayload
import dev.yidafu.kortex.runtime.formdata.core.query.DataQueryService
import dev.yidafu.kortex.runtime.formdata.core.query.DataRowQuery
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentDetailAggregator
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentListQuery
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentListService
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentQueryService
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentSummaryService
import dev.yidafu.kortex.runtime.formdata.core.query.DraftService
import dev.yidafu.kortex.runtime.formdata.core.query.RowCondition
import dev.yidafu.kortex.runtime.formdata.core.query.RowSort
import dev.yidafu.kortex.runtime.formdata.core.query.WorkOrderVisibilityService
import dev.yidafu.kortex.runtime.formdata.core.workorder.GateService
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommand
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 运行态控制器（实现 runtime.yaml 生成接口 FormDataApi 全量 21 操作——WB 批读面扩容后单接口单实现，
 * 生成接口禁止拆类〔重复映射即启动冲突〕）：写面 11 操作平移 + 读面 10 操作薄装配——列表/摘要/详情
 * 聚合/版本/草稿六服务编排。wire 投影族已拆出 FormDataWireMappers（2026-12-06 行数预算批），
 * 时间载体换算/提交线格式解析单源在 core SubmitWireSupport。
 */

@RestController
@Suppress("LongParameterList") // 生成接口 FormDataApi 21 操作单实现——读写六服务 + 命令/迁移编排注入面（spec 操作数决定）
class FormDataController(
    private val submitService: DocumentSubmitService,
    private val commandService: WorkOrderCommandService,
    private val queryService: DocumentQueryService,
    private val visibilityService: WorkOrderVisibilityService,
    private val listService: DocumentListService,
    private val summaryService: DocumentSummaryService,
    private val aggregator: DocumentDetailAggregator,
    private val draftService: DraftService,
    private val dataQueryService: DataQueryService,
    private val extensionService: ExtensionService,
    private val gateService: GateService,
) : FormDataApi {
    // ------------------------------------------------------------ 写面（A4 平移）

    override fun createFormData(
        xActorId: String,
        formDataSubmitRequest: FormDataSubmitRequest,
        idempotencyKey: String?,
    ): ResponseEntity<FormDataMutationResult> {
        // 创建面幂等键必填（容量裁定：日增 1–2 万单 + 告警风暴峰值——42202 而非静默降级）
        if (idempotencyKey.isNullOrBlank()) {
            throw KortexException(ErrorCodes.IDEMPOTENCY_KEY_MISSING, "建单须携带 Idempotency-Key")
        }
        val cmd = toCommand(formDataSubmitRequest, xActorId, idempotencyKey, null)
        return ResponseEntity.ok(toMutationResult(submitService.create(cmd)))
    }

    override fun updateFormData(
        xActorId: String,
        businessKey: String,
        formDataSubmitRequest: FormDataSubmitRequest,
        idempotencyKey: String?,
    ): ResponseEntity<FormDataMutationResult> {
        val cmd = toCommand(formDataSubmitRequest, xActorId, idempotencyKey, businessKey)
        return ResponseEntity.ok(toMutationResult(submitService.update(cmd)))
    }

    override fun postFormDataAction(
        xActorId: String,
        businessKey: String,
        workOrderActionRequest: WorkOrderActionRequest,
        idempotencyKey: String?,
    ): ResponseEntity<WorkOrderActionResult> {
        val result =
            commandService.execute(
                WorkOrderCommand(
                    businessKey = businessKey,
                    action = WoAction.valueOf(workOrderActionRequest.action.value),
                    actor = ActorInfo(xActorId),
                    reason = workOrderActionRequest.reason,
                    targetHandlerActor = workOrderActionRequest.targetHandlerActor,
                    targetPoolKey = workOrderActionRequest.targetPoolKey,
                    closeReason = workOrderActionRequest.closeReason?.name,
                    idemKey = idempotencyKey,
                ),
            )
        return ResponseEntity.ok(
            WorkOrderActionResult(
                businessKey = result.businessKey,
                fromStatus = statusOf(result.fromStatus),
                toStatus = statusOf(result.toStatus),
                eventId = result.eventId,
                decisionId = result.decisionId,
                assigneeKey = result.assigneeKey,
                poolKey = result.poolKey,
            ),
        )
    }

    override fun listFormDataTransitions(
        xActorId: String,
        businessKey: String,
        page: Int,
        size: Int,
    ): ResponseEntity<TransitionPage> {
        // 读编排归位 core（读写分工注——web 不直连仓；端点级单据存在性 40490 在编排内）
        val (rows, total) = queryService.transitionsOf(businessKey, page, size.coerceIn(1, 200))
        return ResponseEntity.ok(
            TransitionPage(
                items =
                    rows.map {
                        TransitionEntry(
                            seq = it.seq,
                            action = it.action,
                            fromStatus = it.fromStatus?.let { s -> statusOf(s) },
                            toStatus = statusOf(it.toStatus),
                            actor = it.actorKey,
                            actorName = it.actorName,
                            occurredAt = checkNotNull(odtToInstant(it.occurredAt)) { "迁移时刻不可空" },
                            reason = it.reason,
                            eventId = it.eventId,
                        )
                    },
                total = total,
            ),
        )
    }

    override fun createFormDataExtension(
        xActorId: String,
        businessKey: String,
        extensionCreateRequest: ExtensionCreateRequest,
        idempotencyKey: String?,
    ): ResponseEntity<ExtensionView> {
        val row =
            extensionService.apply(
                businessKey = businessKey,
                requestedDeadlineAt = odtOf(extensionCreateRequest.requestedDeadlineAt),
                reason = extensionCreateRequest.reason,
                dispatchRuleKey = extensionCreateRequest.dispatchRuleKey,
                actor = ActorInfo(xActorId),
            )
        return ResponseEntity.ok(toExtensionView(row))
    }

    override fun listFormDataExtensions(
        xActorId: String,
        businessKey: String,
    ): ResponseEntity<List<ExtensionView>> = ResponseEntity.ok(extensionService.list(businessKey).map { toExtensionView(it) })

    // ------------------------------------------------------------ 闸位面（P0-1 批）

    override fun listFormDataGates(
        xActorId: String,
        businessKey: String,
    ): ResponseEntity<List<GateView>> = ResponseEntity.ok(gateService.listGates(businessKey).map { toGateView(it) })

    override fun createFormDataGate(
        xActorId: String,
        businessKey: String,
        gateCreateRequest: GateCreateRequest,
        idempotencyKey: String?,
    ): ResponseEntity<WorkOrderActionResult> {
        val result =
            gateService.openReportGate(
                businessKey = businessKey,
                actor = ActorInfo(xActorId),
                reason = gateCreateRequest.reason,
                requestPayload = gateCreateRequest.payload as? JsonObject,
            )
        return ResponseEntity.ok(
            WorkOrderActionResult(
                businessKey = result.businessKey,
                fromStatus = statusOf(result.fromStatus),
                toStatus = statusOf(result.toStatus),
                eventId = result.eventId,
            ),
        )
    }

    override fun postFormDataGateOperation(
        xActorId: String,
        businessKey: String,
        gateId: String,
        gateOperationRequest: GateOperationRequest,
        idempotencyKey: String?,
    ): ResponseEntity<GateView> {
        gateService.withdrawGate(businessKey, gateId, ActorInfo(xActorId))
        return ResponseEntity.ok(toGateView(gateService.requireGate(businessKey, gateId)))
    }

    override fun postFormDataExtensionOperation(
        xActorId: String,
        businessKey: String,
        extensionId: Long,
        extensionOperationRequest: ExtensionOperationRequest,
        idempotencyKey: String?,
    ): ResponseEntity<ExtensionView> {
        val row =
            extensionService.operate(
                businessKey = businessKey,
                extensionId = extensionId,
                operation = extensionOperationRequest.operation.value,
                comment = extensionOperationRequest.comment,
                actor = ActorInfo(xActorId),
            )
        return ResponseEntity.ok(toExtensionView(row))
    }

    override fun getFormDataLoadSummary(
        xActorId: String,
        groupBy: String,
        deptCode: String?,
    ): ResponseEntity<List<LoadSummaryEntry>> =
        ResponseEntity.ok(
            visibilityService.loadSummary(groupBy, deptCode).map {
                LoadSummaryEntry(
                    key = it.key,
                    name = it.name,
                    openCount = it.openCount,
                    overdueCount = it.overdueCount,
                    avgAgeMinutes = it.avgAgeMinutes,
                    oldestAt = Instant.parse(it.oldestAt),
                )
            },
        )

    // ------------------------------------------------------------ WB1 读面：列表 + 摘要

    override fun listFormData(
        xActorId: String,
        scope: String,
        handlerActor: String?,
        poolKey: String?,
        formKey: String?,
        woTypeCode: String?,
        woTypeSubCode: String?,
        deptCode: String?,
        docStatus: WorkOrderStatus?,
        deadlineFilter: DeadlineFilter?,
        startedBy: String?,
        startedFrom: Instant?,
        startedTo: Instant?,
        keyword: String?,
        sort: ListSort?,
        page: Int,
        size: Int,
    ): ResponseEntity<FormDataPage> {
        if (startedBy != null && startedBy != "mine") {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "startedBy 仅支持 mine",
                listOf(
                    FieldIssue("startedBy", "枚举非法"),
                ),
            )
        }
        val q =
            DocumentListQuery(
                scope = scope,
                actor = xActorId,
                handlerActor = handlerActor,
                poolKey = poolKey,
                formKey = formKey,
                woTypeCode = woTypeCode,
                woTypeSubCode = woTypeSubCode,
                deptCode = deptCode,
                docStatus = docStatus?.name,
                deadlineFilter = deadlineFilter?.name,
                startedByMine = startedBy == "mine",
                startedFrom = instantToOdt(startedFrom),
                startedTo = instantToOdt(startedTo),
                keyword = keyword,
                sort = sort?.name,
                page = page,
                size = size,
            )
        val result = listService.list(q)
        val now = q.now
        return ResponseEntity.ok(
            FormDataPage(
                items =
                    result.rows.map { row ->
                        toListEntry(
                            row,
                            result.marks.marks[row.businessKey] ?: DeadlineMark.NONE.name,
                            result.marks.degraded,
                            now,
                        )
                    },
                total = result.total,
            ),
        )
    }

    override fun getFormDataSummaries(
        xActorId: String,
        businessKeys: List<String>,
    ): ResponseEntity<List<DocumentSummary>> {
        val result = summaryService.summaries(businessKeys)
        return ResponseEntity.ok(
            result.rows.map { row -> toDocumentSummary(row, result.marks, result.slaKeys[row.businessKey]) },
        )
    }

    // ------------------------------------------------------------ WB2 读面：详情聚合 + 版本快照

    override fun getFormData(
        xActorId: String,
        businessKey: String,
        docVersion: Int?,
        viewMode: String?,
        taskId: Long?,
    ): ResponseEntity<FormDataDetail> =
        ResponseEntity.ok(toDetail(aggregator.aggregate(businessKey, docVersion, xActorId, viewMode, taskId)))

    override fun listFormDataVersions(
        xActorId: String,
        businessKey: String,
    ): ResponseEntity<List<VersionMeta>> =
        ResponseEntity.ok(
            queryService.versions(businessKey).map { toVersionMeta(it) },
        )

    override fun getFormDataVersionSnapshot(
        xActorId: String,
        businessKey: String,
        version: String,
    ): ResponseEntity<FormDataDocument> = ResponseEntity.ok(toDocument(queryService.versionSnapshot(businessKey, version)))

    // ------------------------------------------------------------ WB3 读面：草稿

    override fun createFormDataDraft(
        xActorId: String,
        draftSaveRequest: DraftSaveRequest,
    ): ResponseEntity<DraftRow> = ResponseEntity.ok(toDraftRow(draftService.create(xActorId, toDraftCommand(draftSaveRequest))))

    override fun updateFormDataDraft(
        xActorId: String,
        draftId: String,
        draftSaveRequest: DraftSaveRequest,
    ): ResponseEntity<DraftRow> = ResponseEntity.ok(toDraftRow(draftService.update(draftId, xActorId, toDraftCommand(draftSaveRequest))))

    override fun deleteFormDataDraft(
        xActorId: String,
        draftId: String,
    ): ResponseEntity<Unit> {
        draftService.delete(draftId, xActorId)
        return ResponseEntity.noContent().build()
    }

    override fun getFormDataDraft(
        xActorId: String,
        draftId: String,
    ): ResponseEntity<DraftDocument> = ResponseEntity.ok(toDraftDocument(draftService.get(draftId, xActorId)))

    override fun listFormDataDrafts(
        xActorId: String,
        formKey: String?,
        page: Int,
        size: Int,
    ): ResponseEntity<DraftPage> {
        val (rows, total) = draftService.list(xActorId, formKey, page, size)
        return ResponseEntity.ok(
            DraftPage(
                items = rows.map { toDraftRow(it) },
                total = total,
            ),
        )
    }

    // ------------------------------------------------------------ WB4 读面：数据查询

    override fun getFormDataTableSchema(
        xActorId: String,
        tableName: String,
    ): ResponseEntity<DataSchema> = ResponseEntity.ok(toDataSchema(dataQueryService.schema(tableName)))

    override fun queryFormDataTableRows(
        xActorId: String,
        tableName: String,
        dataRowsQueryRequest: DataRowsQueryRequest,
        page: Int,
        size: Int,
    ): ResponseEntity<DataRowsPage> {
        val q =
            DataRowQuery(
                conditions =
                    dataRowsQueryRequest.conditions.orEmpty().map {
                        RowCondition(it.field, it.op.value, it.propertyValues)
                    },
                sorts =
                    dataRowsQueryRequest.sorts.orEmpty().map {
                        RowSort(
                            it.field,
                            it.dir == DataRowSort.Dir.DESC,
                        )
                    },
                deptCode = dataRowsQueryRequest.deptCode,
                page = page,
                size = size,
            )
        val result = dataQueryService.rows(tableName, q, xActorId)
        return ResponseEntity.ok(
            DataRowsPage(
                items = result.rows.map { toDataRow(it) },
                total = result.total,
                page = result.page,
                propertySize = result.size,
                totalPages = result.totalPages,
            ),
        )
    }

    // ------------------------------------------------------------ 装配（wire → 域命令；投影族见 FormDataWireMappers）

    private fun toCommand(
        request: FormDataSubmitRequest,
        actor: String,
        idemKey: String?,
        businessKey: String?,
    ) = DocumentSubmitCommand(
        formKey = request.formKey,
        payload = parseSubmitPayload(request.payload),
        title = request.title,
        description = request.description,
        priority = request.priority?.name,
        sourceChannel = request.sourceChannel?.name,
        sourceSystem = request.sourceSystem,
        deadlineAt = instantToOdt(request.deadlineAt),
        longitude = request.longitude,
        latitude = request.latitude,
        coordSystem = null,
        actor = ActorInfo(actor),
        idemKey = idemKey,
        businessKey = businessKey,
        initialStatus = request.initialStatus,
        assignee = request.assignee,
    )
}
