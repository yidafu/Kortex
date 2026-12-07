package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.intake.api.IdempotencyScope
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.FormDataWriteTrigger
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.OrgMembershipPort
import dev.yidafu.kortex.runtime.api.SlaDocumentClockPort
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.WoTypeApi
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchPort
import dev.yidafu.kortex.runtime.formdata.core.event.RuntimeEvents
import dev.yidafu.kortex.runtime.formdata.core.takeover.WriteInvocation
import dev.yidafu.kortex.runtime.formdata.core.takeover.WriteTakeoverDispatcher
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitValidationOutcome
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitValidator
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitViewRequest
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState
import dev.yidafu.kortex.runtime.formdata.domain.repository.FormDataVersionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.infra.gateway.GatewayBusinessDataWritePort
import java.time.OffsetDateTime
import kotlinx.datetime.Instant
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 提交编排（§4.12.1——创建/更新两时点，单事务）：幂等 → 校验管线 → 发号（创建）→ R11 CREATE
 * 命令特化（主表骨架 + R5 盖戳 + dept 固化 + deadline/坐标提取 + SLA onCreated + wo.created）→
 * 接管/默认级联 → 版本快照写（更新）→ diff 审计 → 发件箱。生命周期时点不经提交管线（§4.11.4）。
 */

/** 建单/更新命令（web 层装配——FormDataSubmitRequest 的域形态） */
data class DocumentSubmitCommand(
    val formKey: String,
    val payload: SubmitPackage,
    val title: String?,
    val description: String?,
    val priority: String?,
    val sourceChannel: String?,
    val sourceSystem: String?,
    val deadlineAt: OffsetDateTime?,
    val longitude: Double?,
    val latitude: Double?,
    val coordSystem: String?,
    val actor: ActorInfo,
    val idemKey: String? = null,
    val businessKey: String? = null, // 更新时点必填
    // E-1「带指定处理人的建单复合命令」/ A-10 外部初始态（仅创建时点生效；更新忽略）
    val initialStatus: String? = null,
    val assignee: String? = null,
)

@kotlinx.serialization.Serializable
data class DocumentMutationResult(
    val businessKey: String,
    val docVersion: Int,
    val status: String,
    val decisionId: Long? = null,
    val assigneeKey: String? = null,
    val poolKey: String? = null,
) {
    companion object {
        fun json(result: DocumentMutationResult): kotlinx.serialization.json.JsonElement =
            KJson.default.encodeToJsonElement(serializer(), result)

        fun ofJson(snapshot: kotlinx.serialization.json.JsonElement): DocumentMutationResult =
            KJson.default.decodeFromJsonElement(serializer(), snapshot)
    }
}

