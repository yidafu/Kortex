package dev.yidafu.kortex.runtime.formdata.core.workorder

import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.intake.api.IdempotencyBegin
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.intake.api.IdempotencyScope
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.OrgMembershipPort
import dev.yidafu.kortex.runtime.api.SlaDocumentClockPort
import dev.yidafu.kortex.runtime.api.WorkOrderApprovalPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchTrigger
import dev.yidafu.kortex.runtime.formdata.core.event.RuntimeEvents
import dev.yidafu.kortex.runtime.formdata.domain.repository.HolderUpdate
import dev.yidafu.kortex.runtime.formdata.domain.repository.TerminalUpdate
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderPoolRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderTransitionRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import java.security.MessageDigest
import java.time.OffsetDateTime
import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/*
 * 工单状态命令服务（§4.12.3 命令管线执行面）：同事务四件套 = 状态 CAS UPDATE + 迁移日志 INSERT
 * + outbox INSERT + 审计 record；三层幂等 = ①API 幂等键回放 ②CAS guard + 重载分类 ③event_id 唯一。
 * 端口 stub 落池（WorkOrderDispatchPort/SLA/组织——infra/port 缺省装配，切片 B/C4/D 换真）。
 */

/** 状态命令（web 层装配；idemKey = Idempotency-Key 头） */
data class WorkOrderCommand(
    val businessKey: String,
    val action: WoAction,
    val actor: ActorInfo,
    val reason: String? = null,
    val targetHandlerActor: String? = null,
    val targetPoolKey: String? = null,
    val closeReason: String? = null,
    val idemKey: String? = null,
    // 闸位结论驱动标记（§4.11.13-三-4——GateService.onGateConcluded 唯一合法置位：跳过「提交人资格」
    // guard〔审批人 ≠ handler〕，改验闸位行 IN_FLIGHT 即资格；同时跳过命令入口闸位改道防重入）
    val gateInstanceId: String? = null,
)

/** 命令结果（WorkOrderActionResult 的域载体；eventId = 幂等锚回显） */
@Serializable
data class WorkOrderCommandResult(
    val businessKey: String,
    val fromStatus: String,
    val toStatus: String,
    val eventId: String,
    val decisionId: Long? = null,
    val assigneeKey: String? = null,
    val poolKey: String? = null,
) {
    companion object {
        fun json(result: WorkOrderCommandResult): JsonElement = KJson.default.encodeToJsonElement(serializer(), result)

        fun ofJson(snapshot: JsonElement): WorkOrderCommandResult = KJson.default.decodeFromJsonElement(serializer(), snapshot)
    }
}

