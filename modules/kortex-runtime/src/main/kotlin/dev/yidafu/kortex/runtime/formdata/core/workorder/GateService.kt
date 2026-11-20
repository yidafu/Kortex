package dev.yidafu.kortex.runtime.formdata.core.workorder

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.GateBindingView
import dev.yidafu.kortex.runtime.api.GateStartApproval
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.WorkOrderApprovalPort
import dev.yidafu.kortex.runtime.formdata.core.RuntimeErrorCodes
import dev.yidafu.kortex.runtime.formdata.core.event.RuntimeEvents
import dev.yidafu.kortex.runtime.formdata.domain.repository.WoGateRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGate
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGateRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGateStatus
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 闸位服务（表单域核心设计 §4.11.13——中后置审批闸，todo 11 P0-1 批）：
 * 闸位 = 工单生命周期上的审批闸口，承载 = 按需独立审批实例 + 事件驱动（C-1 全局裁定）。本服务 =
 * 闸位行状态机 + 结论 → 工单命令映射总表（§4.11.13-三「网桥唯一消费点 = GateService」）+
 * 裁定④跨闸位互斥 + REPORT 申报面 + WITHDRAW 操作面；同类型实现 ApprovalDecisionPort = 结论
 * 事件路由入口（网桥直调，PRE/中后置全对齐消除前置特判双路径）。
 *
 * 三条红线零突破：六态不扩（闸位不是状态）/ 工单不建流程实例（闸位审批 = 流程域 BPMN 模板实例，
 * 引擎只见「又一个审批实例」）/ 不建通用场外审批聚合表（kx_wo_gate_instance = 工单侧域内表）。
 *
 * 引擎键（approvalInstanceId，§4.11.13-九补全一）：PRE 档 = 工单 businessKey（既有形态零回归，
 * kx_flow_task.business_key = 工单 businessKey）；中后置档 = `G::{gateId}` 合成键——引擎 T0 实例
 * 身份 = businessKey 同值 + uk_flow_business_key「同键一实例」语义保持且多闸位并存合法（恒 35
 * 字符零长度分支）；闸位任务的工单回链走 seed_json（GateTaskSeedHook）+ 行 approval_instance_id
 * uk 反查双锚。
 *
 * 结论编排次序（不变式 3/4）：结论事件 → 闸位行反查 → 驱动命令（40901 = 工单先到终态 → 行置
 * ABANDONED 留痕，不报错不重试）→ 行 CAS IN_FLIGHT → 结论态（失配 = 幂等重放静默收口）→
 * concluded 事件；行 CAS 与结论命令同事务（flow 命令事务经 FlowInstanceEventBridge 直调本类）。
 */
