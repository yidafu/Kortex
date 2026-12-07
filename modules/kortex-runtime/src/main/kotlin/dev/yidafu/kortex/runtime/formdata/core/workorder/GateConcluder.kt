package dev.yidafu.kortex.runtime.formdata.core.workorder

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.formdata.core.event.RuntimeEvents
import dev.yidafu.kortex.runtime.formdata.domain.repository.WoGateRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGate
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGateRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGateStatus
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory

/*
 * 闸位结论路由（2026-12-06 行数预算拆分批自 GateService 拆出——结论驱动面单独成 bean）：
 * 映射总表 §4.11.13-三「网桥唯一消费点 = 结论路由」；返 false = 非闸位实例——调用方回落既有
 * 直连路径零回归。结论编排次序（不变式 3/4）：结论事件 → 闸位行反查 → 驱动命令（40901 = 工单
 * 先到终态 → 行置 ABANDONED 留痕，不报错不重试）→ 行 CAS IN_FLIGHT → 结论态（失配 = 幂等重放
 * 静默收口）→ concluded 事件；行 CAS 与结论命令同事务（flow 命令事务经 FlowInstanceEventBridge
 * 直调）。
 *
 * 非 Spring bean：由 GateService 持有实例（IT 显式 @Import 装配清单零增量）；事务边界在
 * GateService 委托方法的 @Transactional 代理面（REQUIRED 参与 flow 命令外层事务），本类方法
 * 在既有事务内直调——网桥经端口方法进代理，不存在自调用陷阱。
 */
class GateConcluder(
    private val gateRepo: WoGateRepository,
    private val orderRepo: dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository,
    private val commands: WorkOrderCommandService,
    private val outbox: OutboxPublisher,
    private val audit: AuditRecorder,
) {
    private val log = LoggerFactory.getLogger(GateConcluder::class.java)

    @Suppress("UnusedParameter") // businessKey = 端口契约位（身份锚回显；闸位行自带 businessKey 权威）
    fun onApproved(
        approvalInstanceId: String,
        businessKey: String,
        actor: String,
    ) {
        onGateConcluded(approvalInstanceId, WoGateStatus.APPROVED, actor, null)
    }

    @Suppress("UnusedParameter") // 同上——端口契约位
    fun onRejected(
        approvalInstanceId: String,
        businessKey: String,
        actor: String,
        comment: String?,
    ) {
        onGateConcluded(approvalInstanceId, WoGateStatus.REJECTED, actor, comment)
    }

    @Suppress("UnusedParameter") // 同上——端口契约位
    fun onWithdrawn(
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
            WoGateStatus.APPROVED -> {
                when (row.gate) {
                    WoGate.REPORT -> conclude(row, WoGateStatus.APPROVED, actor, comment)
                    else -> driveConcludedCommand(row, outcome, actor, comment)
                }
            }

            WoGateStatus.REJECTED -> {
                when (row.gate) {
                    // PRE 驳回 = 既有 REJECT 迁移（#4 → CANCELLED）；其余闸位驳回 = 打回非迁移（工单保持现态）
                    WoGate.PRE -> driveConcludedCommand(row, outcome, actor, comment)

                    else -> conclude(row, WoGateStatus.REJECTED, actor, comment)
                }
            }

            WoGateStatus.WITHDRAWN -> {
                when {
                    // PRE 撤回：申请人工单侧 WITHDRAW 先行（命令已 CANCELLED）= 事件回传仅闭环行；
                    // 流程侧 RECALL 直发（工单仍 PENDING_APPROVAL）= 驱动既有 WITHDRAW 迁移（#5）
                    row.gate == WoGate.PRE && order.status == WoState.PENDING_APPROVAL.name -> {
                        driveConcludedCommand(row, outcome, actor, comment)
                    }

                    else -> {
                        conclude(row, WoGateStatus.WITHDRAWN, actor, comment)
                    }
                }
            }

            WoGateStatus.IN_FLIGHT, WoGateStatus.ABANDONED -> {
                Unit
            } // 防御位——结论入口只受理三结论态
        }
        return true
    }

    /**
     * 结论驱动命令（§4.11.13-三-4：跳过「提交人资格」guard——审批人 ≠ handler，gateInstanceId 载体
     * 即资格改验〔GateConcluder 是唯一合法调用方〕；记账 actor = decided_by）。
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
                WoGate.PRE -> {
                    WorkOrderCommand(
                        businessKey = row.businessKey,
                        action = preOutcomeAction(outcome),
                        actor = ActorInfo(actor),
                        reason = comment,
                        gateInstanceId = row.id,
                    )
                }

                WoGate.COMPLETION -> {
                    WorkOrderCommand(
                        businessKey = row.businessKey,
                        action = WoAction.CLOSE,
                        actor = ActorInfo(actor),
                        closeReason = payload?.textContentOf("closeReason"),
                        gateInstanceId = row.id,
                    )
                }

                WoGate.TERMINATION, WoGate.RETURN_ORDER -> {
                    WorkOrderCommand(
                        businessKey = row.businessKey,
                        action = WoAction.CANCEL,
                        actor = ActorInfo(actor),
                        reason = payload?.textContentOf("reason") ?: "闸位审批通过终止",
                        gateInstanceId = row.id,
                    )
                }

                WoGate.TRANSFER -> {
                    WorkOrderCommand(
                        businessKey = row.businessKey,
                        action = WoAction.TRANSFER,
                        actor = ActorInfo(actor),
                        reason = payload?.textContentOf("reason") ?: "闸位审批通过转派",
                        targetHandlerActor = payload?.textContentOf("targetHandlerActor"),
                        targetPoolKey = payload?.textContentOf("targetPoolKey"),
                        gateInstanceId = row.id,
                    )
                }

                WoGate.REPORT -> {
                    return
                } // 不达（APPROVED 已在路由面走登记生效臂；防御位保 when 封闭）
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
                        dispatchTriggerType = DispatchTriggerType.WO_CREATED,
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
        publishGateEvent(
            outbox,
            order,
            row.gate,
            newGateEventId(),
            RuntimeEvents.WO_GATE_CONCLUDED,
            row.id,
            row.approvalInstanceId,
            row.defKey,
        ) {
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
        publishGateEvent(
            outbox,
            order,
            row.gate,
            newGateEventId(),
            RuntimeEvents.WO_GATE_ABANDONED,
            row.id,
            row.approvalInstanceId,
            row.defKey,
        ) {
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
}