@Service
@Suppress("LongParameterList") // 命令管线聚合面 = §4.12.3 依赖全集（仓三件 + 平台件四 + 端口二 + 闸位面）
class WorkOrderCommandService(
    private val orderRepo: WorkOrderRepository,
    private val transitionRepo: WorkOrderTransitionRepository,
    private val poolRepo: WorkOrderPoolRepository,
    private val idempotency: IdempotencyPort,
    private val outbox: OutboxPublisher,
    private val audit: AuditRecorder,
    private val dispatchPort: WorkOrderDispatchPort,
    private val slaClock: SlaDocumentClockPort,
    private val orgPort: OrgMembershipPort,
    private val approvalPort: WorkOrderApprovalPort,
    // @Lazy 断环：结论路由（GateService.onGateConcluded）运行期才触达本服务（ApprovalDecisionBridge 先例）
    @org.springframework.context.annotation.Lazy private val gateService: GateService,
) {
    @Transactional(rollbackFor = [Exception::class])
    fun execute(cmd: WorkOrderCommand): WorkOrderCommandResult = doExecute(cmd)

    /**
     * 建单自动派单入口（**调用方事务内直调**——不经独立事务：REQUIRES_NEW 看不见外层未提交的
     * 工单行〔自我可见性〕；亦不经 REQUIRED 代理边界〔异常跨界即标 rollback-only 毒化建单〕。
     * 本方法无 @Transactional = 无事务拦截器 = 异常由建单编排吸收（PRD 硬约束「分派异常不阻塞」）。
     */
    fun dispatchForWorkOrder(cmd: WorkOrderCommand): WorkOrderCommandResult = doExecute(cmd)

    /**
     * 闸位结论驱动命令入口（§4.11.13-三-4——GateService.onGateConcluded 事务内直调；无 @Transactional =
     * 无事务拦截器 = 40901 可作信号被 GateService 捕获置 ABANDONED 而不毒化结论事务——
     * dispatchForWorkOrder 同款「无注解直调」纪律，REQUIRED 代理边界毒化双坑实证的对偶面）。
     * gateInstanceId 置位是唯一合法调用形态（资格改验锚——跳过提交人资格 guard）。
     */
    fun executeGateDriven(cmd: WorkOrderCommand): WorkOrderCommandResult = doExecute(cmd)

    private fun doExecute(cmd: WorkOrderCommand): WorkOrderCommandResult {
        // 幂等层①（API Idempotency-Key；begin 判定先于一切写）。intake.api 契约三结果型——旧
        // InFlight 独立码 40902 随 Conflict 合并退役（并发重入经 impl 5s 轮询后同 40903 拒绝）
        var idemRecordId: String? = null
        if (cmd.idemKey != null) {
            when (val outcome = idempotency.begin(cmd.idemKey, cmd.actor.username, IdempotencyScope.DOCUMENT_UPDATE, digestOf(cmd))) {
                is IdempotencyBegin.Replay -> return replayOf(outcome.responseSnapshot)

                IdempotencyBegin.Conflict ->
                    throw KortexException(ErrorCodes.IDEMPOTENCY_DIGEST_MISMATCH, "幂等键冲突（同键异摘要或处理中超时）")

                is IdempotencyBegin.FirstTime -> {
                    idemRecordId = outcome.recordId
                    registerRollbackAbandon(idemRecordId)
                }
            }
        }
        val order = orderRepo.requireByBusinessKey(cmd.businessKey)
        val transition =
            WorkOrderStateMachine.resolve(WoState.valueOf(order.status), cmd.action)
                ?: throw KortexException(ErrorCodes.STATE_CONFLICT, "非法迁移：${order.status} × ${cmd.action}（迁移表外一律拒绝；终态不可变）")
        checkGuards(order, cmd, transition)

        // 闸位改道（§4.11.13-三——迁移表零改动，guard 分叉改道）：绑定在场 = 同事务闸位编排，
        // 原命令不执行；gateDriven 重入跳过防环。裁定④互斥在 commandGateBinding 前置（40928）。
        gateRedirectOf(order, cmd)?.let { gateResult ->
            idemRecordId?.let { idempotency.complete(it, WorkOrderCommandResult.json(gateResult).toString(), 200) }
            return gateResult
        }

        // DISPATCH/TRANSFER 目标解析（手工目标优先；DISPATCH 无目标 = 自动派单经端口）
        var decisionId: Long? = null
        var holder: HolderUpdate? = null
        if (transition.writesHolder) {
            val resolved = resolveTarget(order, cmd)
            decisionId = resolved.decisionId
            holder = resolved.holder
            if (holder == null) {
                // §4.11.6 结果应用 3：空结果落兜底池保持待分派（不阻塞——PRD 硬约束），记 degraded
                return emptyDispatchResult(cmd, order, decisionId)
            }
        }
        if (cmd.action == WoAction.ACCEPT && order.handlerActor == null) {
            // 认领路径（§4.11.4 迁移 #7 guard：actor ∈ pool 成员）：认领并写 handler、保留池
            holder = HolderUpdate(cmd.actor.username, cmd.actor.displayName, order.poolKey, order.poolName)
        }

        val eventId = eventIdOf(order, cmd, transition)
        val now = OffsetDateTime.now()
        val terminal = transition.terminalReason?.let { TerminalUpdate(closeReason = cmd.closeReason ?: it.name) }
        val updated =
            orderRepo.casTransition(
                businessKey = cmd.businessKey,
                expectedStatus = order.status,
                expectedVersionNo = order.versionNo,
                toStatus = transition.to.name,
                actor = cmd.actor.username,
                now = now,
                holder = holder,
                terminal = terminal,
                processingStart = transition.marksProcessingStart,
                clearHandler = transition.clearsHandler,
            ) ?: classifyOnReload(cmd, transition, eventId)

        // 同事务四件套之二：迁移日志（seq = 迁移后 version_no；uk(event_id) 即幂等层③）
        transitionRepo.insert(
            businessKey = cmd.businessKey,
            seq = updated.versionNo,
            fromStatus = order.status,
            toStatus = updated.status,
            action = cmd.action.name,
            actorKey = cmd.actor.username,
            actorName = cmd.actor.displayName,
            reason = cmd.reason,
            eventId = eventId,
            occurredAt = now,
            detail = transitionDetail(updated, holder),
            actor = cmd.actor.username,
        )
        clockHookOf(cmd.action, cmd.businessKey, updated.status)
        // R11-f 审批桥（切片 D）：审批绑定单据的 WITHDRAW 同事务撤审批实例（RECALL——发起人守卫
        // 在流程命令侧；实例缺席 = 幂等 no-op 缺席通道，未绑定审批单据 withdraw 空转）。
        // 闸位化泛化（§4.11.13-四）：PRE 行引擎键 = businessKey 同值——withdrawGate(businessKey) 零回归
        if (cmd.action == WoAction.WITHDRAW && order.status == WoState.PENDING_APPROVAL.name) {
            approvalPort.withdrawGate(cmd.businessKey, cmd.actor.username)
        }
        outbox.publish(
            KEvent(
                eventId = eventId,
                eventType = RuntimeEvents.ofAction(cmd.action.name),
                occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
                actor = ActorSnapshot(username = cmd.actor.username),
                scope = KEventScope(businessKey = cmd.businessKey, formKey = updated.formKey),
                payload = transitionDetail(updated, holder),
            ),
        )
        audit.record(
            AuditEntry(
                action = "WO_${cmd.action.name}",
                businessKey = cmd.businessKey,
                actor = cmd.actor.username,
                detail = transitionDetail(updated, holder),
            ),
        )
        val result =
            WorkOrderCommandResult(
                businessKey = cmd.businessKey,
                fromStatus = order.status,
                toStatus = updated.status,
                eventId = eventId,
                decisionId = decisionId,
                assigneeKey = holder?.handlerActor,
                poolKey = holder?.poolKey ?: updated.poolKey,
            )
        idemRecordId?.let { idempotency.complete(it, WorkOrderCommandResult.json(result).toString(), 200) }
        return result
    }

    /** 闸位改道判定（§4.11.13-三——CLOSE/CANCEL/TRANSFER 绑定在场 = 开闸编排；gateDriven 重入跳过） */
    private fun gateRedirectOf(
        order: WorkOrderRow,
        cmd: WorkOrderCommand,
    ): WorkOrderCommandResult? {
        if (cmd.gateInstanceId != null || cmd.action !in GATE_REDIRECT_ACTIONS) return null
        val binding = gateService.commandGateBinding(order, cmd) ?: return null
        return gateService.openGateForCommand(order, cmd, binding)
    }

    /** 非迁移动作：优先级调整（PRIORITY_CHANGE——写主表 + 事件，不占迁移 seq，§4.11.4） */
    @Transactional(rollbackFor = [Exception::class])
    fun changePriority(
        businessKey: String,
        priority: String,
        actor: ActorInfo,
    ) {
        val order = orderRepo.requireByBusinessKey(businessKey)
        if (WorkOrderStateMachine.isTerminal(WoState.valueOf(order.status))) {
            throw KortexException(ErrorCodes.STATE_CONFLICT, "终态单据不可调整优先级")
        }
        orderRepo.updatePriority(businessKey, priority, actor.username, OffsetDateTime.now())
        outbox.publish(
            KEvent(
                eventId = ulid(),
                eventType = RuntimeEvents.WO_PRIORITY_CHANGED,
                occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
                actor = ActorSnapshot(username = actor.username),
                scope = KEventScope(businessKey = businessKey, formKey = order.formKey),
                payload = buildJsonObject { put("priority", priority) },
            ),
        )
        audit.record(
            AuditEntry(
                action = "WO_PRIORITY_CHANGE",
                businessKey = businessKey,
                actor = actor.username,
                detail =
                    buildJsonObject {
                        put("priority", priority)
                    },
            ),
        )
    }

    // ------------------------------------------------------------ guard 执行

    @Suppress("ThrowsCount") // guard 规格逐条拒绝（40302/42201 各自语义面——§4.11.4 guard 列）
    internal fun checkGuards(
        order: WorkOrderRow,
        cmd: WorkOrderCommand,
        transition: WoTransition,
    ) {
        // 闸位结论驱动（§4.11.13-三-4）：跳过「提交人资格」guard（审批人 ≠ handler / ≠ 申请人），
        // 资格改验 = GateService.onGateConcluded 行 IN_FLIGHT 复核 + gateInstanceId 唯一置位；
        // 目标/必填类 guard（TARGET_ACTIVE / REASON_REQUIRED / DISPATCH_RESULT_NON_EMPTY）照常执行
        val actorGuardsActive = cmd.gateInstanceId == null
        transition.guards.forEach { guard ->
            when (guard) {
                Guard.APPLICANT -> checkApplicantGuard(order, cmd, actorGuardsActive)

                Guard.HANDLER_OR_SUPERVISOR -> checkHandlerOrSupervisorGuard(order, cmd, actorGuardsActive)

                Guard.HANDLER_OR_POOL_MEMBER -> checkHandlerOrPoolMemberGuard(order, cmd, actorGuardsActive)

                Guard.TARGET_ACTIVE -> {
                    if (cmd.targetHandlerActor != null && !orgPort.isActive(cmd.targetHandlerActor)) {
                        throw KortexException(ErrorCodes.VALIDATION_FAILED, "目标处理人不在职：${cmd.targetHandlerActor}")
                    }
                    if (cmd.targetPoolKey != null && !poolRepo.isEnabled(cmd.targetPoolKey)) {
                        throw KortexException(ErrorCodes.VALIDATION_FAILED, "目标池不存在或停用：${cmd.targetPoolKey}")
                    }
                }

                Guard.REASON_REQUIRED ->
                    if (cmd.reason.isNullOrBlank()) {
                        throw KortexException(ErrorCodes.VALIDATION_FAILED, "${cmd.action} 须携带 reason")
                    }

                // 目标非空在 resolveTarget 判（空结果走不改状态的落池路径）；审批人集 A4 fake 恒过
                Guard.DISPATCH_RESULT_NON_EMPTY, Guard.APPROVER_SET -> Unit
            }
        }
    }

    /** 申请人资格 guard（#5 撤回——gateDriven 结论驱动跳过：审批人 ≠ 申请人，§4.11.13-三-4） */
    private fun checkApplicantGuard(
        order: WorkOrderRow,
        cmd: WorkOrderCommand,
        actorGuardsActive: Boolean,
    ) {
        if (actorGuardsActive && cmd.actor.username != order.startedBy) {
            throw KortexException(ErrorCodes.FORBIDDEN, "仅申请人可执行（${cmd.action}）")
        }
    }

    /** 处理人/主管资格 guard（#8/#9/#10/#11——gateDriven 跳过，资格改验锚 = gateInstanceId 唯一置位） */
    private fun checkHandlerOrSupervisorGuard(
        order: WorkOrderRow,
        cmd: WorkOrderCommand,
        actorGuardsActive: Boolean,
    ) {
        if (actorGuardsActive &&
            cmd.actor.username != order.handlerActor &&
            !orgPort.deptSubtreeOf(cmd.actor.username).contains(order.deptCode)
        ) {
            throw KortexException(ErrorCodes.FORBIDDEN, "仅处理人或主管可执行（${cmd.action}）")
        }
    }

    /** 认领资格 guard（#7 接单——gateDriven 跳过；无处理人且未落池的结构负臂照常保留） */
    private fun checkHandlerOrPoolMemberGuard(
        order: WorkOrderRow,
        cmd: WorkOrderCommand,
        actorGuardsActive: Boolean,
    ) {
        when {
            !actorGuardsActive -> Unit

            order.handlerActor == null && order.poolKey == null ->
                throw KortexException(ErrorCodes.FORBIDDEN, "无处理人且未落池，不可接单")

            order.handlerActor != null && cmd.actor.username != order.handlerActor ->
                throw KortexException(ErrorCodes.FORBIDDEN, "已有处理人（${order.handlerActor}），他人不可接单")

            order.handlerActor == null && !orgPort.isPoolMember(order.poolKey.orEmpty(), cmd.actor.username) ->
                throw KortexException(ErrorCodes.FORBIDDEN, "非池成员（${order.poolKey}）不可认领")

            else -> Unit
        }
    }

    private data class ResolvedTarget(
        val decisionId: Long?,
        val holder: HolderUpdate?,
    )

    /** 目标解析：手工目标优先（DISPATCH/TRANSFER）；DISPATCH 无目标 = 端口自动派单（§4.11.6） */
    private fun resolveTarget(
        order: WorkOrderRow,
        cmd: WorkOrderCommand,
    ): ResolvedTarget {
        if (cmd.targetHandlerActor != null || cmd.targetPoolKey != null) {
            return ResolvedTarget(null, holderOf(cmd.targetHandlerActor, cmd.targetPoolKey))
        }
        if (cmd.action == WoAction.TRANSFER) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "TRANSFER 须指定目标处理人或目标池")
        }
        // 自动派单——端口跑规则管道只返回结果不写任务候选；A4 stub 空结果由调用方走落池路径
        val outcome =
            dispatchPort.resolveForWorkOrder(
                WorkOrderDispatchTrigger(
                    triggerType = DispatchTriggerType.WO_MANUAL_DISPATCH,
                    businessKey = order.businessKey,
                    formKey = order.formKey,
                    woTypeCode = order.woTypeCode,
                    actor = cmd.actor.username,
                ),
            )
        val holder = holderOf(outcome.assigneeKey, outcome.poolKey)
        return ResolvedTarget(outcome.decisionId, holder.takeIf { it.handlerActor != null || it.poolKey != null })
    }

    private fun holderOf(
        handlerActor: String?,
        poolKey: String?,
    ): HolderUpdate =
        HolderUpdate(
            handlerActor = handlerActor,
            handlerName = handlerActor,
            poolKey = poolKey,
            poolName = poolKey?.let { poolRepo.findByKey(it)?.name },
        )

    /** 空派派结果：不改状态（保持待分派）、无迁移行，仅事件 + 审计留 degraded 痕（§4.11.6 结果应用 3） */
    private fun emptyDispatchResult(
        cmd: WorkOrderCommand,
        order: WorkOrderRow,
        decisionId: Long?,
    ): WorkOrderCommandResult {
        val eventId = ulid()
        val detail =
            buildJsonObject {
                put("status", order.status)
                put("degraded", true)
                put("fallbackLevel", "EMPTY_RESULT")
            }
        outbox.publish(
            KEvent(
                eventId = eventId,
                eventType = RuntimeEvents.WO_DISPATCHED,
                occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
                actor = ActorSnapshot(username = cmd.actor.username),
                scope = KEventScope(businessKey = cmd.businessKey, formKey = order.formKey),
                payload = detail,
            ),
        )
        audit.record(AuditEntry(action = "WO_DISPATCH", businessKey = cmd.businessKey, actor = cmd.actor.username, detail = detail))
        return WorkOrderCommandResult(
            businessKey = cmd.businessKey,
            fromStatus = order.status,
            toStatus = order.status,
            eventId = eventId,
            decisionId = decisionId,
        )
    }

    // ------------------------------------------------------------ 幂等与冲突分类

    /** 0 行 → 重载分类：已到达目标态且 event 行在 = 幂等层②（返回现态）/ 仍合法 = 40902 / 已非法 = 40901 */
    internal fun classifyOnReload(
        cmd: WorkOrderCommand,
        transition: WoTransition,
        eventId: String,
    ): WorkOrderRow {
        val reloaded = orderRepo.requireByBusinessKey(cmd.businessKey)
        val eventIdFound = transitionRepo.findByEventId(eventId) != null
        return if (reloaded.status == transition.to.name && eventIdFound) {
            reloaded
        } else {
            throw conflictOf(reloaded.status, cmd.action, transition.to.name)
        }
    }

    /** event_id = sha256(businessKey|action|from|to|actor|idemKey ?: ulid)——§4.11.7 */
    private fun eventIdOf(
        order: WorkOrderRow,
        cmd: WorkOrderCommand,
        transition: WoTransition,
    ): String =
        sha256(
            "${order.businessKey}|${cmd.action.name}|${order.status}|${transition.to.name}|${cmd.actor.username}|${cmd.idemKey ?: ulid()}",
        )

    private fun transitionDetail(
        updated: WorkOrderRow,
        holder: HolderUpdate?,
    ) = buildJsonObject {
        put("status", updated.status)
        put("versionNo", updated.versionNo)
        if (holder?.handlerActor != null) put("handlerActor", holder.handlerActor)
        if (holder?.poolKey != null) put("poolKey", holder.poolKey)
        if (updated.closeReason != null) put("closeReason", updated.closeReason)
    }

    /**
     * SLA 时钟接线（恰一次——重放路径已在幂等层①/③ 提前返回，§4.12.4；终态携 updated.status——
     * conclusion 判定权威在 SLA 域）。R11-e 首响钟：APPROVE arm（审批路径进入待受理面）/ ACCEPT
     * disarm（首响时点 = processing_started_at 随 CAS 落主表）；TRANSFER/RETURN_TO_POOL 不重 arm
     * （§4.11.5 默认不重置已发生首响——防「转派洗时效」）；arm 传 null = SLA 域按绑定策略 TTO 自算
     * （执行器不计算策略，§4.11.5 禁止双算）。
     */
    private fun clockHookOf(
        action: WoAction,
        businessKey: String,
        updatedStatus: String,
    ) {
        when (action) {
            WoAction.APPROVE -> {
                slaClock.onApproved(businessKey)
                slaClock.arm(businessKey, null)
            }

            WoAction.ACCEPT -> {
                slaClock.onProcessingStarted(businessKey)
                slaClock.disarm(businessKey)
            }

            WoAction.TRANSFER, WoAction.RETURN_TO_POOL -> slaClock.onTransferred(businessKey)
            WoAction.CLOSE, WoAction.CANCEL, WoAction.REJECT, WoAction.WITHDRAW -> slaClock.onClosed(businessKey, updatedStatus)
            WoAction.DISPATCH -> Unit
        }
    }

    /** 业务回滚放行同键重试（消费侧形态 B——abandon 经 afterCompletion 绑定；自身失败仅吞，清理 Job 兜底） */
    private fun registerRollbackAbandon(recordId: String) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCompletion(status: Int) {
                        if (status == TransactionSynchronization.STATUS_ROLLED_BACK) {
                            runCatching { idempotency.abandon(recordId) }
                        }
                    }
                },
            )
        }
    }

    private fun digestOf(cmd: WorkOrderCommand): String =
        sha256("${cmd.action}|${cmd.targetHandlerActor}|${cmd.targetPoolKey}|${cmd.closeReason}|${cmd.reason}")

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") {
            (it.toInt() and 0xFF).toString(16).padStart(2, '0')
        }

    private fun ulid(): String =
        java.util.UUID
            .randomUUID()
            .toString()
            .replace("-", "")
}

