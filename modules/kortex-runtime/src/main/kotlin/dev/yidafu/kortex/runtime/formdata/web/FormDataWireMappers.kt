package dev.yidafu.kortex.runtime.formdata.web

import dev.yidafu.kortex.runtime.api.model.CloseReason
import dev.yidafu.kortex.runtime.api.model.DataRow
import dev.yidafu.kortex.runtime.api.model.DataSchema
import dev.yidafu.kortex.runtime.api.model.DataSchemaColumn
import dev.yidafu.kortex.runtime.api.model.DeadlineMark
import dev.yidafu.kortex.runtime.api.model.DeadlineSegment
import dev.yidafu.kortex.runtime.api.model.DocumentSummary
import dev.yidafu.kortex.runtime.api.model.DraftDocument
import dev.yidafu.kortex.runtime.api.model.DraftRow
import dev.yidafu.kortex.runtime.api.model.DraftSaveRequest
import dev.yidafu.kortex.runtime.api.model.ExtensionView
import dev.yidafu.kortex.runtime.api.model.FlowActivity
import dev.yidafu.kortex.runtime.api.model.FlowSegment
import dev.yidafu.kortex.runtime.api.model.FormDataDetail
import dev.yidafu.kortex.runtime.api.model.FormDataDocument
import dev.yidafu.kortex.runtime.api.model.FormDataListEntry
import dev.yidafu.kortex.runtime.api.model.FormDataMutationResult
import dev.yidafu.kortex.runtime.api.model.GateView
import dev.yidafu.kortex.runtime.api.model.OperationFlags
import dev.yidafu.kortex.runtime.api.model.OrderSegment
import dev.yidafu.kortex.runtime.api.model.PendingExtensionSummary
import dev.yidafu.kortex.runtime.api.model.RenderPackageSegment
import dev.yidafu.kortex.runtime.api.model.RenderPackageSegmentData
import dev.yidafu.kortex.runtime.api.model.SlaProjectionSummary
import dev.yidafu.kortex.runtime.api.model.SourceChannel
import dev.yidafu.kortex.runtime.api.model.VersionMeta
import dev.yidafu.kortex.runtime.api.model.WoPriority
import dev.yidafu.kortex.runtime.api.model.WorkOrderStatus
import dev.yidafu.kortex.runtime.formdata.core.DocumentMutationResult
import dev.yidafu.kortex.runtime.formdata.core.odtToInstant
import dev.yidafu.kortex.runtime.formdata.core.query.DataSchemaData
import dev.yidafu.kortex.runtime.formdata.core.query.DeadlineMarkEnricher
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentDetailAggregator
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentQueryService
import dev.yidafu.kortex.runtime.formdata.core.query.DraftUpsertCommand
import dev.yidafu.kortex.runtime.formdata.core.query.ListPredicates
import dev.yidafu.kortex.runtime.formdata.core.query.RenderDataSegmentBuilder
import dev.yidafu.kortex.runtime.formdata.domain.table.ExtensionRow
import dev.yidafu.kortex.runtime.formdata.domain.table.FormDataVersionRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGateRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderDraftRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import dev.yidafu.kortex.runtime.formdata.infra.gateway.RowData
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 运行态 wire 投影族（2026-12-06 行数预算拆分批自 FormDataController 拆出——端点层与投影层分离；
 * web 协议层 kover 排除口径按 package 生效，本文件同面豁免）。投影纯函数无状态，controller 同包直呼。
 */

internal fun toMutationResult(result: DocumentMutationResult) =
    FormDataMutationResult(
        businessKey = result.businessKey,
        docVersion = result.docVersion,
        status = statusOf(result.status),
        decisionId = result.decisionId,
        assigneeKey = result.assigneeKey,
        poolKey = result.poolKey,
    )

