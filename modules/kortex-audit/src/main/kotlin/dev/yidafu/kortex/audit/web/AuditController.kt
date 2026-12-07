package dev.yidafu.kortex.audit.web

import dev.yidafu.kortex.audit.api.model.AuditLogType
import dev.yidafu.kortex.audit.api.model.OperationLog
import dev.yidafu.kortex.audit.api.model.OperationLogDetail
import dev.yidafu.kortex.audit.api.model.OperationLogPage
import dev.yidafu.kortex.audit.api.rest.OperationLogsApi
import dev.yidafu.kortex.audit.core.query.AuditQueryService
import kotlinx.datetime.Instant
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 审计三读端点（A3 查询面——openapi/audit.yaml 唯一实现；web 薄装配，查询编排归 core）。
 * X-Actor-Id 为平台身份头：数据视角由 AuditRolePort 判定（AUDITOR_FULL / PARTICIPANT），
 * PARTICIPANT 仅见本人 actor_key 的日志（越权与不存在同 40400 防枚举）。
 */
@RestController
class AuditController(
    private val queryService: AuditQueryService,
) : OperationLogsApi {
    override fun listOperationLogs(
        xActorId: String,
        page: Int,
        size: Int,
        keyword: String?,
        businessKey: String?,
        actorId: String?,
        logType: AuditLogType?,
        opType: String?,
        traceId: String?,
        createdFrom: Instant?,
        createdTo: Instant?,
    ): ResponseEntity<OperationLogPage> =
        ResponseEntity.ok(
            queryService.page(
                page = page,
                size = size,
                keyword = keyword,
                businessKey = businessKey,
                actorId = actorId,
                logType = logType?.value,
                opType = opType,
                traceId = traceId,
                createdFrom = createdFrom,
                createdTo = createdTo,
                actor = xActorId,
            ),
        )

    override fun getOperationLog(
        xActorId: String,
        id: Long,
    ): ResponseEntity<OperationLogDetail> = ResponseEntity.ok(queryService.detail(id, xActorId))

    override fun listTraceLogs(
        xActorId: String,
        traceId: String,
    ): ResponseEntity<List<OperationLog>> = ResponseEntity.ok(queryService.trace(traceId, xActorId))
}
