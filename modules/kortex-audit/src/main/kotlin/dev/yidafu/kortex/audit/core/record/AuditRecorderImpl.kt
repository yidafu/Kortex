package dev.yidafu.kortex.audit.core.record

import dev.yidafu.kortex.audit.domain.repository.FormDataChangeInsert
import dev.yidafu.kortex.audit.domain.repository.FormDataChangeRepository
import dev.yidafu.kortex.audit.domain.repository.OpDetailInsert
import dev.yidafu.kortex.audit.domain.repository.OpDetailRepository
import dev.yidafu.kortex.audit.domain.repository.OpLogInsert
import dev.yidafu.kortex.audit.domain.repository.OpLogRepository
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes

/**
 * AuditRecorder 实现（审计域核心设计 §2-11-① 写入管线；原仓 AuditRecorderImpl 行为基线——
 * Kortex2 差异 = 删流程五列/engine_event_id 赋值（列裁 §2-2-1）+ 明细/变更批量插入 batch 50）。
 *
 * 一次调用写三类数据（主日志 + 明细 + 表单数据变更），**恒 [Propagation.MANDATORY] 加入调用方
 * 事务**（F-M09 铁律）：业务回滚 ⇒ 三表零残留（无孤儿日志）；record 内异常 ⇒ 业务写同回滚
 * （双向原子）。管线 = 掩码（§2-13-①）→ 值截断（§2-13-②）→ 明细上限（M-10：接受并截断 +
 * 计数）→ 批量落库；记录路径零回查（actor 快照由调用方传入）+ 固定表序 kx_op_log → kx_op_detail
 * → kx_form_data_change（父行先插，并发 record 表序全局一致无 AB-BA 死锁面）。
 *
 * 双面契约：实现 common 最小面 [AuditRecorder]（通用记录缝——log_type 按 action 前缀推导、
 * payload JSON 落单条明细行）；富面 [record]（§2-1-3 收敛形态三表写）待主会话集线批上提
 * common 后为跨域统一入口（本域过渡期唯一声明处 = [AuditRecordModels]）。
 */