internal fun toDocument(result: DocumentQueryService.FormDataDocumentResult): FormDataDocument {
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

internal fun toListEntry(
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

internal fun toDocumentSummary(
    row: WorkOrderRow,
    marks: DeadlineMarkEnricher.Marks,
    slaKey: String?,
): DocumentSummary =
    DocumentSummary(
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
        slaKey = slaKey, // 批量 slaKey 富化（FormSnapshotApi.snapshotsOf 批读——C9 接通投影列）
        slaDegraded = marks.degraded,
    )

internal fun toDetail(agg: DocumentDetailAggregator.DetailAggregate): FormDataDetail {
    val order = agg.order
    return FormDataDetail(
        businessKey = order.businessKey,
        formKey = order.formKey,
        docVersion = order.docVersion,
        status = statusOf(order.status),
        order =
            OrderSegment(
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
            OperationFlags(
                update = agg.operations.update,
                extensionApply = agg.operations.extensionApply,
                extensionDecide = agg.operations.extensionDecide,
            ),
        formData = agg.formData,
        renderPackage = agg.renderPackage?.let { toRenderPackage(it) },
        deadline =
            DeadlineSegment(
                deadlineAt = odtToInstant(agg.deadline.deadlineAt),
                sla =
                    agg.deadline.sla?.let {
                        SlaProjectionSummary(
                            conclusion = it.conclusion,
                            escalated = it.escalated,
                        )
                    },
                pendingExtension =
                    agg.deadline.pendingExtension?.let {
                        PendingExtensionSummary(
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
                FlowSegment(
                    hasFlow = true,
                    instanceState = it.instanceState,
                    defKey = it.defKey,
                    defName = it.defName,
                    activities =
                        it.activities.map { a ->
                            FlowActivity(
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

internal fun toRenderPackage(pkg: RenderDataSegmentBuilder.RenderPackageData): RenderPackageSegment =
    RenderPackageSegment(
        viewMode =
            when (pkg.viewMode) {
                RenderDataSegmentBuilder.ViewMode.EDIT -> {
                    RenderPackageSegment.ViewMode.EDIT
                }

                RenderDataSegmentBuilder.ViewMode.START -> {
                    RenderPackageSegment.ViewMode.START
                }

                RenderDataSegmentBuilder.ViewMode.TASK -> {
                    RenderPackageSegment.ViewMode.TASK
                }

                RenderDataSegmentBuilder.ViewMode.HISTORY -> {
                    RenderPackageSegment.ViewMode.HISTORY
                }
            },
        editablePaths = pkg.editablePaths,
        data =
            RenderPackageSegmentData(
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
        // R15-6 块级裁剪段（旧链路 = 空集/nil，前端回落快照三读——零回归）
        visibleBlocks = pkg.visibleBlocks,
        editableBlocks = pkg.editableBlocks,
        form = pkg.form,
        degraded = pkg.degraded,
    )

internal fun toVersionMeta(row: FormDataVersionRow) =
    VersionMeta(
        docVersion = row.docVersion,
        createdBy = row.createBy,
        createdAt = checkNotNull(odtToInstant(row.createTime)) { "快照时刻不可空" },
        reason = null,
    )

internal fun toDraftCommand(request: DraftSaveRequest) =
    DraftUpsertCommand(
        formKey = request.formKey,
        schemaVersion = request.schemaVersion,
        title = request.title,
        payload = request.payload,
        versionNo = request.versionNo,
    )

internal fun toDraftRow(row: WorkOrderDraftRow): DraftRow =
    DraftRow(
        draftId = row.draftId,
        formKey = row.formKey,
        versionNo = row.versionNo,
        title = row.title,
        schemaVersion = row.schemaVersion,
        updatedAt = odtToInstant(row.updateTime),
    )

internal fun toDraftDocument(row: WorkOrderDraftRow): DraftDocument =
    DraftDocument(
        draftId = row.draftId,
        formKey = row.formKey,
        schemaVersion = row.schemaVersion,
        payload = row.payload,
        versionNo = row.versionNo,
        title = row.title,
        updatedAt = odtToInstant(row.updateTime),
    )

internal fun toDataSchema(schema: DataSchemaData): DataSchema =
    DataSchema(
        tableName = schema.tableName,
        tableType =
            DataSchema.TableType
                .valueOf(schema.tableType),
        columns =
            schema.columns.map {
                DataSchemaColumn(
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

internal fun toDataRow(row: RowData): DataRow {
    val cells =
        JsonObject(
            row.cells.mapValues { (_, v) -> JsonPrimitive(v) },
        )
    return DataRow(
        rowId = row.rowId,
        cells = cells,
        businessKey = row.businessKey,
        mainRowId = row.mainRowId,
        rowNo = row.rowNo,
        primary = row.primary,
        docStatus = row.docStatus?.let { statusOf(it) },
    )
}

internal fun toExtensionView(row: ExtensionRow) =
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

internal fun toGateView(row: WoGateRow) =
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

internal fun statusOf(name: String) =
    WorkOrderStatus
        .valueOf(name)

internal fun priorityOf(name: String?) =
    name?.let {
        WoPriority
            .valueOf(it)
    }

internal fun channelOf(name: String) =
    SourceChannel
        .valueOf(name)

internal fun closeReasonOf(name: String) =
    CloseReason
        .valueOf(name)