@Service
@Suppress("LongParameterList") // 闸位编排聚合面 = §4.11.13 依赖全集（仓二件 + 端口四 + 命令面 @Lazy 断环）
class GateService(
    private val gateRepo: WoGateRepository,
    private val orderRepo: dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository,
    private val snapshotApi: FormSnapshotApi,
    // @Lazy 断环：FlowApprovalAdapter → dispatcher → eventBridge → 本类（ApprovalDecisionPort 实现）
    // → approvalPort 构造环——开闸在命令事务运行期才触达审批端口（ApprovalDecisionBridge 同款先例）
    @Lazy private val approvalPort: WorkOrderApprovalPort,
    private val outbox: OutboxPublisher,
    private val audit: AuditRecorder,
    // @Lazy 断环：结论驱动命令在运行期才触达命令服务（ApprovalDecisionBridge 先例——构造环无损）
    @Lazy private val commands: WorkOrderCommandService,
) : dev.yidafu.kortex.flow.api.ApprovalDecisionPort {
    private val log = LoggerFactory.getLogger(GateService::class.java)

    // ------------------------------------------------------------ 声明面解析（发布快照 approvalGates）

    /** 发布快照闸位声明（钉版快照读——声明解析/审批呈现按 docVersion 快照 §4.5；读失败 = 无声明直通） */
    private fun gatesOf(order: WorkOrderRow): List<GateBindingView> =
        runCatching { snapshotApi.snapshotOf(order.businessKey).publishConfig.approvalGates }.getOrElse { emptyList() }

    /**
     * 命令闸位改道锚（CLOSE → COMPLETION / CANCEL → TERMINATION / TRANSFER → TRANSFER）：
     * 绑定存在 = 改道闸位编排（工单状态不变）；未绑定 = null 直通（存量类型零涟漪）。
     * 裁定④互斥前置：COMPLETION 在途时 CANCEL 命令一律拒（直通或改道皆禁——办结审批期间单据
     * 不可旁路取消）；COMPLETION 在途时其他闸位发起（含 TRANSFER 改道）一律拒（40928），
     * 未绑定 TRANSFER 直通不属「异闸发起」不在互斥面。
     */
    fun commandGateBinding(
        order: WorkOrderRow,
        cmd: WorkOrderCommand,
    ): GateBindingView? {
        val completionInFlight = gateRepo.hasCompletionInFlight(order.businessKey)
        if (cmd.action == WoAction.CANCEL && completionInFlight) {
            throw KortexException(RuntimeErrorCodes.WO_GATE_COMPLETION_IN_FLIGHT, "办结审批在途，禁止取消（裁定④互斥）")
        }
        val gate =
            when (cmd.action) {
                WoAction.CLOSE -> WoGate.COMPLETION
                WoAction.CANCEL -> WoGate.TERMINATION
                WoAction.TRANSFER -> WoGate.TRANSFER
                else -> return null
            }
        val binding = gatesOf(order).firstOrNull { WoGate.of(it.gate) == gate } ?: return null
        if (completionInFlight && gate != WoGate.COMPLETION) {
            throw KortexException(RuntimeErrorCodes.WO_GATE_COMPLETION_IN_FLIGHT, "办结审批在途，禁止发起其他闸位审批（裁定④互斥）")
        }
        return binding
    }

    // ------------------------------------------------------------ 开闸（同事务编排：行 insert + 实例发起 + 事件 + 审计）

    /**
     * PRE 闸位行落位（建单即插行——「前置与中后置结论路径全对齐」；PRE 引擎键 = businessKey，
     * kx_flow_task.business_key 保持工单 businessKey——既有全链零涟漪）。声明缺位 = 静默跳过
     * （调用方 approvalBound 已判定；双保险不抛）。
     */
    fun openPreGate(
        order: WorkOrderRow,
        snapshot: PublishedSnapshot,
        initiator: ActorInfo,
        now: OffsetDateTime,
    ) {
        val defKey = snapshot.publishConfig.approvalKey?.takeIf { it.isNotBlank() } ?: return
        val gateId = newGateId()
        gateRepo.insert(
            id = gateId,
            businessKey = order.businessKey,
            gate = WoGate.PRE.name,
            defKey = defKey,
            approvalInstanceId = order.businessKey,
            submitDocVersion = snapshot.version,
            requestPayload = null,
            actor = initiator.username,
            now = now,
        )
        approvalPort.start(
            GateStartApproval(
                engineKey = order.businessKey,
                gate = WoGate.PRE.name,
                defKey = defKey,
                initiator = initiator.username,
                formKey = snapshot.formKey,
                formVersion = snapshot.version,
                submitDocVersion = snapshot.version,
            ),
        )
        publishGateEvent(order, WoGate.PRE, newGateEventId(), RuntimeEvents.WO_GATE_OPENED, gateId, engineKey(gateId), defKey)
        audit.record(
            AuditEntry(
                action = "WO_GATE_OPEN",
                businessKey = order.businessKey,
                actor = initiator.username,
                detail = gateDetail(WoGate.PRE, WoGateStatus.IN_FLIGHT, gateId, defKey),
            ),
        )
    }

    /**
     * 命令改道开闸（CLOSE/CANCEL/TRANSFER 绑定在场——同事务：闸位行 insert（IN_FLIGHT + submit_doc_version
     * 固化）+ 审批实例发起（defKey = 声明键，initiator = 提交人，原参暂存 request_payload）+
     * wo.gate.opened 事件 + 审计；**原命令不执行**——工单状态不变，结论事件驱动（§4.11.13-三）。
     * 同闸位重复发起 = uk_wo_gate_inflight 23505 → 40929（不变式 1 防重）。
     */
    fun openGateForCommand(
        order: WorkOrderRow,
        cmd: WorkOrderCommand,
        binding: GateBindingView,
    ): WorkOrderCommandResult {
        val gate = WoGate.of(binding.gate) ?: throw KortexException(RuntimeErrorCodes.WO_GATE_INVALID, "闸位词值非法：${binding.gate}")
        val gateId = newGateId()
        val payload = requestPayloadOf(gate, cmd)
        openGateRow(order, gate, gateId, binding.approvalKey, payload, cmd.actor)
        val eventId = newGateEventId()
        publishGateEvent(order, gate, eventId, RuntimeEvents.WO_GATE_OPENED, gateId, engineKey(gateId), binding.approvalKey)
        audit.record(
            AuditEntry(
                action = "WO_GATE_OPEN",
                businessKey = order.businessKey,
                actor = cmd.actor.username,
                detail = gateDetail(gate, WoGateStatus.IN_FLIGHT, gateId, binding.approvalKey),
            ),
        )
        return WorkOrderCommandResult(
            businessKey = order.businessKey,
            fromStatus = order.status,
            toStatus = order.status,
            eventId = eventId,
        )
    }

    /**
     * REPORT 申报面（§4.11.13-九补全三-2——actions 词表零新增约束下的报备发起通道；仅受理 REPORT，
     * CLOSE/CANCEL/TRANSFER 闸位随命令改道零新增 actions）。守卫：单据在途 PROCESSING（终态 40901
     * 复用）+ REPORT 声明在场（缺位 42283）+ 裁定④互斥（COMPLETION 在途 40928）+ 不变式 1 防重
     * （在途报备重申报 40929）。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun openReportGate(
        businessKey: String,
        actor: ActorInfo,
        reason: String?,
        requestPayload: JsonObject?,
    ): WorkOrderCommandResult {
        val order = orderRepo.requireByBusinessKey(businessKey)
        if (WorkOrderStateMachine.isTerminal(WoState.valueOf(order.status))) {
            throw KortexException(ErrorCodes.STATE_CONFLICT, "终态单据不可申报报备")
        }
        if (order.status != WoState.PROCESSING.name) {
            throw KortexException(ErrorCodes.STATE_CONFLICT, "报备申报仅处理中在途单可提交（现态 ${order.status}）")
        }
        if (gateRepo.hasCompletionInFlight(order.businessKey)) {
            throw KortexException(RuntimeErrorCodes.WO_GATE_COMPLETION_IN_FLIGHT, "办结审批在途，禁止发起报备审核（裁定④互斥）")
        }
        val binding =
            gatesOf(order).firstOrNull { WoGate.of(it.gate) == WoGate.REPORT }
                ?: throw KortexException(RuntimeErrorCodes.WO_GATE_INVALID, "报备审核闸位未声明（publishConfig.approvalGates）")
        val gateId = newGateId()
        val payload =
            buildJsonObject {
                putNullable("reason", reason)
                requestPayload?.forEach { (k, v) -> put(k, v) }
            }
        openGateRow(order, WoGate.REPORT, gateId, binding.approvalKey, payload, actor)
        val eventId = newGateEventId()
        publishGateEvent(order, WoGate.REPORT, eventId, RuntimeEvents.WO_GATE_OPENED, gateId, engineKey(gateId), binding.approvalKey)
        audit.record(
            AuditEntry(
                action = "WO_GATE_OPEN",
                businessKey = order.businessKey,
                actor = actor.username,
                detail = gateDetail(WoGate.REPORT, WoGateStatus.IN_FLIGHT, gateId, binding.approvalKey),
            ),
        )
        return WorkOrderCommandResult(
            businessKey = order.businessKey,
            fromStatus = order.status,
            toStatus = order.status,
            eventId = eventId,
        )
    }

    // ------------------------------------------------------------ 操作面（WITHDRAW——extension 面同构）

    /**
     * 闸位撤回（发起人守卫双侧一致：本侧 createBy 比对 + 流程 RECALL 发起人守卫）：行非在途 =
     * 40901（终态操作）；非发起人 = 40302。撤回本身不改行状态——流程 RECALL → INSTANCE_RECALLED
     * 事件回传 → 结论路由 WITHDRAWN 闭环（事件驱动统一面）。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun withdrawGate(
        businessKey: String,
        gateId: String,
        actor: ActorInfo,
    ) {
        val row = requireGate(businessKey, gateId)
        if (row.status != WoGateStatus.IN_FLIGHT) {
            throw KortexException(ErrorCodes.STATE_CONFLICT, "闸位已终局（${row.status.name}），不可撤回")
        }
        if (row.createBy != actor.username) {
            throw KortexException(ErrorCodes.FORBIDDEN, "仅闸位发起人可撤回")
        }
        approvalPort.withdrawGate(row.approvalInstanceId, actor.username)
    }

    // ------------------------------------------------------------ 读面

    @Transactional(readOnly = true)
    fun listGates(businessKey: String): List<WoGateRow> = gateRepo.listByBusinessKey(businessKey)

    @Transactional(readOnly = true)
    fun requireGate(
        businessKey: String,
        gateId: String,
    ): WoGateRow =
        gateRepo.findById(gateId)?.takeIf { it.businessKey == businessKey }
            ?: throw KortexException(RuntimeErrorCodes.WO_GATE_NOT_FOUND, "闸位不存在：$gateId")

    /** seed_json 供给（GateTaskSeedHook 消费——引擎键反查闸位行；查无 = null 诚实可空） */
    @Transactional(readOnly = true)
    fun seedOf(engineKey: String): JsonElement? =
        gateRepo.findByApprovalInstanceId(engineKey)?.let { row ->
            buildJsonObject {
                put("businessKey", row.businessKey)
                put("gate", row.gate.name)
                put("gateId", row.id)
                put("submitDocVersion", row.submitDocVersion)
                put("defKey", row.defKey)
            }
        }

    // ------------------------------------------------------------ 结论路由（ApprovalDecisionPort 实现——网桥唯一消费点）
    // 端口三方法各挂 @Transactional（网桥事件事务内 REQUIRED 连接——直调无外层事务时的独立短事务兜底 +
    // 自调用代理陷阱防御：onGateConcluded 内部事务注解经本层代理面才生效）

    @Transactional(rollbackFor = [Exception::class])
    override fun onApproved(
        approvalInstanceId: String,
        businessKey: String,
        actor: String,
    ) {
        onGateConcluded(approvalInstanceId, WoGateStatus.APPROVED, actor, null)
    }

    @Transactional(rollbackFor = [Exception::class])
    override fun onRejected(
        approvalInstanceId: String,
        businessKey: String,
        actor: String,
        comment: String?,
    ) {
        onGateConcluded(approvalInstanceId, WoGateStatus.REJECTED, actor, comment)
    }

    @Transactional(rollbackFor = [Exception::class])
    override fun onWithdrawn(
        approvalInstanceId: String,
        businessKey: String,
        actor: String,
    ) {
        onGateConcluded(approvalInstanceId, WoGateStatus.WITHDRAWN, actor, null)
    }

    /**
     * 结论路由（映射总表 §4.11.13-三封闭映射；返 false = 非闸位实例——调用方回落既有直连路径零回归）。
     * PRE：APPROVED → APPROVE（#3）/ REJECTED → REJECT（#4）/ WITHDRAWN → WITHDRAW（#5，工单侧
     * 申请人 WITHDRAW 先行的重放态由行 CAS 静默收口）；COMPLETION：APPROVED → CLOSE（#10，携发起时
     * closeReason）/ REJECTED → 打回非迁移；TERMINATION / RETURN_ORDER：APPROVED → CANCEL（#11，携
     * 发起时 reason）/ REJECTED → 打回·保持；TRANSFER：APPROVED → TRANSFER（#9，目标 = 发起时暂存
     * 接手人）/ REJECTED → 保持（转派作废）；REPORT：APPROVED → 报备登记生效（事件 + 审计，状态不变）/
     * REJECTED → 打回。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun onGateConcluded(
        approvalInstanceId: String,
        outcome: WoGateStatus,
        actor: String,
        comment: String?,
    ): Boolean {
        val row = gateRepo.findByApprovalInstanceId(approvalInstanceId) ?: return false
        if (row.status != WoGateStatus.IN_FLIGHT) return true // 幂等重放（不变式 4——结论已落，事件重复到达静默收口）
        val order = orderRepo.requireByBusinessKey(row.businessKey)
        when (outcome) {
            WoGateStatus.APPROVED ->
                when (row.gate) {
                    WoGate.REPORT -> conclude(row, WoGateStatus.APPROVED, actor, comment)

                    else -> driveConcludedCommand(row, outcome, actor, comment)
                }

            WoGateStatus.REJECTED ->
                when (row.gate) {
                    // PRE 驳回 = 既有 REJECT 迁移（#4 → CANCELLED）；其余闸位驳回 = 打回非迁移（工单保持现态）
                    WoGate.PRE -> driveConcludedCommand(row, outcome, actor, comment)

                    else -> conclude(row, WoGateStatus.REJECTED, actor, comment)
                }

            WoGateStatus.WITHDRAWN ->
                when {
                    // PRE 撤回：申请人工单侧 WITHDRAW 先行（命令已 CANCELLED）= 事件回传仅闭环行；
                    // 流程侧 RECALL 直发（工单仍 PENDING_APPROVAL）= 驱动既有 WITHDRAW 迁移（#5）
                    row.gate == WoGate.PRE && order.status == WoState.PENDING_APPROVAL.name ->
                        driveConcludedCommand(row, outcome, actor, comment)

                    else -> conclude(row, WoGateStatus.WITHDRAWN, actor, comment)
                }

            WoGateStatus.IN_FLIGHT, WoGateStatus.ABANDONED -> Unit // 防御位——结论入口只受理三结论态
        }
        return true
    }

    /**
     * 结论驱动命令（§4.11.13-三-4：跳过「提交人资格」guard——审批人 ≠ handler，gateInstanceId 载体
     * 即资格改验〔GateService 是唯一合法调用方〕；记账 actor = decided_by）。
     */
    private fun driveConcludedCommand(
        row: WoGateRow,
        outcome: WoGateStatus,
        actor: String,
        comment: String?,
    ) {
        val payload = row.requestPayload as? JsonObject
        val cmd =
            when (row.gate) {
                WoGate.PRE ->
                    WorkOrderCommand(
                        businessKey = row.businessKey,
                        action = preOutcomeAction(outcome),
                        actor = ActorInfo(actor),
                        reason = comment,
                        gateInstanceId = row.id,
                    )

                WoGate.COMPLETION ->
                    WorkOrderCommand(
                        businessKey = row.businessKey,
                        action = WoAction.CLOSE,
                        actor = ActorInfo(actor),
                        closeReason = payload?.textContentOf("closeReason"),
                        gateInstanceId = row.id,
                    )

                WoGate.TERMINATION, WoGate.RETURN_ORDER ->
                    WorkOrderCommand(
                        businessKey = row.businessKey,
                        action = WoAction.CANCEL,
                        actor = ActorInfo(actor),
                        reason = payload?.textContentOf("reason") ?: "闸位审批通过终止",
                        gateInstanceId = row.id,
                    )

                WoGate.TRANSFER ->
                    WorkOrderCommand(
                        businessKey = row.businessKey,
                        action = WoAction.TRANSFER,
                        actor = ActorInfo(actor),
                        reason = payload?.textContentOf("reason") ?: "闸位审批通过转派",
                        targetHandlerActor = payload?.textContentOf("targetHandlerActor"),
                        targetPoolKey = payload?.textContentOf("targetPoolKey"),
                        gateInstanceId = row.id,
                    )

                WoGate.REPORT -> return // 不达（APPROVED 已在路由面走登记生效臂；防御位保 when 封闭）
            }
        try {
            commands.executeGateDriven(cmd)
        } catch (ex: KortexException) {
            if (ex.errorCode.code == ErrorCodes.STATE_CONFLICT.code) {
                // 不变式 3 终态兜底：结论事件后到、命令按迁移表 guard 拒 → 闸位行置 ABANDONED + 事件留痕，
                // 不报错不重试（工单先到终态 / 办结闸先通过关单两类竞态同通道）
                abandon(row)
                return
            }
            throw ex
        }
        conclude(row, outcome, actor, comment)
        // PRE 通过 → 自动派单补位（approvalBound 建单跳过面；分派异常吸收——PRD 硬约束 3，既有桥同款）
        if (row.gate == WoGate.PRE && outcome == WoGateStatus.APPROVED) {
            runCatching {
                commands.dispatchForWorkOrder(
                    WorkOrderCommand(
                        businessKey = row.businessKey,
                        action = WoAction.DISPATCH,
                        actor = ActorInfo(actor),
                    ),
                )
            }.onFailure {
                log.warn("post-gate-approval dispatch degraded: businessKey={} reason={}", row.businessKey, it.message)
            }
        }
    }

    /** PRE 结论动作映射（outcome → 既有迁移 #3/#4/#5） */
    private fun preOutcomeAction(outcome: WoGateStatus): WoAction =
        when (outcome) {
            WoGateStatus.REJECTED -> WoAction.REJECT
            WoGateStatus.WITHDRAWN -> WoAction.WITHDRAW
            else -> WoAction.APPROVE
        }

    /** 结论落行（行 CAS IN_FLIGHT → 结论态 + concluded 事件 + 审计；失配 = 幂等重放静默收口） */
    private fun conclude(
        row: WoGateRow,
        status: WoGateStatus,
        decidedBy: String,
        comment: String?,
    ) {
        val now = OffsetDateTime.now()
        if (!gateRepo.casConclude(row.id, status, decidedBy, now, comment, decidedBy)) return
        val order = orderRepo.requireByBusinessKey(row.businessKey)
        publishGateEvent(order, row.gate, newGateEventId(), RuntimeEvents.WO_GATE_CONCLUDED, row.id, row.approvalInstanceId, row.defKey) {
            put("status", status.name)
            put("decidedBy", decidedBy)
            putNullable("comment", comment)
        }
        audit.record(
            AuditEntry(
                action = "WO_GATE_CONCLUDE",
                businessKey = row.businessKey,
                actor = decidedBy,
                detail = gateDetail(row.gate, status, row.id, row.defKey),
            ),
        )
    }

    /** ABANDONED 兜底（不变式 3——机器兜底位，decided_by 恒 null） */
    private fun abandon(row: WoGateRow) {
        if (!gateRepo.casConclude(row.id, WoGateStatus.ABANDONED, null, OffsetDateTime.now(), null, "sys:gate")) return
        val order = orderRepo.requireByBusinessKey(row.businessKey)
        publishGateEvent(order, row.gate, newGateEventId(), RuntimeEvents.WO_GATE_ABANDONED, row.id, row.approvalInstanceId, row.defKey) {
            put("status", WoGateStatus.ABANDONED.name)
        }
        audit.record(
            AuditEntry(
                action = "WO_GATE_ABANDON",
                businessKey = row.businessKey,
                actor = "sys:gate",
                detail = gateDetail(row.gate, WoGateStatus.ABANDONED, row.id, row.defKey),
            ),
        )
    }

    // ------------------------------------------------------------ 载体面（私有）

    /** 闸位行 insert + 审批实例发起（openGateForCommand / openReportGate 共用编排段；23505 → 40929） */
    @Suppress("LongParameterList") // 编排段 = 闸位行列集平铺 + 发起载体（收参数对象只加解包噪音——runtime 仓同款口径）
    private fun openGateRow(
        order: WorkOrderRow,
        gate: WoGate,
        gateId: String,
        defKey: String,
        payload: JsonObject,
        initiator: ActorInfo,
    ) {
        try {
            gateRepo.insert(
                id = gateId,
                businessKey = order.businessKey,
                gate = gate.name,
                defKey = defKey,
                approvalInstanceId = engineKey(gateId),
                submitDocVersion = order.docVersion,
                requestPayload = payload,
                actor = initiator.username,
                now = OffsetDateTime.now(),
            )
        } catch (ex: Exception) {
            if (gateRepo.isInflightConflict(ex)) {
                throw KortexException(RuntimeErrorCodes.WO_GATE_DUPLICATE, "同闸位审批已在途（不变式 1 防重）")
            }
            throw ex
        }
        approvalPort.start(
            GateStartApproval(
                engineKey = engineKey(gateId),
                gate = gate.name,
                defKey = defKey,
                initiator = initiator.username,
                formKey = order.formKey,
                formVersion = order.formVersion,
                submitDocVersion = order.docVersion,
                requestPayload = payload,
            ),
        )
    }

    /** 发起命令原参暂存（通过后驱动命令实参源——§4.11.13 闸位行载体 request_payload 列） */
    private fun requestPayloadOf(
        gate: WoGate,
        cmd: WorkOrderCommand,
    ): JsonObject =
        when (gate) {
            WoGate.COMPLETION ->
                buildJsonObject {
                    putNullable("closeReason", cmd.closeReason)
                }

            WoGate.TERMINATION ->
                buildJsonObject {
                    putNullable("reason", cmd.reason)
                }

            WoGate.TRANSFER ->
                buildJsonObject {
                    putNullable("targetHandlerActor", cmd.targetHandlerActor)
                    putNullable("targetPoolKey", cmd.targetPoolKey)
                    putNullable("reason", cmd.reason)
                }

            else -> JsonObject(emptyMap())
        }

    @Suppress("LongParameterList") // 事件载体八参 = KEvent + 闸位锚四键 + 扩展 payload lambda（wire 直映面）
    private fun publishGateEvent(
        order: WorkOrderRow,
        gate: WoGate,
        eventId: String,
        eventType: String,
        gateId: String,
        approvalInstanceId: String,
        defKey: String,
        extra: JsonObjectBuilder.() -> Unit = {},
    ) {
        outbox.publish(
            KEvent(
                eventId = eventId,
                eventType = eventType,
                occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
                actor = null,
                scope = KEventScope(businessKey = order.businessKey, formKey = order.formKey),
                payload =
                    buildJsonObject {
                        put("gate", gate.name)
                        put("gateId", gateId)
                        put("approvalInstanceId", approvalInstanceId)
                        put("defKey", defKey)
                        extra()
                    },
            ),
        )
    }

    private fun gateDetail(
        gate: WoGate,
        status: WoGateStatus,
        gateId: String,
        defKey: String,
    ): JsonObject =
        buildJsonObject {
            put("gate", gate.name)
            put("status", status.name)
            put("gateId", gateId)
            put("defKey", defKey)
        }

    companion object {
        /** JsonPrimitive 文本提取（payload 值读——非字符串/缺键 = null 不造值） */
        private fun JsonObject.textContentOf(key: String): String? =
            (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content

        /** 可空键写（kotlinx 1.12 builder 无 putOrNull——私有单点） */
        private fun JsonObjectBuilder.putNullable(
            key: String,
            value: String?,
        ) {
            if (value != null) put(key, value)
        }

        /**
         * 中后置闸位引擎键（§4.11.13-九补全一）：`G::{gateId}`——引擎 businessKey / 实例 id / 事件
         * scope.businessKey 三同值；恒 35 字符，短于 kx_flow_execution / kx_flow_task.business_key
         * varchar(64) 零长度分支；与 PRE 档（引擎键 = businessKey 原文）恒互异。
         */
        fun engineKey(gateId: String): String = "G::$gateId"

        /** 闸位行 id（UUID-hex 32——随机全库唯一；开闸前生成） */
        fun newGateId(): String = UUID.randomUUID().toString().replace("-", "")

        /** 闸位事件 id（UUID-hex——闸位面事件与 gateId 天然锚定，非迁移行不参与工单幂等层③） */
        fun newGateEventId(): String = UUID.randomUUID().toString().replace("-", "")
    }
}
