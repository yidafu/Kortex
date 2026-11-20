package dev.yidafu.kortex.runtime.formdata.web

import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.api.SubmitFields
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.SubtablePayload
import dev.yidafu.kortex.runtime.api.model.DeadlineMark
import dev.yidafu.kortex.runtime.api.model.ExtensionCreateRequest
import dev.yidafu.kortex.runtime.api.model.ExtensionOperationRequest
import dev.yidafu.kortex.runtime.api.model.ExtensionView
import dev.yidafu.kortex.runtime.api.model.FormDataDetail
import dev.yidafu.kortex.runtime.api.model.FormDataDocument
import dev.yidafu.kortex.runtime.api.model.FormDataListEntry
import dev.yidafu.kortex.runtime.api.model.FormDataMutationResult
import dev.yidafu.kortex.runtime.api.model.FormDataPage
import dev.yidafu.kortex.runtime.api.model.FormDataSubmitRequest
import dev.yidafu.kortex.runtime.api.model.GateCreateRequest
import dev.yidafu.kortex.runtime.api.model.GateOperationRequest
import dev.yidafu.kortex.runtime.api.model.GateView
import dev.yidafu.kortex.runtime.api.model.LoadSummaryEntry
import dev.yidafu.kortex.runtime.api.model.TransitionEntry
import dev.yidafu.kortex.runtime.api.model.TransitionPage
import dev.yidafu.kortex.runtime.api.model.VersionMeta
import dev.yidafu.kortex.runtime.api.model.WorkOrderActionRequest
import dev.yidafu.kortex.runtime.api.model.WorkOrderActionResult
import dev.yidafu.kortex.runtime.api.rest.FormDataApi
import dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitCommand
import dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitService
import dev.yidafu.kortex.runtime.formdata.core.extension.ExtensionService
import dev.yidafu.kortex.runtime.formdata.core.query.DataRowQuery
import dev.yidafu.kortex.runtime.formdata.core.query.DeadlineMarkEnricher
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentDetailAggregator
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentListService
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentQueryService
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentSummaryService
import dev.yidafu.kortex.runtime.formdata.core.query.DraftService
import dev.yidafu.kortex.runtime.formdata.core.query.DraftUpsertCommand
import dev.yidafu.kortex.runtime.formdata.core.query.ListPredicates
import dev.yidafu.kortex.runtime.formdata.core.query.RowCondition
import dev.yidafu.kortex.runtime.formdata.core.query.RowSort
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommand
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService
import dev.yidafu.kortex.runtime.formdata.domain.table.FormDataVersionRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderDraftRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 运行态控制器（实现 runtime.yaml 生成接口 FormDataApi 全量 21 操作——WB 批读面扩容后单接口单实现，
 * 生成接口禁止拆类〔重复映射即启动冲突〕）：写面 11 操作平移 + 读面 10 操作薄装配——列表/摘要/详情
 * 聚合/版本/草稿六服务编排，wire 投影集中本类（web 层协议面，kover 排除口径）。
 */

