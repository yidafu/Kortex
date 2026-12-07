package dev.yidafu.kortex.runtime.formdata.core.workorder

import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.dispatch.api.GeoPoint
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
import dev.yidafu.kortex.runtime.formdata.core.WriteIdempotencySupport
import dev.yidafu.kortex.runtime.formdata.core.event.RuntimeEvents
import dev.yidafu.kortex.runtime.formdata.domain.repository.HolderUpdate
import dev.yidafu.kortex.runtime.formdata.domain.repository.TerminalUpdate
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderPoolRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderTransitionRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import java.time.OffsetDateTime
import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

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
    // 自动派单触发上下文（创建面 WO_CREATED / 审批后补派 WO_CREATED / 手工派单缺省 WO_MANUAL_DISPATCH）：
    // 规则入参 = 表单主表投影 + 主表列；坐标 = 归一后 GCJ02（分派地理维入口）。§4.11.6/§4.12.1。
    val dispatchTriggerType: DispatchTriggerType = DispatchTriggerType.WO_MANUAL_DISPATCH,
    val dispatchRuleInputs: JsonObject = JsonObject(emptyMap()),
    val dispatchCoordinate: GeoPoint? = null,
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
    idempotency: IdempotencyPort,
    private val outbox: OutboxPublisher,
    private val audit: AuditRecorder,
    private val dispatchPort: WorkOrderDispatchPort,
    private val slaClock: SlaDocumentClockPort,
    private val orgPort: OrgMembershipPort,
    private val approvalPort: WorkOrderApprovalPort,
    // @Lazy 断环：结论路由（GateService.onGateConcluded）运行期才触达本服务（ApprovalDecisionBridge 先例）
    @org.springframework.context.annotation.Lazy private val gateService: GateService,
) {
    // 幂等胶水单源（WriteIdempotencySupport 收敛批——回放形态注入：hoisted replayOf 同语义）
    private val idemSupport =
        WriteIdempotencySupport(idempotency) { snapshot ->
            replayOf(snapshot)
        }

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

    /** 命令前置段产物（幂等判定/闸位改道/重放已在 prepare 内收口；replay/gateResult 非空即终局） */
    private data class Prepared(
        val order: WorkOrderRow?,
        val transition: WoTransition?,
        val eventId: String,
        val idemRecordId: String?,
        val replay: WorkOrderCommandResult? = null,
        val gateResult: WorkOrderCommandResult? = null,
    )

    /** 幂等 → 载单 → 迁移/guard → 闸位改道 → 同键重放（三出口在此收口，主流程保持单一路径） */
    private fun prepare(cmd: WorkOrderCommand): Prepared {
        val idem =
            idemSupport.begin(cmd.idemKey, cmd.actor.username, IdempotencyScope.DOCUMENT_UPDATE, WorkOrderCommandSupport.digestOf(cmd))
        idem.replay?.let { return Prepared(order = null, transition = null, eventId = "", idemRecordId = null, replay = it) }
        val order =
            when (cmd.action) {
                WoAction.CLOSE, WoAction.CANCEL, WoAction.TRANSFER -> orderRepo.requireForGateUpdate(cmd.businessKey)
                else -> orderRepo.requireByBusinessKey(cmd.businessKey)
            }
        // 幂等记录已过期（24h 清理）的同键重放：先按历史迁移行重算 event_id 反查——此时单据状态已
        // 推进到目标态，直接 resolve 会 40901；命中即回放且不重复写迁移（P1）。未命中才走迁移校验。
        if (idem.recordId != null) {
            val replayRow =
                transitionRepo
                    .findReplayCandidates(order.businessKey, cmd.action.name, cmd.actor.username)
                    .firstOrNull { WorkOrderCommandSupport.eventIdOfRow(cmd, it.fromStatus, it.toStatus) == it.eventId }
            if (replayRow != null) {
                val current = orderRepo.requireByBusinessKey(cmd.businessKey)
                val replay =
                    WorkOrderCommandResult(
                        businessKey = cmd.businessKey,
                        fromStatus = replayRow.fromStatus ?: order.status,
                        toStatus = current.status,
                        eventId = replayRow.eventId,
                        assigneeKey = current.handlerActor,
                        poolKey = current.poolKey,
                    )
                idemSupport.complete(idem.recordId, WorkOrderCommandResult.json(replay).toString())
                return Prepared(order, null, replayRow.eventId, idem.recordId, replay = replay)
            }
        }
        val transition =
            WorkOrderStateMachine.resolve(WoState.valueOf(order.status), cmd.action)
                ?: throw KortexException(ErrorCodes.STATE_CONFLICT, "非法迁移：${order.status} × ${cmd.action}（迁移表外一律拒绝；终态不可变）")
        checkGuards(order, cmd, transition)
        gateRedirectOf(order, cmd)?.let { gateResult ->
            idemSupport.complete(idem.recordId, WorkOrderCommandResult.json(gateResult).toString())
            return Prepared(order, transition, "", idem.recordId, gateResult = gateResult)
        }
        return Prepared(order, transition, WorkOrderCommandSupport.eventIdOf(order, cmd, transition), idem.recordId)
    }

    private fun doExecute(cmd: WorkOrderCommand): WorkOrderCommandResult {
        val prepared = prepare(cmd)
        prepared.replay?.let { return it }
        prepared.gateResult?.let { return it }
        val order = checkNotNull(prepared.order)
        val transition = checkNotNull(prepared.transition)
        val eventId = prepared.eventId
        val idemRecordId = prepared.idemRecordId
        // DISPATCH/TRANSFER 目标解析（手工目标优先；DISPATCH 无目标 = 自动派单经端口）
        var decisionId: Long? = null
        var holder: HolderUpdate? = null
        if (transition.writesHolder) {
            val resolved = resolveTarget(order, cmd)
            decisionId = resolved.decisionId
            holder = resolved.holder
            if (holder == null) {
                // §4.11.6 结果应用 3：空结果落兜底池保持待分派（不阻塞——PRD 硬约束），记 degraded；
                // 幂等行照常 complete（原实现提前 return 跳过 complete → 同键重试永久 40903）
                val empty = emptyDispatchResult(cmd, order, decisionId)
                idemSupport.complete(idemRecordId, WorkOrderCommandResult.json(empty).toString())
                return empty
            }
        }
        if (cmd.action == WoAction.ACCEPT && order.handlerActor == null) {
            holder = HolderUpdate(cmd.actor.username, cmd.actor.displayName, order.poolKey, order.poolName)
        }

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
            ) ?: run {
                // 并发竞态 CAS 0：重载分类（已到目标态 + event 行在 = 幂等回放）。回放不得再写迁移/
                // 事件/审计（赢家已写；重复 insert 会撞 uk_wo_transition_event/seq）。
                val reloaded = classifyOnReload(cmd, transition, eventId)
                val replay =
                    WorkOrderCommandResult(
                        businessKey = cmd.businessKey,
                        fromStatus = order.status,
                        toStatus = reloaded.status,
                        eventId = eventId,
                        decisionId = decisionId,
                        assigneeKey = reloaded.handlerActor,
                        poolKey = reloaded.poolKey,
                    )
                idemSupport.complete(idemRecordId, WorkOrderCommandResult.json(replay).toString())
                return replay
            }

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
            detail = transitionDetailOf(updated, holder),
            actor = cmd.actor.username,
        )
        clockHookOf(cmd.action, cmd.businessKey, updated.status)
        // R11-f 审批桥（切片 D）：审批绑定单据的 WITHDRAW 同事务撤审批实例（RECALL——发起人守卫
        // 在流程命令侧；实例缺席 = 幂等 no-op 缺席通道，未绑定审批单据 withdraw 空转）。
        // 闸位化泛化（§4.11.13-四）：PRE 行引擎键 = businessKey 同值——withdrawGate(businessKey) 零回归
        if (cmd.action == WoAction.WITHDRAW && order.status == WoState.PENDING_APPROVAL.name) {
            approvalPort.withdrawGate(cmd.businessKey, cmd.actor.username)
        }
        publishTransitionSideEffects(outbox, audit, cmd, updated, holder, eventId)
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
        idemSupport.complete(idemRecordId, WorkOrderCommandResult.json(result).toString())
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
        // 优先级调整资格：申请人 / 处理人 / 主管（与改单同口径，避免任意 actor 扰动在途时效）
        if (actor.username != order.startedBy &&
            actor.username != order.handlerActor &&
            !orgPort.deptSubtreeOf(actor.username).contains(order.deptCode)
        ) {
            throw KortexException(ErrorCodes.FORBIDDEN, "仅申请人、处理人或主管可调整优先级")
        }
        val now = OffsetDateTime.now()
        orderRepo.updatePriority(businessKey, priority, actor.username, now)
        val eventId = WorkOrderCommandSupport.newEventId()
        // 非迁移动作同样落人员办理台账（人 + 动作 + 工单——与 outbox/审计同锚）
        transitionRepo.recordHandle(
            businessKey = businessKey,
            actorKey = actor.username,
            actorName = actor.displayName,
            action = "PRIORITY_CHANGE",
            fromStatus = order.status,
            toStatus = order.status,
            eventId = eventId,
            occurredAt = now,
            actor = actor.username,
        )
        outbox.publish(
            KEvent(
                eventId = eventId,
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

    /** 委托位（实现 = WorkOrderGuards.checkGuards 纯判定族，orgPort/poolRepo 参数注入——2026-12-06 拆分批移出） */
    internal fun checkGuards(
        order: WorkOrderRow,
        cmd: WorkOrderCommand,
        transition: WoTransition,
    ) {
        checkGuards(order, cmd, transition, orgPort, poolRepo)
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
                    triggerType = cmd.dispatchTriggerType,
                    businessKey = order.businessKey,
                    formKey = order.formKey,
                    woTypeCode = order.woTypeCode,
                    coordinate = cmd.dispatchCoordinate,
                    ruleInputs = cmd.dispatchRuleInputs,
                    actor = cmd.actor.username,
                    dispatchReleaseId = order.dispatchReleaseId,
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
        val eventId = WorkOrderCommandSupport.newEventId()
        val now = OffsetDateTime.now()
        val detail =
            buildJsonObject {
                put("status", order.status)
                put("degraded", true)
                put("fallbackLevel", "EMPTY_RESULT")
            }
        // 空派单不改状态（无迁移行）但仍是人员动作——台账补记保证「人+动作+工单」完整
        transitionRepo.recordHandle(
            businessKey = cmd.businessKey,
            actorKey = cmd.actor.username,
            actorName = cmd.actor.displayName,
            action = cmd.action.name,
            fromStatus = order.status,
            toStatus = order.status,
            eventId = eventId,
            occurredAt = now,
            actor = cmd.actor.username,
        )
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

            WoAction.TRANSFER, WoAction.RETURN_TO_POOL -> {
                slaClock.onTransferred(businessKey)
            }

            WoAction.CLOSE, WoAction.CANCEL, WoAction.REJECT, WoAction.WITHDRAW -> {
                slaClock.onClosed(businessKey, updatedStatus)
            }

            WoAction.DISPATCH -> {
                Unit
            }
        }
    }
}
