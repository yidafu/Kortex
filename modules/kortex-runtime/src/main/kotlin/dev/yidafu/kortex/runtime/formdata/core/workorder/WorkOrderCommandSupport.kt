package dev.yidafu.kortex.runtime.formdata.core.workorder

import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import java.util.UUID

/*
 * 工单命令锚族（2026-12-07 行数预算拆分批自 WorkOrderCommandService 移出）：
 * event_id 确定性构造（幂等层③）与命令摘要（幂等键同键异参判定）。
 */
internal object WorkOrderCommandSupport {
    /** event_id = sha256(businessKey|action|from|to|actor|idemKey ?: ulid) */
    fun eventIdOf(
        order: WorkOrderRow,
        cmd: WorkOrderCommand,
        transition: WoTransition,
    ): String = eventIdOfRow(cmd, order.status, transition.to.name)

    /** 同一构造式（重放反查用行内 from/to 重算——不依赖当前单据状态） */
    fun eventIdOfRow(
        cmd: WorkOrderCommand,
        fromStatus: String?,
        toStatus: String,
    ): String =
        CryptoBox.sha256Hex(
            "${cmd.businessKey}|${cmd.action.name}|$fromStatus|$toStatus|${cmd.actor.username}|${cmd.idemKey ?: ulid()}",
        )

    fun digestOf(cmd: WorkOrderCommand): String =
        CryptoBox.sha256Hex(
            "${cmd.businessKey}|${cmd.action}|${cmd.targetHandlerActor}|${cmd.targetPoolKey}|" +
                "${cmd.closeReason}|${cmd.reason}|${cmd.gateInstanceId}",
        )

    /** 非迁移动作事件 id（优先级调整等——ULID 形随机键） */
    fun newEventId(): String = ulid()

    private fun ulid(): String =
        UUID
            .randomUUID()
            .toString()
            .replace("-", "")
}