@RestController
@Suppress("LongParameterList") // 生成接口 FormDataApi 21 操作单实现——读写六服务 + 命令/迁移编排注入面（spec 操作数决定）
class FormDataController(
    private val submitService: DocumentSubmitService,
    private val commandService: WorkOrderCommandService,
    private val queryService: DocumentQueryService,
    private val visibilityService: dev.yidafu.kortex.runtime.formdata.core.query.WorkOrderVisibilityService,
    private val listService: DocumentListService,
    private val summaryService: DocumentSummaryService,
    private val aggregator: DocumentDetailAggregator,
    private val draftService: DraftService,
    private val dataQueryService: dev.yidafu.kortex.runtime.formdata.core.query.DataQueryService,
    private val extensionService: ExtensionService,
    private val gateService: dev.yidafu.kortex.runtime.formdata.core.workorder.GateService,
) : FormDataApi {
    // ------------------------------------------------------------ 写面（A4 平移）

    override fun createFormData(
        xActorId: String,
        formDataSubmitRequest: FormDataSubmitRequest,
        idempotencyKey: String?,
    ): ResponseEntity<FormDataMutationResult> {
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
        // 读编排归位 core（读面核心设计 §2-14 读写分工注——web 不直连仓；端点级单据存在性 40490 在编排内）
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

    // ------------------------------------------------------------ 闸位面（§4.11.13-六——todo 11 P0-1 批）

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
                requestPayload = gateCreateRequest.payload as? kotlinx.serialization.json.JsonObject,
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
        docStatus: dev.yidafu.kortex.runtime.api.model.WorkOrderStatus?,
        deadlineFilter: dev.yidafu.kortex.runtime.api.model.DeadlineFilter?,
        startedBy: String?,
        startedFrom: Instant?,
        startedTo: Instant?,
        keyword: String?,
        sort: dev.yidafu.kortex.runtime.api.model.ListSort?,
        page: Int,
        size: Int,
    ): ResponseEntity<FormDataPage> {
        if (startedBy != null && startedBy != "mine") {
            throw dev.yidafu.kortex.common.api.KortexException(
                dev.yidafu.kortex.common.api.ErrorCodes.VALIDATION_FAILED,
                "startedBy 仅支持 mine",
                listOf(
                    dev.yidafu.kortex.common.api
                        .FieldIssue("startedBy", "枚举非法"),
                ),
            )
        }
        val q =
            dev.yidafu.kortex.runtime.formdata.core.query.DocumentListQuery(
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
    ): ResponseEntity<List<dev.yidafu.kortex.runtime.api.model.DocumentSummary>> {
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
        draftSaveRequest: dev.yidafu.kortex.runtime.api.model.DraftSaveRequest,
    ): ResponseEntity<dev.yidafu.kortex.runtime.api.model.DraftRow> =
        ResponseEntity.ok(toDraftRow(draftService.create(xActorId, toDraftCommand(draftSaveRequest))))

    override fun updateFormDataDraft(
        xActorId: String,
        draftId: String,
        draftSaveRequest: dev.yidafu.kortex.runtime.api.model.DraftSaveRequest,
    ): ResponseEntity<dev.yidafu.kortex.runtime.api.model.DraftRow> =
        ResponseEntity.ok(toDraftRow(draftService.update(draftId, xActorId, toDraftCommand(draftSaveRequest))))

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
    ): ResponseEntity<dev.yidafu.kortex.runtime.api.model.DraftDocument> =
        ResponseEntity.ok(toDraftDocument(draftService.get(draftId, xActorId)))

    override fun listFormDataDrafts(
        xActorId: String,
        formKey: String?,
        page: Int,
        size: Int,
    ): ResponseEntity<dev.yidafu.kortex.runtime.api.model.DraftPage> {
        val (rows, total) = draftService.list(xActorId, formKey, page, size)
        return ResponseEntity.ok(
            dev.yidafu.kortex.runtime.api.model.DraftPage(
                items = rows.map { toDraftRow(it) },
                total = total,
            ),
        )
    }

    // ------------------------------------------------------------ WB4 读面：数据查询

    override fun getFormDataTableSchema(
        xActorId: String,
        tableName: String,
    ): ResponseEntity<dev.yidafu.kortex.runtime.api.model.DataSchema> = ResponseEntity.ok(toDataSchema(dataQueryService.schema(tableName)))

    override fun queryFormDataTableRows(
        xActorId: String,
        tableName: String,
        dataRowsQueryRequest: dev.yidafu.kortex.runtime.api.model.DataRowsQueryRequest,
        page: Int,
        size: Int,
    ): ResponseEntity<dev.yidafu.kortex.runtime.api.model.DataRowsPage> {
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
                            it.dir == dev.yidafu.kortex.runtime.api.model.DataRowSort.Dir.DESC,
                        )
                    },
                deptCode = dataRowsQueryRequest.deptCode,
                page = page,
                size = size,
            )
        val result = dataQueryService.rows(tableName, q, xActorId)
        return ResponseEntity.ok(
            dev.yidafu.kortex.runtime.api.model.DataRowsPage(
                items = result.rows.map { toDataRow(it) },
                total = result.total,
                page = result.page,
                propertySize = result.size,
                totalPages = result.totalPages,
            ),
        )
    }

    // ------------------------------------------------------------ 装配与投影

    private fun toCommand(
        request: FormDataSubmitRequest,
        actor: String,
        idemKey: String?,
        businessKey: String?,
    ) = DocumentSubmitCommand(
        formKey = request.formKey,
        payload = parsePayload(request.payload),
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
    )

    /** payload 线格式解析（SubmitPayload main/subtables/clearedKeys/rowOperations 同名同形） */
    internal fun parsePayload(payload: JsonElement): SubmitPackage {
        val obj = payload as? JsonObject ?: return SubmitPackage()
        val main = obj["main"] as? JsonObject ?: JsonObject(emptyMap())
        val subtables =
            (obj["subtables"] as? JsonArray).orEmpty().mapNotNull { el ->
                val sub = el as? JsonObject ?: return@mapNotNull null
                SubtablePayload(
                    key = (sub["key"] as? JsonPrimitive)?.content ?: return@mapNotNull null,
                    rows =
                        (sub["rows"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>(),
                )
            }
        val cleared =
            (obj["clearedKeys"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
        val rowOps =
            (obj["rowOperations"] as? JsonArray).orEmpty().mapNotNull { el ->
                val op = el as? JsonObject ?: return@mapNotNull null
                val subtableKey = (op["subtableKey"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                val opName = (op["op"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                val rowIds = (op["rowIds"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.longOrNull }
                dev.yidafu.kortex.runtime.api
                    .RowOperationRequest(subtableKey, RowOpType.valueOf(opName), rowIds)
            }
        return SubmitPackage(SubmitFields(main, subtables, cleared), rowOps)
    }

    private fun toMutationResult(result: dev.yidafu.kortex.runtime.formdata.core.DocumentMutationResult) =
        FormDataMutationResult(
            businessKey = result.businessKey,
            docVersion = result.docVersion,
            status = statusOf(result.status),
            decisionId = result.decisionId,
            assigneeKey = result.assigneeKey,
            poolKey = result.poolKey,
        )

    private fun toDocument(result: DocumentQueryService.FormDataDocumentResult): FormDataDocument {
        val order = result.order
        return FormDataDocument(
            businessKey = order.businessKey,
            formKey = order.formKey,
            docVersion = order.docVersion,
            status = statusOf(order.status),
            woTypeCode = order.woTypeCode,
            title = order.title,
            description = order.description,
            priority = priorityOf(order.priority),
            deptCode = order.deptCode,
            deptName = order.deptName,
            startedBy = order.startedBy,
            startedByName = order.startedByName,
            startedAt = odtToInstant(order.startedAt),
            handlerActor = order.handlerActor,
            handlerName = order.handlerName,
            poolKey = order.poolKey,
            poolName = order.poolName,
            sourceChannel = channelOf(order.sourceChannel),
            sourceSystem = order.sourceSystem,
            deadlineAt = odtToInstant(order.deadlineAt),
            longitude = order.longitude?.toDouble(),
            latitude = order.latitude?.toDouble(),
            coordSystem = order.coordSystem,
            processingStartedAt = odtToInstant(order.processingStartedAt),
            completedAt = odtToInstant(order.completedAt),
            assignedAt = odtToInstant(order.assignedAt),
            closeReason = order.closeReason?.let { closeReasonOf(it) },
            payload = result.payload,
            versionNo = order.versionNo,
        )
    }

    private fun toListEntry(
        row: WorkOrderRow,
        mark: String,
        slaDegraded: Boolean,
        now: OffsetDateTime,
    ) = FormDataListEntry(
        businessKey = row.businessKey,
        formKey = row.formKey,
        woTypeCode = row.woTypeCode,
        title = row.title,
        status = statusOf(row.status),
        priority = priorityOf(row.priority),
        handlerActor = row.handlerActor,
        handlerName = row.handlerName,
        poolKey = row.poolKey,
        poolName = row.poolName,
        deadlineAt = odtToInstant(row.deadlineAt),
        startedAt = odtToInstant(row.startedAt),
        overdue = ListPredicates.isOverdue(row.deadlineAt, row.status, now),
        deadlineMark = DeadlineMark.valueOf(mark),
        slaDegraded = slaDegraded,
    )

    private fun toDocumentSummary(
        row: WorkOrderRow,
        marks: DeadlineMarkEnricher.Marks,
        slaKey: String?,
    ): dev.yidafu.kortex.runtime.api.model.DocumentSummary =
        dev.yidafu.kortex.runtime.api.model.DocumentSummary(
            businessKey = row.businessKey,
            title = row.title.orEmpty(),
            woTypeCode = row.woTypeCode,
            docStatus = statusOf(row.status),
            deadlineMark = DeadlineMark.valueOf(marks.marks[row.businessKey] ?: DeadlineMark.NONE.name),
            woTypeSubCode = row.woTypeSubCode,
            deptCode = row.deptCode,
            deptName = row.deptName,
            startedBy = row.startedBy,
            startedByName = row.startedByName,
            startedAt = odtToInstant(row.startedAt),
            handlerActor = row.handlerActor,
            handlerName = row.handlerName,
            poolKey = row.poolKey,
            poolName = row.poolName,
            assignedAt = odtToInstant(row.assignedAt),
            priority = priorityOf(row.priority),
            deadlineAt = odtToInstant(row.deadlineAt),
            escalated = row.businessKey in marks.escalatedKeys,
            slaKey = slaKey, // 批量 slaKey 富化（FormSnapshotApi.snapshotsOf 批读——C9 接通 §2-3-4 投影列）
            slaDegraded = marks.degraded,
        )

    private fun toDetail(agg: DocumentDetailAggregator.DetailAggregate): FormDataDetail {
        val order = agg.order
        return FormDataDetail(
            businessKey = order.businessKey,
            formKey = order.formKey,
            docVersion = order.docVersion,
            status = statusOf(order.status),
            order =
                dev.yidafu.kortex.runtime.api.model.OrderSegment(
                    businessKey = order.businessKey,
                    formKey = order.formKey,
                    docStatus = statusOf(order.status),
                    docVersion = order.docVersion,
                    woTypeCode = order.woTypeCode,
                    woTypeSubCode = order.woTypeSubCode,
                    title = order.title,
                    description = order.description,
                    deptCode = order.deptCode,
                    deptName = order.deptName,
                    startedBy = order.startedBy,
                    startedByName = order.startedByName,
                    startedAt = odtToInstant(order.startedAt),
                    priority = priorityOf(order.priority),
                    deadlineAt = odtToInstant(order.deadlineAt),
                    longitude = order.longitude?.toDouble(),
                    latitude = order.latitude?.toDouble(),
                    coordSystem = order.coordSystem,
                    sourceChannel = channelOf(order.sourceChannel),
                    sourceSystem = order.sourceSystem,
                    processingStartedAt = odtToInstant(order.processingStartedAt),
                    completedAt = odtToInstant(order.completedAt),
                    assignedAt = odtToInstant(order.assignedAt),
                    handlerActor = order.handlerActor,
                    poolKey = order.poolKey,
                    closeReason = order.closeReason?.let { closeReasonOf(it) },
                    versionNo = order.versionNo,
                ),
            operations =
                dev.yidafu.kortex.runtime.api.model.OperationFlags(
                    update = agg.operations.update,
                    extensionApply = agg.operations.extensionApply,
                    extensionDecide = agg.operations.extensionDecide,
                ),
            formData = agg.formData,
            renderPackage = agg.renderPackage?.let { toRenderPackage(it) },
            deadline =
                dev.yidafu.kortex.runtime.api.model.DeadlineSegment(
                    deadlineAt = odtToInstant(agg.deadline.deadlineAt),
                    sla =
                        agg.deadline.sla?.let {
                            dev.yidafu.kortex.runtime.api.model.SlaProjectionSummary(
                                conclusion = it.conclusion,
                                escalated = it.escalated,
                            )
                        },
                    pendingExtension =
                        agg.deadline.pendingExtension?.let {
                            dev.yidafu.kortex.runtime.api.model.PendingExtensionSummary(
                                appliedBy = it.appliedBy,
                                appliedAt = odtToInstant(it.appliedAt),
                                proposedUntil = odtToInstant(it.proposedUntil),
                                reason = it.reason,
                            )
                        },
                    degraded = agg.deadline.degraded,
                ),
            flow =
                agg.flow?.let {
                    dev.yidafu.kortex.runtime.api.model.FlowSegment(
                        hasFlow = true,
                        instanceState = it.instanceState,
                        defKey = it.defKey,
                        defName = it.defName,
                        activities =
                            it.activities.map { a ->
                                dev.yidafu.kortex.runtime.api.model.FlowActivity(
                                    nodeName = a.nodeName,
                                    state = a.state,
                                    assignee = a.assignee,
                                )
                            },
                        degraded = false,
                    )
                },
            slaDegraded = agg.slaDegraded,
        )
    }

    private fun toRenderPackage(
        pkg: dev.yidafu.kortex.runtime.formdata.core.query.RenderDataSegmentBuilder.RenderPackageData,
    ): dev.yidafu.kortex.runtime.api.model.RenderPackageSegment =
        dev.yidafu.kortex.runtime.api.model.RenderPackageSegment(
            viewMode =
                when (pkg.viewMode) {
                    dev.yidafu.kortex.runtime.formdata.core.query.RenderDataSegmentBuilder.ViewMode.EDIT ->
                        dev.yidafu.kortex.runtime.api.model.RenderPackageSegment.ViewMode.EDIT

                    dev.yidafu.kortex.runtime.formdata.core.query.RenderDataSegmentBuilder.ViewMode.START ->
                        dev.yidafu.kortex.runtime.api.model.RenderPackageSegment.ViewMode.START

                    dev.yidafu.kortex.runtime.formdata.core.query.RenderDataSegmentBuilder.ViewMode.TASK ->
                        dev.yidafu.kortex.runtime.api.model.RenderPackageSegment.ViewMode.TASK

                    dev.yidafu.kortex.runtime.formdata.core.query.RenderDataSegmentBuilder.ViewMode.HISTORY ->
                        dev.yidafu.kortex.runtime.api.model.RenderPackageSegment.ViewMode.HISTORY
                },
            editablePaths = pkg.editablePaths,
            data =
                dev.yidafu.kortex.runtime.api.model.RenderPackageSegmentData(
                    main = pkg.main,
                    computed = pkg.computed,
                ),
            maskPolicy =
                pkg.maskPolicy.map {
                    buildJsonObject {
                        put("fieldPath", it.fieldPath)
                        put("maskRuleKey", it.maskRuleKey)
                    }
                },
            // R15-6 §10.3 块级裁剪段（旧链路 = 空集/nil，前端回落快照三读——零回归）
            visibleBlocks = pkg.visibleBlocks,
            editableBlocks = pkg.editableBlocks,
            form = pkg.form,
            degraded = pkg.degraded,
        )

    private fun toVersionMeta(row: FormDataVersionRow) =
        VersionMeta(
            docVersion = row.docVersion,
            createdBy = row.createBy,
            createdAt = checkNotNull(odtToInstant(row.createTime)) { "快照时刻不可空" },
            reason = null,
        )

    private fun toDraftCommand(request: dev.yidafu.kortex.runtime.api.model.DraftSaveRequest) =
        DraftUpsertCommand(
            formKey = request.formKey,
            schemaVersion = request.schemaVersion,
            title = request.title,
            payload = request.payload,
            versionNo = request.versionNo,
        )

    private fun toDraftRow(row: WorkOrderDraftRow): dev.yidafu.kortex.runtime.api.model.DraftRow =
        dev.yidafu.kortex.runtime.api.model.DraftRow(
            draftId = row.draftId,
            formKey = row.formKey,
            versionNo = row.versionNo,
            title = row.title,
            schemaVersion = row.schemaVersion,
            updatedAt = odtToInstant(row.updateTime),
        )

    private fun toDraftDocument(row: WorkOrderDraftRow): dev.yidafu.kortex.runtime.api.model.DraftDocument =
        dev.yidafu.kortex.runtime.api.model.DraftDocument(
            draftId = row.draftId,
            formKey = row.formKey,
            schemaVersion = row.schemaVersion,
            payload = row.payload,
            versionNo = row.versionNo,
            title = row.title,
            updatedAt = odtToInstant(row.updateTime),
        )

    private fun toDataSchema(
        schema: dev.yidafu.kortex.runtime.formdata.core.query.DataSchemaData,
    ): dev.yidafu.kortex.runtime.api.model.DataSchema =
        dev.yidafu.kortex.runtime.api.model.DataSchema(
            tableName = schema.tableName,
            tableType =
                dev.yidafu.kortex.runtime.api.model.DataSchema.TableType
                    .valueOf(schema.tableType),
            columns =
                schema.columns.map {
                    dev.yidafu.kortex.runtime.api.model.DataSchemaColumn(
                        columnName = it.columnName,
                        dataType = it.dataType,
                        fieldKey = it.fieldKey,
                        label = it.label,
                        pgType = it.pgType,
                        queryable = it.queryable,
                        sortable = it.sortable,
                        dictKey = it.dictKey,
                    )
                },
            level = schema.level,
            parentTable = schema.parentTable,
            formKey = schema.formKey,
            schemaVersion = schema.schemaVersion,
        )

    private fun toDataRow(row: dev.yidafu.kortex.runtime.formdata.infra.gateway.RowData): dev.yidafu.kortex.runtime.api.model.DataRow {
        val cells =
            JsonObject(
                row.cells.mapValues { (_, v) -> JsonPrimitive(v) },
            )
        return dev.yidafu.kortex.runtime.api.model.DataRow(
            rowId = row.rowId,
            cells = cells,
            businessKey = row.businessKey,
            mainRowId = row.mainRowId,
            rowNo = row.rowNo,
            primary = row.primary,
            docStatus = row.docStatus?.let { statusOf(it) },
        )
    }

    private fun toExtensionView(row: dev.yidafu.kortex.runtime.formdata.domain.table.ExtensionRow) =
        ExtensionView(
            id = row.id,
            businessKey = row.businessKey,
            applicant = row.applicant,
            origDeadlineAt = odtToInstant(row.origDeadlineAt),
            requestedDeadlineAt = checkNotNull(odtToInstant(row.requestedDeadlineAt)) { "申请截止不可空" },
            reason = row.reason,
            status = ExtensionView.Status.valueOf(row.status),
            dispatchRuleKey = row.dispatchRuleKey,
            approverActor = row.approverActor,
            approvedAt = odtToInstant(row.approvedAt),
            approveComment = row.approveComment,
            createdAt = odtToInstant(row.createTime),
        )

    private fun toGateView(row: dev.yidafu.kortex.runtime.formdata.domain.table.WoGateRow) =
        GateView(
            gateId = row.id,
            businessKey = row.businessKey,
            gate = GateView.Gate.valueOf(row.gate.name),
            defKey = row.defKey,
            approvalInstanceId = row.approvalInstanceId,
            submitDocVersion = row.submitDocVersion,
            status = GateView.Status.valueOf(row.status.name),
            decidedBy = row.decidedBy,
            decidedAt = odtToInstant(row.decidedAt),
            comment = row.comment,
        )

    private fun statusOf(name: String) =
        dev.yidafu.kortex.runtime.api.model.WorkOrderStatus
            .valueOf(name)

    private fun priorityOf(name: String?) =
        name?.let {
            dev.yidafu.kortex.runtime.api.model.WoPriority
                .valueOf(it)
        }

    private fun channelOf(name: String) =
        dev.yidafu.kortex.runtime.api.model.SourceChannel
            .valueOf(name)

    private fun closeReasonOf(name: String) =
        dev.yidafu.kortex.runtime.api.model.CloseReason
            .valueOf(name)

    // ------------------------------------------------------------ 时间载体换算（kotlinx Instant ⇄ OffsetDateTime——kotlinx-datetime 0.8 无互转扩展）

    private fun odtToInstant(o: OffsetDateTime?): Instant? = o?.let { Instant.fromEpochMilliseconds(it.toInstant().toEpochMilli()) }

    private fun instantToOdt(i: Instant?): OffsetDateTime? =
        i?.let { OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(it.toEpochMilliseconds()), ZoneOffset.UTC) }

    private fun odtOf(i: Instant): OffsetDateTime = instantToOdt(i) ?: OffsetDateTime.now()
}
