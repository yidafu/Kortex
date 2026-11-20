package dev.yidafu.kortex.sla.escalation.web

import dev.yidafu.kortex.sla.api.model.EscalationExecution
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationExecutionRow
import kotlinx.datetime.Instant

/*
 * 执行记录 wire 映射（domain ↔ wire 收口——规则 6）。
 * 落位注记：生成接口 EscalationPoliciesApi 把 #13 执行记录查询与 #9-12 链 CRUD 同面打包，
 * 端点落 EscalationPolicyController（§2.2 escalation/web/EscalationExecutionController 独立文件
 * 位因双 controller 同接口重复映射不可行——时限两端点「子域可裁层就近补位」同款口径）。
 */

internal fun EscalationExecutionRow.toWire(): EscalationExecution =
    EscalationExecution(
        id = id,
        escalationKey = escalationKey,
        objectType = EscalationExecution.ObjectType.forValue(objectType.name),
        objectKey = objectKey,
        tierIndex = tierIndex,
        triggerType = EscalationExecution.TriggerType.forValue(triggerType),
        action = action,
        status = EscalationExecution.Status.forValue(status.name),
        executedAt = Instant.fromEpochMilliseconds(executedAt.toInstant().toEpochMilli()),
        businessKey = businessKey,
        targets = targets,
        detail = detail,
    )
