package dev.yidafu.kortex.sla.escalation.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.sla.escalation.domain.repository.EscalationExecutionRepository
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationExecutionRow
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 执行记录查询服务（§2.5.4 escalation/core/EscalationQueryService——幂等查询 + 报表聚合面；
 * businessKey/escalationKey 至少其一〔原仓口径——40001 通用校验段〕；page ≥1 / size 1..200 钳制）。
 */
@Service
class EscalationQueryService(
    private val repository: EscalationExecutionRepository,
) {
    @Transactional(readOnly = true)
    fun page(
        escalationKey: String?,
        businessKey: String?,
        page: Int,
        size: Int,
    ): Pair<List<EscalationExecutionRow>, Long> {
        if (escalationKey.isNullOrBlank() && businessKey.isNullOrBlank()) {
            throw KortexException(ErrorCodes.BAD_REQUEST, "businessKey / escalationKey 至少其一（执行记录查询锚）")
        }
        return repository.page(
            escalationKey?.takeIf { it.isNotBlank() },
            businessKey?.takeIf { it.isNotBlank() },
            page.coerceAtLeast(1),
            size.coerceIn(1, 200),
        )
    }
}
