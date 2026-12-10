package dev.yidafu.kortex.audit.core.query

import dev.yidafu.kortex.audit.api.AuditRolePort
import dev.yidafu.kortex.audit.api.model.AuditLogType
import dev.yidafu.kortex.audit.api.model.DataScope
import dev.yidafu.kortex.audit.api.model.FormDataChangeRow
import dev.yidafu.kortex.audit.api.model.OpDetailRow
import dev.yidafu.kortex.audit.api.model.OpResult
import dev.yidafu.kortex.audit.api.model.OperationLog
import dev.yidafu.kortex.audit.api.model.OperationLogDetail
import dev.yidafu.kortex.audit.api.model.OperationLogPage
import dev.yidafu.kortex.audit.core.AuditErrorCodes
import dev.yidafu.kortex.audit.domain.repository.FormDataChangeRepository
import dev.yidafu.kortex.audit.domain.repository.OpDetailRepository
import dev.yidafu.kortex.audit.domain.repository.OpLogQueryFilter
import dev.yidafu.kortex.audit.domain.repository.OpLogRepository
import dev.yidafu.kortex.audit.domain.repository.findById
import dev.yidafu.kortex.audit.domain.repository.listByTrace
import dev.yidafu.kortex.audit.domain.repository.page
import dev.yidafu.kortex.audit.domain.table.FormDataChangeRow as DomainFormDataChangeRow
import dev.yidafu.kortex.audit.domain.table.OpDetailRow as DomainOpDetailRow
import dev.yidafu.kortex.audit.domain.table.OpLogRow as DomainOpLogRow
import dev.yidafu.kortex.common.api.KortexException
import java.time.Instant as JavaInstant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 审计读面（A3 查询端点）：op-logs 清单 / 详情 / trace 串联。
 * 数据视角双档：AuditRolePort.isAuditor() → AUDITOR_FULL 全量；否则 PARTICIPANT（仅本人 actor_key）。
 * 越权与不存在同 40400（防枚举）；分页 page/size 由契约 @Min/@Max 先行拦截，服务层再钳制。
 */
@Service
@Suppress("LongParameterList") // 过滤族 = 契约九承接项平铺（载体 OpLogQueryFilter 在仓层单源）
class AuditQueryService(
    private val opLogRepository: OpLogRepository,
    private val opDetailRepository: OpDetailRepository,
    private val formDataChangeRepository: FormDataChangeRepository,
    private val rolePort: AuditRolePort,
) {
    @Transactional(readOnly = true)
    fun page(
        page: Int,
        size: Int,
        keyword: String?,
        businessKey: String?,
        actorId: String?,
        logType: String?,
        opType: String?,
        traceId: String?,
        createdFrom: Instant?,
        createdTo: Instant?,
        actor: String,
    ): OperationLogPage {
        val scope = scopeOf()
        val safePage = page.coerceAtLeast(1)
        val safeSize = size.coerceIn(1, 200)
        val filter =
            OpLogQueryFilter(
                keyword = keyword,
                businessKey = businessKey,
                actorId = actorId,
                logType = logType,
                opType = opType,
                traceId = traceId,
                createdFrom = createdFrom?.let(::offsetOf),
                createdTo = createdTo?.let(::offsetOf),
                participantActor = actor.takeIf { scope == DataScope.PARTICIPANT },
            )
        val (rows, total) = opLogRepository.page(filter, safePage, safeSize)
        val totalPages = if (total == 0L) 0 else ((total + safeSize - 1) / safeSize).toInt()
        return OperationLogPage(
            items = rows.map { it.toWire() },
            total = total,
            page = safePage,
            propertySize = safeSize,
            totalPages = totalPages,
            dataScope = scope,
        )
    }

    @Transactional(readOnly = true)
    fun detail(
        id: Long,
        actor: String,
    ): OperationLogDetail {
        val scope = scopeOf()
        val row = opLogRepository.findById(id) ?: throw notFound()
        if (scope == DataScope.PARTICIPANT && row.actorKey != actor) throw notFound()
        return OperationLogDetail(
            log = row.toWire(),
            details = opDetailRepository.listByLogId(id).map { it.toWire() },
            dataChanges = formDataChangeRepository.listByLogId(id).map { it.toWire() },
        )
    }

    @Transactional(readOnly = true)
    fun trace(
        traceId: String,
        actor: String,
    ): List<OperationLog> {
        val scope = scopeOf()
        return opLogRepository
            .listByTrace(traceId, participantActor = actor.takeIf { scope == DataScope.PARTICIPANT })
            .map { it.toWire() }
    }

    private fun scopeOf(): DataScope = if (rolePort.isAuditor()) DataScope.AUDITOR_FULL else DataScope.PARTICIPANT

    private fun notFound(): KortexException = KortexException(AuditErrorCodes.LOG_NOT_FOUND, "日志不存在或不在数据视角内")

    private fun offsetOf(instant: Instant): OffsetDateTime =
        OffsetDateTime.ofInstant(
            JavaInstant.ofEpochMilli(instant.toEpochMilliseconds()),
            ZoneOffset.UTC,
        )

    private fun DomainOpLogRow.toWire(): OperationLog =
        OperationLog(
            id = id,
            logType = AuditLogType.forValue(logType),
            opType = opType,
            opResult = OpResult.forValue(opResult),
            actorKey = actorKey,
            actorName = actorName,
            actorSource = OperationLog.ActorSource.forValue(actorSource),
            createdAt = Instant.fromEpochMilliseconds(createTime.toInstant().toEpochMilli()),
            traceId = traceId,
            errorCode = errorCode,
            errorMessage = errorMsg,
            sourceSystem = sourceSystem,
            ip = ip,
            userAgent = userAgent,
            durationMs = durationMs,
            businessKey = businessKey,
            bizType = bizType,
            formKey = formKey,
            formVersion = formVersion,
        )

    private fun DomainOpDetailRow.toWire(): OpDetailRow =
        OpDetailRow(
            fieldPath = fieldPath,
            valueType = valueType,
            changeType = OpDetailRow.ChangeType.forValue(changeType),
            id = id,
            fieldLabel = fieldLabel,
            beforeValue = beforeValue,
            afterValue = afterValue,
            masked = masked,
        )

    private fun DomainFormDataChangeRow.toWire(): FormDataChangeRow =
        FormDataChangeRow(
            tableName = tableName,
            rowKey = rowKey,
            columnName = columnName,
            changeType = FormDataChangeRow.ChangeType.forValue(changeType),
            id = id,
            parentRowKey = parentRowKey,
            fieldPath = fieldPath,
            fieldLabel = fieldLabel,
            beforeValue = beforeValue,
            afterValue = afterValue,
            masked = masked,
        )
}