@Service
@Suppress("LongParameterList") // 编排事务聚合面 = §4.12.1 依赖全集（快照/发号前置/仓二件/接管/校验/平台件四/组织/命令）
class DocumentSubmitService(
    private val snapshotApi: FormSnapshotApi,
    private val woTypeApi: WoTypeApi,
    private val orderRepo: WorkOrderRepository,
    private val dataVersionRepo: FormDataVersionRepository,
    private val portFactory: GatewayBusinessDataWritePort,
    private val takeover: WriteTakeoverDispatcher,
    private val validator: SubmitValidator,
    idempotency: IdempotencyPort,
    private val outbox: OutboxPublisher,
    private val audit: AuditRecorder,
    private val slaClock: SlaDocumentClockPort,
    private val orgPort: OrgMembershipPort,
    private val commandService: dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService,
    private val gateService: dev.yidafu.kortex.runtime.formdata.core.workorder.GateService,
    private val dispatchPort: WorkOrderDispatchPort,
) {
    // 幂等胶水单源（WriteIdempotencySupport 收敛批——回放形态注入：首响应 = DocumentMutationResult 快照）
    private val idemSupport =
        WriteIdempotencySupport(idempotency) { snapshot ->
            DocumentMutationResult.ofJson(KJson.default.parseToJsonElement(snapshot))
        }

    /** 创建（原 START 时点——§4.12.1） */
    @Transactional(rollbackFor = [Exception::class])
    @Suppress("LongMethod", "SwallowedException") // 单事务编排 = §4.12.1 步序原文（拆段割裂事务叙事；分派异常吸收 = PRD 硬约束 3）
    fun create(cmd: DocumentSubmitCommand): DocumentMutationResult {
        val idemCreate =
            idemSupport.begin(
                cmd.idemKey,
                cmd.actor.username,
                IdempotencyScope.DOCUMENT_CREATE,
                DocumentSubmitSupport.digestOf(cmd),
            )
        idemCreate.replay?.let { return it }
        val snapshot = snapshotApi.publishedSnapshot(cmd.formKey)
        val prefix =
            woTypeApi.getPrefixByForm(cmd.formKey)
                ?: throw KortexException(ErrorCodes.VALIDATION_FAILED, "表单未绑定工单类型前缀，拒绝发起（${cmd.formKey}）")
        val outcome = validate(snapshot, cmd, FormDataWriteTrigger.CREATE)

        val now = OffsetDateTime.now()
        // R4/R5 定值链：deadline 显式入参 → 快照 semantic_role=deadline 字段值 → 绑定 SLA 策略计算 → null；
        // 坐标同链。策略计算 = 60100 等级时限（18h/24h）与 20100 报文截止的类型时限入口。
        val deadlineAt =
            cmd.deadlineAt
                ?: extractDeadline(snapshot, cmd.payload)
                ?: slaClock.deadlineFor(snapshot.publishConfig.slaKey, now.toString())?.let(::parseInstantOrNull)
        val longitude = cmd.longitude
        val latitude = cmd.latitude
        checkCoord(longitude, latitude)
        if (deadlineAt != null && deadlineAt.isBefore(now)) {
            throw KortexException(RuntimeErrorCodes.WO_DEADLINE_PAST, "截止时间早于当前时刻")
        }
        val businessKey = issueNo(prefix, now)
        val dept = orgPort.deptOf(cmd.actor.username)
        // R11-f 审批绑定判定（切片 D 真实化）：声明面单源 = publishConfig.approvalKey 非空
        // （流程域核心设计 §2.13——审批前置段引用面，值 = 流程定义键；缺省 null = 无审批直进待分派）
        val approvalBound = !snapshot.publishConfig.approvalKey.isNullOrBlank()
        // E-1 / A-10：外部初始态与指定处理人（建单即处理中复合命令）。审批绑定单不接受外部初始态——
        // 审批前置段必须先走；显式初始态只在无审批单据上生效。
        val state = createStateOf(cmd, approvalBound)
        val status = state.status
        orderRepo.insert(
            businessKey = businessKey,
            formKey = snapshot.formKey,
            formVersion = snapshot.version,
            dispatchReleaseId = dispatchPort.releaseIdAtCreation(snapshot),
            woTypeCode = snapshot.woTypeCode ?: "000000",
            deptCode = dept?.code ?: "ROOT",
            deptName = dept?.name ?: "未解析部门",
            title = cmd.title,
            description = cmd.description,
            priority = cmd.priority ?: "NORMAL",
            startedBy = cmd.actor.username,
            startedByName = cmd.actor.displayName,
            sourceChannel = cmd.sourceChannel ?: "APP",
            sourceSystem = cmd.sourceSystem,
            deadlineAt = deadlineAt,
            longitude = longitude?.toBigDecimal(),
            latitude = latitude?.toBigDecimal(),
            status = status,
            actor = cmd.actor.username,
            now = now,
            coordSystem = cmd.coordSystem ?: "GCJ02",
            handlerActor = state.holder,
            handlerName = state.holder,
            assignedAt = state.holder?.let { now },
            processingStartedAt = if (state.processingNow) now else null,
            completedAt = if (state.terminalNow) now else null,
            closeReason = DocumentSubmitSupport.terminalCloseReasonOf(status, cmd.initialStatus),
        )
        val order = orderRepo.requireByBusinessKey(businessKey)
        hookCreateSla(businessKey, status, deadlineAt, now, snapshot.publishConfig.slaKey, approvalBound)
        // R11-f 审批前置段（切片 D）+ 闸位化归并（§4.11.13——PRE 闸位行建单即插行，结论路径全对齐）：
        // 审批绑定单据建审批流程实例（PRE 引擎键 = businessKey 直通——uk_flow_business_key 一单据一实例
        // 语义保持；引擎命令经 FlowApprovalAdapter 纯转发走 CommandDispatcher 单事务，I6 无旁路），
        // 自动派单随审批通过经 GateService 结论路由驱动（命令事务内同事务编排）
        if (approvalBound) {
            gateService.openPreGate(order, snapshot, cmd.actor, now)
        }

        // 表单数据行（Port 读写域不含 ORDER 根——§4.3-22）
        val port = portFactory.forSnapshot(snapshot, businessKey, now)
        takeover.dispatch(
            WriteInvocation(
                trigger = FormDataWriteTrigger.CREATE,
                businessKey = businessKey,
                orderRow = order.toOrderSnapshot(),
                actor = cmd.actor,
                documentSource =
                    dev.yidafu.kortex.runtime.api
                        .DocumentSource(snapshot.formKey, snapshot.woTypeCode, snapshot.bizPrefix),
                normalized = outcome.normalized,
                publishConfig = snapshot.publishConfig,
                portImpl = port,
            ),
        )
        val tree = port.readTree(businessKey)
        dataVersionRepo.insert(businessKey, order.docVersion, tree, cmd.actor.username, now)
        val eventId = CryptoBox.sha256Hex("$businessKey|CREATE|${cmd.actor.username}|${cmd.idemKey.orEmpty()}")
        outbox.publish(
            KEvent(
                eventId = eventId,
                eventType = RuntimeEvents.FORM_DATA_CREATED,
                occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
                actor = ActorSnapshot(username = cmd.actor.username),
                scope = KEventScope(businessKey = businessKey, formKey = snapshot.formKey),
                payload = buildJsonObject { put("status", status) },
            ),
        )
        outbox.publish(
            KEvent(
                // 域事件 id 独立确定性构造（64 上限内——A4 期 "$eventId-wo" 64+3=67 溢出实证坑，A4 期
                // outbox 尚为 stub 未及爆，D 批全链 E2E 首踩；输入异源即异 id，与数据事件同族不同锚）
                eventId = CryptoBox.sha256Hex("$businessKey|CREATE-WO|${cmd.actor.username}|${cmd.idemKey.orEmpty()}"),
                eventType = RuntimeEvents.ofAction("CREATE"),
                occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
                actor = ActorSnapshot(username = cmd.actor.username),
                scope = KEventScope(businessKey = businessKey, formKey = snapshot.formKey),
                payload = buildJsonObject { put("status", status) },
            ),
        )
        audit
            .record(
                AuditEntry(
                    action = "FORM_DATA_CREATE",
                    businessKey = businessKey,
                    actor = cmd.actor.username,
                    detail =
                        buildJsonObject {
                            put("docVersion", order.docVersion)
                        },
                ),
            )
        // 自动派单触发（无审批面；§4.12.1 dispatchHook——分派异常/空结果不阻塞，PRD 硬约束；
        // 唯一处置人 = 派单即接单直达 PROCESSING，见 dispatchOnCreate）
        val dispatchOutcome = dispatchOnCreate(businessKey, cmd, status, deadlineAt)
        val result =
            DocumentMutationResult(
                businessKey = businessKey,
                docVersion = order.docVersion,
                status = orderRepo.requireByBusinessKey(businessKey).status,
                decisionId = dispatchOutcome?.decisionId,
                assigneeKey = dispatchOutcome?.assigneeKey,
                poolKey = dispatchOutcome?.poolKey,
            )
        idemSupport.complete(idemCreate.recordId, DocumentMutationResult.json(result).toString())
        return result
    }

    /** 更新（原 COMPLETE 时点——§4.12.1） */
    @Transactional(rollbackFor = [Exception::class])
    fun update(cmd: DocumentSubmitCommand): DocumentMutationResult {
        val businessKey =
            cmd.businessKey
                ?: throw KortexException(ErrorCodes.VALIDATION_FAILED, "更新须携带 businessKey")
        val idemUpdate =
            idemSupport.begin(
                cmd.idemKey,
                cmd.actor.username,
                IdempotencyScope.DOCUMENT_UPDATE,
                DocumentSubmitSupport.digestOf(cmd),
            )
        idemUpdate.replay?.let { return it }
        val order = orderRepo.requireByBusinessKey(businessKey)
        if (order.status == WoState.CLOSED.name || order.status == WoState.CANCELLED.name) {
            throw KortexException(ErrorCodes.STATE_CONFLICT, "终态单据拒改（${order.status}）")
        }
        // 改单资格：申请人 / 当前处理人 / 主管（部门子树）；其余 40302（原实现任意 actor 可改他人单）
        if (cmd.actor.username != order.startedBy &&
            cmd.actor.username != order.handlerActor &&
            !orgPort.deptSubtreeOf(cmd.actor.username).contains(order.deptCode)
        ) {
            throw KortexException(ErrorCodes.FORBIDDEN, "仅申请人、处理人或主管可改单")
        }
        val snapshot = snapshotApi.snapshotForWrite(businessKey)
        val outcome = validate(snapshot, cmd, FormDataWriteTrigger.UPDATE)

        val now = OffsetDateTime.now()
        val port = portFactory.forSnapshot(snapshot, businessKey, now)
        takeover.dispatch(
            WriteInvocation(
                trigger = FormDataWriteTrigger.UPDATE,
                businessKey = businessKey,
                orderRow = order.toOrderSnapshot(),
                actor = cmd.actor,
                documentSource =
                    dev.yidafu.kortex.runtime.api
                        .DocumentSource(snapshot.formKey, snapshot.woTypeCode, snapshot.bizPrefix),
                normalized = outcome.normalized,
                publishConfig = snapshot.publishConfig,
                portImpl = port,
            ),
        )
        // 版本快照写 + docVersion++（固定时点壳件——接管不可达，§4.6）
        val tree = port.readTree(businessKey)
        val updated =
            dev.yidafu.kortex.runtime.formdata.domain.repository.requireCas(
                orderRepo.bumpDocVersion(businessKey, order.versionNo, order.docVersion, cmd.actor.username, now),
                "更新单据",
            )
        dataVersionRepo.insert(businessKey, updated.docVersion, tree, cmd.actor.username, now)
        outbox.publish(
            KEvent(
                eventId = CryptoBox.sha256Hex("$businessKey|UPDATE|${updated.docVersion}"),
                eventType = RuntimeEvents.FORM_DATA_UPDATED,
                occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
                actor = ActorSnapshot(username = cmd.actor.username),
                scope = KEventScope(businessKey = businessKey, formKey = updated.formKey),
            ),
        )
        audit
            .record(
                AuditEntry(
                    action = "FORM_DATA_UPDATE",
                    businessKey = businessKey,
                    actor = cmd.actor.username,
                    detail =
                        buildJsonObject {
                            put("docVersion", updated.docVersion)
                        },
                ),
            )
        val result = DocumentMutationResult(businessKey = businessKey, docVersion = updated.docVersion, status = updated.status)
        idemSupport.complete(idemUpdate.recordId, DocumentMutationResult.json(result).toString())
        return result
    }

    // ------------------------------------------------------------ 内部

    private fun validate(
        snapshot: dev.yidafu.kortex.runtime.api.PublishedSnapshot,
        cmd: DocumentSubmitCommand,
        trigger: FormDataWriteTrigger,
    ): SubmitValidationOutcome =
        validator.validate(
            snapshot,
            cmd.payload,
            SubmitViewRequest(
                trigger = trigger,
                businessKey = cmd.businessKey,
                actor = cmd.actor.username,
            ),
        )

    /** deadline 提取（快照 semantic_role='deadline' 字段值——extractDeadlineAt 同构） */
    private fun extractDeadline(
        snapshot: dev.yidafu.kortex.runtime.api.PublishedSnapshot,
        payload: SubmitPackage,
    ): OffsetDateTime? {
        val field = snapshot.fields.firstOrNull { it.semanticRole == "deadline" } ?: return null
        val value = payload.fields.main[field.fieldKey] ?: return null
        val text = (value as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return null
        return parseInstantOrNull(text)
    }

    @Suppress("SwallowedException") // 宽松提取面：非 ISO 形态 = 无值（extractDeadlineAt 同构语义）
    private fun parseInstantOrNull(text: String): OffsetDateTime? =
        try {
            OffsetDateTime.parse(text)
        } catch (ex: Exception) {
            null
        }

    private fun checkCoord(
        longitude: Double?,
        latitude: Double?,
    ) {
        if (longitude != null && (longitude < -180.0 || longitude > 180.0)) {
            throw KortexException(RuntimeErrorCodes.WO_COORD_INVALID, "经度越界（±180）：$longitude")
        }
        if (latitude != null && (latitude < -90.0 || latitude > 90.0)) {
            throw KortexException(RuntimeErrorCodes.WO_COORD_INVALID, "纬度越界（±90）：$latitude")
        }
    }

    /** 发号（编排内置壳件 §4.6——前缀 + 日期 + 随机尾；uk 兜底唯一性） */
    private fun issueNo(
        prefix: String,
        now: OffsetDateTime,
    ): String {
        val date = now.toLocalDate().toString().replace("-", "")
        val tail =
            java.util.UUID
                .randomUUID()
                .toString()
                .replace("-", "")
                .take(10)
                .uppercase()
        return "$prefix$date$tail"
    }

    /** 建单状态载体（E-1/A-10 解析产物——是否落处理人/首响时点/终态时点） */
    private data class CreateState(
        val status: String,
        val holder: String?,
        val processingNow: Boolean,
        val terminalNow: Boolean,
    )

    private fun createStateOf(
        cmd: DocumentSubmitCommand,
        approvalBound: Boolean,
    ): CreateState {
        val initial = DocumentSubmitSupport.initialStatusOf(cmd.initialStatus, approvalBound, cmd.formKey)
        val assignee = cmd.assignee?.trim()?.takeIf { it.isNotEmpty() }
        if (initial == WoState.PROCESSING && assignee == null) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "建单即处理中（initialStatus=1）须同时指定 assignee")
        }
        if (assignee != null && !orgPort.isActive(assignee)) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "指定处理人不在职：$assignee")
        }
        val state = initial ?: if (approvalBound) WoState.PENDING_APPROVAL else WoState.PENDING_DISPATCH
        return CreateState(
            status = state.name,
            holder = assignee?.takeIf { state != WoState.PENDING_DISPATCH },
            processingNow = state == WoState.PROCESSING,
            terminalNow = state == WoState.CLOSED || state == WoState.CANCELLED,
        )
    }

    /** 创建时点 SLA 接线（建单即处理中停表 / 初始终态止表 / 其余按无审批 arm） */
    private fun hookCreateSla(
        businessKey: String,
        status: String,
        deadlineAt: OffsetDateTime?,
        now: OffsetDateTime,
        slaKey: String?,
        approvalBound: Boolean,
    ) {
        slaClock.onCreated(businessKey, deadlineAt?.toString(), now.toString(), slaKey, status)
        when (WoState.valueOf(status)) {
            // 建单即处理中：首响时点同事务落主表，停表并同步 SLA 投影（不再 arm）
            WoState.PROCESSING -> {
                slaClock.onProcessingStarted(businessKey)
                slaClock.disarm(businessKey)
            }

            // 建单即终态（A-10 映射 2/3/99）：SLA 直接止表，不 arm
            WoState.CLOSED, WoState.CANCELLED -> slaClock.onClosed(businessKey, status)

            else -> {
                // R11-e 首响钟武装（§4.11.5——创建（无审批）时点 arm；审批路径 arm 随 APPROVE 钩点；
                // null = SLA 域按绑定策略 TTO 自算，执行器不计算策略）
                if (!approvalBound) slaClock.arm(businessKey, null)
            }
        }
    }

    /** 建单自动派单 + 60100 派单即接单（唯一处置人 → ACCEPT 直达 PROCESSING；失败吸收不阻塞建单） */
    @Suppress("SwallowedException")
    private fun dispatchOnCreate(
        businessKey: String,
        cmd: DocumentSubmitCommand,
        status: String,
        deadlineAt: OffsetDateTime?,
    ): dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandResult? {
        if (status != WoState.PENDING_DISPATCH.name) return null
        // A-10：报文自带执行人（status=0 等）不改初始态，作为指定处理人走分派（PENDING_DISPATCH → PENDING_ACCEPT）
        val manualAssignee = cmd.assignee?.trim()?.takeIf { it.isNotEmpty() }
        val outcome =
            try {
                commandService.dispatchForWorkOrder(
                    dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommand(
                        businessKey = businessKey,
                        action = dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.DISPATCH,
                        actor = cmd.actor,
                        targetHandlerActor = manualAssignee,
                        dispatchTriggerType = DispatchTriggerType.WO_CREATED,
                        dispatchRuleInputs = DocumentSubmitSupport.dispatchRuleInputsOf(cmd, deadlineAt),
                        dispatchCoordinate = DocumentSubmitSupport.coordinateOf(cmd),
                    ),
                )
            } catch (ex: Exception) {
                // 分派异常吸收：落池留痕已在命令侧 degraded 事件；不阻塞建单（PRD 硬约束 3）
                return null
            }
        // 仅规则自动派单命中唯一处置人才「派单即接单」；报文指定处理人保持待接单（需人工接单）
        if (manualAssignee == null && outcome.assigneeKey != null && outcome.toStatus == WoState.PENDING_ACCEPT.name) {
            runCatching {
                commandService.dispatchForWorkOrder(
                    dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommand(
                        businessKey = businessKey,
                        action = dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.ACCEPT,
                        actor = ActorInfo(outcome.assigneeKey),
                    ),
                )
            }
        }
        return outcome
    }
}
