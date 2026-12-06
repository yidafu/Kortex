package dev.yidafu.kortex.runtime.formdata.core.workorder

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson

/*
 * 工单命令纯函数尾（2026-12-06 行数预算拆分批自 WorkOrderCommandService.kt 移出——同包移动，
 * 既有 internal import〔RuntimeCoverageIT/RuntimeWritePipelineBranchesTest 直测 conflictOf/replayOf〕零涟漪）。
 */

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
