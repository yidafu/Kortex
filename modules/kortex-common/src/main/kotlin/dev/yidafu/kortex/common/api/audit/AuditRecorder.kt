package dev.yidafu.kortex.common.api.audit

import kotlinx.serialization.json.JsonObject
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * 平台审计记录端口（审计域 A2 批契约位，kortex-common 承载——横切记录面与 MigrationRunner 同理，
 * 承审计域设计「AuditRecorder（kortex-common api/audit，含 NoOp）」）。
 *
 * 语义：随调用方事务写入（MANDATORY——调用方回滚审计行一并回滚）；掩码/明细上限/读端点
 * 随审计域 A2 批落码，本切片 Port 内置审计壳（列级 diff → kx_form_data_change）走
 * [dev.yidafu.kortex.common.db.table.FormDataChangeTable] 直写，本端口为通用记录缝。
 */
interface AuditRecorder {
    fun record(entry: AuditEntry)
}

/** 审计记录条目（最小面；明细结构随审计域 A2 批扩展） */
data class AuditEntry(
    /** 审计动作（如 FORM_DATA_CREATE / FORM_DATA_UPDATE / WO_TRANSITION） */
    val action: String,
    /** 单据锚（businessKey；非单据面可空） */
    val businessKey: String? = null,
    /** 操作人 */
    val actor: String,
    /** 动作明细（列级 diff / 命令参数等，自由 JSON 对象） */
    val detail: JsonObject? = null,
    /** 链路追踪（真实 traceId 随观测批落码接入） */
    val traceId: String? = null,
)

/** NoOp 缺省装配（审计域 A2 落码前降级面——审计壳列级 diff 不经此端口，不受 NoOp 影响） */
object NoOpAuditRecorder : AuditRecorder {
    override fun record(entry: AuditEntry) = Unit
}

@Configuration(proxyBeanMethods = false)
class AuditRecorderConfiguration {
    @Bean
    @ConditionalOnMissingBean(AuditRecorder::class)
    fun noOpAuditRecorder(): AuditRecorder = NoOpAuditRecorder
}