/** 闸位改道动作集（§4.11.13-三——CLOSE→COMPLETION / CANCEL→TERMINATION / TRANSFER→TRANSFER；REPORT 走申报端点不入命令面） */
internal val GATE_REDIRECT_ACTIONS: Set<WoAction> = setOf(WoAction.CLOSE, WoAction.CANCEL, WoAction.TRANSFER)

/** CAS 0 行重载分类（纯函数——§4.12.3 三臂：已到目标态且 event 行在 = 幂等层② 由调用方返回；本函数只产冲突异常） */
internal fun conflictOf(
    reloadedStatus: String,
    action: WoAction,
    toStatus: String,
): KortexException =
    if (WorkOrderStateMachine.resolve(WoState.valueOf(reloadedStatus), action) != null) {
        KortexException(ErrorCodes.VERSION_CONFLICT, "并发冲突（版本已变，请重试）")
    } else {
        KortexException(ErrorCodes.STATE_CONFLICT, "非法迁移：$reloadedStatus × ${action.name}（目标 $toStatus 不可达）")
    }

/** 幂等回放快照还原（快照缺失 = 平台数据完整性破坏——INTERNAL_ERROR 显式可辨；hoist 直测） */
internal fun replayOf(snapshot: String): WorkOrderCommandResult =
    WorkOrderCommandResult.ofJson(
        runCatching { KJson.default.parseToJsonElement(snapshot) }.getOrElse {
            throw KortexException(ErrorCodes.INTERNAL_ERROR, "幂等回放快照损坏")
        },
    )
