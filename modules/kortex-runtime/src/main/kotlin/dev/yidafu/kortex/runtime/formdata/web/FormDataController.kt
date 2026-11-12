package dev.yidafu.kortex.runtime.formdata.web

import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.api.SubmitFields
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.SubtablePayload
import dev.yidafu.kortex.runtime.api.model.ExtensionCreateRequest
import dev.yidafu.kortex.runtime.api.model.ExtensionOperationRequest
import dev.yidafu.kortex.runtime.api.model.ExtensionView
import dev.yidafu.kortex.runtime.api.model.FormDataDocument
import dev.yidafu.kortex.runtime.api.model.FormDataListEntry
import dev.yidafu.kortex.runtime.api.model.FormDataMutationResult
import dev.yidafu.kortex.runtime.api.model.FormDataPage
import dev.yidafu.kortex.runtime.api.model.FormDataSubmitRequest
import dev.yidafu.kortex.runtime.api.model.LoadSummaryEntry
import dev.yidafu.kortex.runtime.api.model.TransitionEntry
import dev.yidafu.kortex.runtime.api.model.TransitionPage
import dev.yidafu.kortex.runtime.api.model.WorkOrderActionRequest
import dev.yidafu.kortex.runtime.api.model.WorkOrderActionResult
import dev.yidafu.kortex.runtime.api.rest.FormDataApi
import dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitService
import dev.yidafu.kortex.runtime.formdata.core.extension.ExtensionService
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentQueryService
import dev.yidafu.kortex.runtime.formdata.core.query.WorkOrderVisibilityService
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommand
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import java.time.OffsetDateTime
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 运行态控制器（实现 runtime.yaml 生成接口 FormDataApi——11 操作全量；ActorInfo 从 X-Actor-Id
 * 头经生成接口参数装配）。幂等键透传域命令；分页钳制 1..200 在服务面。
 */

@RestController
class FormDataController(
    private val submitService: DocumentSubmitService,
    private val commandService: WorkOrderCommandService,
    private val queryService: DocumentQueryService,
    private val visibilityService: WorkOrderVisibilityService,
    private val transitionRepo: dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderTransitionRepository,
    private val extensionService: ExtensionService,
) : FormDataApi {
    override fun createFormData(
        xActorId: String,
        formDataSubmitRequest: FormDataSubmitRequest,
        idempotencyKey: String?,
    ): ResponseEntity<FormDataMutationResult> {
        val cmd = toCommand(formDataSubmitRequest, xActorId, idempotencyKey, null)
        return ResponseEntity.ok(toMutationResult(submitService.create(cmd)))
    }

    override fun listFormData(
        xActorId: String,
        scope: String,
        handlerActor: String?,
        poolKey: String?,
        page: Int,
        size: Int,
    ): ResponseEntity<FormDataPage> {
        val (rows, total) =
            visibilityService.pageByScope(
                scope = scope,
                actor = xActorId,
                handlerActor = handlerActor,
                poolKey = poolKey,
                page = page,
                size = size,
            )
        return ResponseEntity.ok(
            FormDataPage(items = rows.map { toListEntry(it) }, total = total),
        )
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
                    oldestAt = it.oldestAt.let { t -> Instant.parse(t) },
                )
            },
        )

    override fun getFormData(
        xActorId: String,
        businessKey: String,
        docVersion: Int?,
    ): ResponseEntity<FormDataDocument> {
        val result = queryService.detail(businessKey, docVersion, xActorId)
        return ResponseEntity.ok(toDocument(result))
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
        val (rows, total) = transitionRepo.pageByBusinessKey(businessKey, page, size.coerceIn(1, 200))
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
                            occurredAt = Instant.parse(it.occurredAt.toString()),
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
                requestedDeadlineAt = OffsetDateTime.parse(extensionCreateRequest.requestedDeadlineAt.toString()),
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

    // ------------------------------------------------------------ 装配与投影

    private fun toCommand(
        request: FormDataSubmitRequest,
        actor: String,
        idemKey: String?,
        businessKey: String?,
    ) = dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitCommand(
        formKey = request.formKey,
        payload = parsePayload(request.payload),
        title = request.title,
        description = request.description,
        priority = request.priority?.name,
        sourceChannel = request.sourceChannel?.name,
        sourceSystem = request.sourceSystem,
        deadlineAt = request.deadlineAt?.toString()?.let { OffsetDateTime.parse(it) },
        longitude = request.longitude,
        latitude = request.latitude,
        coordSystem = null,
        actor = ActorInfo(actor),
        idemKey = idemKey,
        businessKey = businessKey,
    )

    /** payload 线格式解析（SubmitPayload main/subtables/clearedKeys/rowOperations 同名同形） */
    internal fun parsePayload(payload: kotlinx.serialization.json.JsonElement): SubmitPackage {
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
            startedAt = Instant.parse(order.startedAt.toString()),
            handlerActor = order.handlerActor,
            handlerName = order.handlerName,
            poolKey = order.poolKey,
            poolName = order.poolName,
            sourceChannel = channelOf(order.sourceChannel),
            sourceSystem = order.sourceSystem,
            deadlineAt = order.deadlineAt?.let { Instant.parse(it.toString()) },
            longitude = order.longitude?.toDouble(),
            latitude = order.latitude?.toDouble(),
            coordSystem = order.coordSystem,
            processingStartedAt = order.processingStartedAt?.let { Instant.parse(it.toString()) },
            completedAt = order.completedAt?.let { Instant.parse(it.toString()) },
            assignedAt = order.assignedAt?.let { Instant.parse(it.toString()) },
            closeReason = order.closeReason?.let { closeReasonOf(it) },
            payload = result.payload,
            versionNo = order.versionNo,
        )
    }

    private fun toListEntry(row: WorkOrderRow) =
        FormDataListEntry(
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
            deadlineAt = row.deadlineAt?.let { Instant.parse(it.toString()) },
            startedAt = Instant.parse(row.startedAt.toString()),
            overdue = row.deadlineAt?.isBefore(OffsetDateTime.now()) == true && !listOf("CLOSED", "CANCELLED").contains(row.status),
        )

    private fun toExtensionView(row: dev.yidafu.kortex.runtime.formdata.domain.table.ExtensionRow) =
        ExtensionView(
            id = row.id,
            businessKey = row.businessKey,
            applicant = row.applicant,
            origDeadlineAt = row.origDeadlineAt?.let { Instant.parse(it.toString()) },
            requestedDeadlineAt = Instant.parse(row.requestedDeadlineAt.toString()),
            reason = row.reason,
            status = ExtensionView.Status.valueOf(row.status),
            dispatchRuleKey = row.dispatchRuleKey,
            approverActor = row.approverActor,
            approvedAt = row.approvedAt?.let { Instant.parse(it.toString()) },
            approveComment = row.approveComment,
            createdAt = Instant.parse(row.createTime.toString()),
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
}
