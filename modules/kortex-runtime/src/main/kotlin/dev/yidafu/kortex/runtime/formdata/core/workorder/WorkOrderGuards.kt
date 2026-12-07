package dev.yidafu.kortex.runtime.formdata.core.workorder

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.runtime.api.OrgMembershipPort
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderPoolRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow

/*
 * 工单命令 guard 族（§4.11.4 guard 列执行面——2026-12-06 行数预算拆分批自 WorkOrderCommandService.kt
 * 移出；服务侧保留同签名委托位，调用与直测口径零变化）。orgPort/poolRepo 经参数注入（无状态纯判定）。
 */

/** guard 规格逐条拒绝（40302/42201 各自语义面——§4.11.4 guard 列） */
internal fun checkGuards(
    order: WorkOrderRow,
    cmd: WorkOrderCommand,
    transition: WoTransition,
    orgPort: OrgMembershipPort,
    poolRepo: WorkOrderPoolRepository,
) {
    // 闸位结论驱动（§4.11.13-三-4）：跳过「提交人资格」guard（审批人 ≠ handler / ≠ 申请人），
    // 资格改验 = GateService.onGateConcluded 行 IN_FLIGHT 复核 + gateInstanceId 唯一置位；
    // 目标/必填类 guard（TARGET_ACTIVE / REASON_REQUIRED / DISPATCH_RESULT_NON_EMPTY）照常执行
    val actorGuardsActive = cmd.gateInstanceId == null
    transition.guards.forEach { guard ->
        when (guard) {
            Guard.APPLICANT -> {
                checkApplicantGuard(order, cmd, actorGuardsActive)
            }

            Guard.APPLICANT_OR_SUPERVISOR -> {
                // 待派/待接单取消：申请人可撤自己的单；主管可撤部门子树内的单（§4.11.4 #11）。
                // gateDriven（闸位结论）不适用本 guard——结论驱动命令只出现在 CLOSE/CANCEL 改道通过臂。
                if (actorGuardsActive &&
                    cmd.actor.username != order.startedBy &&
                    !isSupervisorOf(cmd.actor.username, order, orgPort)
                ) {
                    throw KortexException(ErrorCodes.FORBIDDEN, "仅申请人或主管可执行（${cmd.action}）")
                }
            }

            Guard.HANDLER_OR_SUPERVISOR -> {
                checkHandlerOrSupervisorGuard(order, cmd, actorGuardsActive, orgPort)
            }

            Guard.HANDLER_OR_POOL_MEMBER -> {
                checkHandlerOrPoolMemberGuard(order, cmd, actorGuardsActive, orgPort)
            }

            Guard.TARGET_ACTIVE -> {
                if (cmd.targetHandlerActor != null && !orgPort.isActive(cmd.targetHandlerActor)) {
                    throw KortexException(ErrorCodes.VALIDATION_FAILED, "目标处理人不在职：${cmd.targetHandlerActor}")
                }
                if (cmd.targetPoolKey != null && !poolRepo.isEnabled(cmd.targetPoolKey)) {
                    throw KortexException(ErrorCodes.VALIDATION_FAILED, "目标池不存在或停用：${cmd.targetPoolKey}")
                }
            }

            Guard.REASON_REQUIRED -> {
                if (cmd.reason.isNullOrBlank()) {
                    throw KortexException(ErrorCodes.VALIDATION_FAILED, "${cmd.action} 须携带 reason")
                }
            }

            // 目标非空在 resolveTarget 判（空结果走不改状态的落池路径）
            Guard.DISPATCH_RESULT_NON_EMPTY -> {
                Unit
            }

            // 审批结论只能由审批流驱动（GateConcluder 唯一合法置位 gateInstanceId）：直接调
            // POST /form-data/{businessKey}/actions 的 APPROVE/REJECT 一律拒——否则任意 actor 的
            // 一行请求即可绕过 PRE 审批实例与审批人集合（P0 修复；原实现 A4 fake 恒过）。
            Guard.APPROVER_SET -> {
                if (cmd.gateInstanceId == null) {
                    throw KortexException(ErrorCodes.FORBIDDEN, "审批结论仅可由审批流驱动，禁止直接 ${cmd.action}")
                }
            }
        }
    }
}

/** 主管判定（部门子树包含单归属部门；非主管端口返回空集） */
private fun isSupervisorOf(
    actor: String,
    order: WorkOrderRow,
    orgPort: OrgMembershipPort,
): Boolean = orgPort.deptSubtreeOf(actor).contains(order.deptCode)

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
    orgPort: OrgMembershipPort,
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
    orgPort: OrgMembershipPort,
) {
    when {
        !actorGuardsActive -> {
            Unit
        }

        order.handlerActor == null && order.poolKey == null -> {
            throw KortexException(ErrorCodes.FORBIDDEN, "无处理人且未落池，不可接单")
        }

        order.handlerActor != null && cmd.actor.username != order.handlerActor -> {
            throw KortexException(ErrorCodes.FORBIDDEN, "已有处理人（${order.handlerActor}），他人不可接单")
        }

        order.handlerActor == null && !orgPort.isPoolMember(order.poolKey.orEmpty(), cmd.actor.username) -> {
            throw KortexException(ErrorCodes.FORBIDDEN, "非池成员（${order.poolKey}）不可认领")
        }

        else -> {
            Unit
        }
    }
}