@Component
class AuditRecorderImpl(
    private val masking: AuditMaskingPipeline,
    private val opLogRepository: OpLogRepository,
    private val opDetailRepository: OpDetailRepository,
    private val formDataChangeRepository: FormDataChangeRepository,
) : AuditRecorder {
    private val log = LoggerFactory.getLogger(AuditRecorderImpl::class.java)

    /** 通用记录缝（common 最小面 → 富面收口；MANDATORY 同事务语义同 [record]） */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = [Exception::class])
    override fun record(entry: AuditEntry) {
        record(
            AuditRecordEntry(
                logType = logTypeOf(entry.action),
                opType = entry.action,
                actor = ActorSnapshot(username = entry.actor),
                scope = AuditScope(businessKey = entry.businessKey),
                traceId = entry.traceId,
                details =
                    entry.detail
                        ?.let { detail ->
                            listOf(
                                OpDetail(
                                    fieldPath = PAYLOAD_FIELD_PATH,
                                    changeType = CHANGE_ADD,
                                    valueType = VALUE_TYPE_JSON,
                                    afterValue = detail.toString(),
                                ),
                            )
                        }.orEmpty(),
            ),
        )
    }

    /** 富面三表写（§2-11-① 管线执行体；回执携 truncated 计数——观测点位语义先钉 §2-1-3） */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = [Exception::class])
    fun record(entry: AuditRecordEntry): AuditRecordResult {
        val now = OffsetDateTime.now(ZoneOffset.UTC) // D42：timestamptz / OffsetDateTime 载体
        val requestInfo = currentRequestInfo() // 异步路径无请求上下文 → 三元组留空（原仓同形）
        val actorKey = entry.actor.username.ifBlank { SYSTEM_ACTOR_KEY }
        val actorSource = if (actorKey.startsWith(SYS_ACTOR_PREFIX) || actorKey == SYSTEM_ACTOR_KEY) SOURCE_SYSTEM else SOURCE_USER

        val logId =
            opLogRepository.insert(
                OpLogInsert(
                    tenantId = entry.actor.tenantId,
                    traceId = entry.traceId,
                    logType = entry.logType.name,
                    opType = entry.opType,
                    opResult = entry.result.name,
                    errorCode = null,
                    errorMsg = entry.errorMessage?.take(ERROR_MSG_LIMIT), // 唯一无脱敏映射通道：调用方自净 + 500 截断
                    actorId = entry.actor.personId,
                    actorKey = actorKey,
                    actorName = entry.actor.name ?: actorKey,
                    actorOrgId = null,
                    actorSource = actorSource,
                    sourceSystem = requestInfo.sourceSystem,
                    ip = requestInfo.ip,
                    userAgent = requestInfo.userAgent,
                    businessKey = entry.scope.businessKey,
                    bizType = null, // 快照位（写入路径未赋值，原仓同态）
                    formKey = entry.scope.formKey,
                    formVersion = entry.scope.formVersion,
                    now = now,
                ),
            )

        val details = entry.details.map { it.toInsert(entry.actor.tenantId, logId, now) }
        val truncated = (entry.dataChanges.size - DETAIL_LIMIT).coerceAtLeast(0)
        if (truncated > 0) {
            log.warn("表单数据变更明细超限截断：{} 行 → {} 行（M-10 接受并截断 + 计数）", entry.dataChanges.size, DETAIL_LIMIT)
        }
        val changes =
            entry.dataChanges
                .take(DETAIL_LIMIT)
                .map { it.toInsert(entry.actor.tenantId, entry.scope.businessKey.orEmpty(), logId, now) }

        opDetailRepository.insertBatch(details)
        formDataChangeRepository.insertBatch(changes)
        return AuditRecordResult(
            opLogId = logId,
            detailsWritten = details.size,
            changesWritten = changes.size,
            changesTruncated = truncated,
        )
    }

    /** 明细行装配：掩码（§2-13-①）→ 截断（§2-13-②）→ masked = before ∨ after（判定序 6） */
    private fun OpDetail.toInsert(
        tenantId: String,
        logId: Long,
        now: OffsetDateTime,
    ): OpDetailInsert {
        val before = masking.apply(beforeValue, maskRuleKey)
        val after = masking.apply(afterValue, maskRuleKey)
        return OpDetailInsert(
            tenantId = tenantId,
            opLogId = logId,
            fieldPath = fieldPath,
            fieldLabel = fieldLabel,
            valueType = valueType,
            changeType = changeType,
            beforeValue = truncate(before.value),
            afterValue = truncate(after.value),
            masked = before.masked || after.masked,
            createTime = now,
        )
    }

    /** 变更行装配：business_key 取 scope 兜底空串（主表行 = businessKey 锚，原仓同形）；主记录切换记法由调用方按值域携带 */
    private fun FormDataChange.toInsert(
        tenantId: String,
        businessKey: String,
        logId: Long,
        now: OffsetDateTime,
    ): FormDataChangeInsert {
        val before = masking.apply(beforeValue, maskRuleKey)
        val after = masking.apply(afterValue, maskRuleKey)
        return FormDataChangeInsert(
            tenantId = tenantId,
            opLogId = logId,
            businessKey = businessKey,
            tableName = tableName,
            rowKey = rowKey,
            parentRowKey = parentRowKey,
            columnName = columnName,
            fieldPath = fieldPath,
            fieldLabel = fieldLabel,
            changeType = changeType,
            beforeValue = truncate(before.value),
            afterValue = truncate(after.value),
            masked = before.masked || after.masked,
            createTime = now,
        )
    }

    /** 请求环境（ip/来源系统/UA）：X-Forwarded-For ?? remoteAddr；异步路径无上下文 → 三元组留空 */
    private fun currentRequestInfo(): RequestInfo {
        val attrs = RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes ?: return RequestInfo.EMPTY
        val request = attrs.request
        return RequestInfo(
            ip = request.getHeader("X-Forwarded-For") ?: request.remoteAddr,
            sourceSystem = request.getHeader("X-Source-System"),
            userAgent = request.getHeader("User-Agent"),
        )
    }

    private data class RequestInfo(
        val ip: String?,
        val sourceSystem: String?,
        val userAgent: String?,
    ) {
        companion object {
            val EMPTY = RequestInfo(null, null, null)
        }
    }

    companion object {
        /** 单次提交 dataChanges 上界（裁决 M-10：接受并截断 + 计数，details 不设限——原仓同口径） */
        const val DETAIL_LIMIT = 2000

        /** 值截断长度（>4000 截断 + 标记） */
        const val VALUE_LIMIT = 4000

        /** 截断尾标记（原仓同形） */
        private const val TRUNCATED_SUFFIX = "…[truncated]"

        /** error_msg 唯一无映射通道截断（§2-3） */
        const val ERROR_MSG_LIMIT = 500

        /** 空操作人兜底（原仓 SYSTEM_ACTOR_KEY 同值） */
        const val SYSTEM_ACTOR_KEY = "SYSTEM"

        /** 机器主体前缀（R5 sys:*——actor_source = SYSTEM 判定） */
        const val SYS_ACTOR_PREFIX = "sys:"

        const val SOURCE_SYSTEM = "SYSTEM"

        const val SOURCE_USER = "USER"

        /** 通用记录缝 payload 落 kx_op_detail 的字段路径锚（意见类锚 comment/reason 之外，时间线不消费） */
        const val PAYLOAD_FIELD_PATH = "payload"

        const val CHANGE_ADD = "ADD"

        const val VALUE_TYPE_JSON = "JSON"

        /** 值截断（null 直通；> [VALUE_LIMIT] take + 尾标记） */
        internal fun truncate(value: String?): String? {
            val text = value ?: return null
            return if (text.length > VALUE_LIMIT) text.take(VALUE_LIMIT) + TRUNCATED_SUFFIX else text
        }

        /** 通用记录缝 log_type 推导（action 前缀族：WO_* → DOCUMENT_OP 等；缺省 DOCUMENT_OP） */
        internal fun logTypeOf(action: String): AuditLogType =
            when {
                action.startsWith("FORM_DATA") -> AuditLogType.FORM_DATA
                action.startsWith("WO_") -> AuditLogType.DOCUMENT_OP
                action.startsWith("CONFIG") -> AuditLogType.CONFIG
                action.startsWith("EXPORT") || action.startsWith("ARCHIVE") || action.startsWith("AUDIT") -> AuditLogType.AUDIT_ACCESS
                else -> AuditLogType.DOCUMENT_OP
            }
    }
}
