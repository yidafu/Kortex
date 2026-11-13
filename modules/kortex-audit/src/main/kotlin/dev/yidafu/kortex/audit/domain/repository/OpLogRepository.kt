package dev.yidafu.kortex.audit.domain.repository

import dev.yidafu.kortex.audit.domain.table.OpLogTable
import dev.yidafu.kortex.common.db.stampCreated
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.jdbc.insert
import org.springframework.stereotype.Component

/*
 * kx_op_log 仓（只追加——无任何 update/delete 方法，ArchUnit 命名守卫 §2-1-1 规则②；
 * 仓不发起新事务——@Transactional 在 core 服务层）。记录路径零回查 + 序列发号（P99 手段 §2-1-3）。
 */

/** 主日志单行插入载体（core record 管线掩码/截断/环境装配后落位；审计四件套由 stampCreated 盖戳） */
data class OpLogInsert(
    val tenantId: String,
    val traceId: String?,
    val logType: String,
    val opType: String,
    val opResult: String,
    val errorCode: String?,
    val errorMsg: String?,
    val actorId: String?,
    val actorKey: String,
    val actorName: String,
    val actorOrgId: String?,
    val actorSource: String,
    val sourceSystem: String?,
    val ip: String?,
    val userAgent: String?,
    val businessKey: String?,
    val bizType: String?,
    val formKey: String?,
    val formVersion: Int?,
    val now: OffsetDateTime,
)

@Component
class OpLogRepository {
    /** 单行 INSERT，返回发号 id（duration_ms 写入口径未定恒空——原仓同态） */
    fun insert(values: OpLogInsert): Long {
        val statement =
            OpLogTable.insert { row ->
                row[tenantId] = values.tenantId
                row[traceId] = values.traceId
                row[logType] = values.logType
                row[opType] = values.opType
                row[opResult] = values.opResult
                row[errorCode] = values.errorCode
                row[errorMsg] = values.errorMsg
                row[actorId] = values.actorId
                row[actorKey] = values.actorKey
                row[actorName] = values.actorName
                row[actorOrgId] = values.actorOrgId
                row[actorSource] = values.actorSource
                row[sourceSystem] = values.sourceSystem
                row[ip] = values.ip
                row[userAgent] = values.userAgent
                row[businessKey] = values.businessKey
                row[bizType] = values.bizType
                row[formKey] = values.formKey
                row[formVersion] = values.formVersion
                row.stampCreated(OpLogTable, values.actorKey, values.now)
            }
        return statement[OpLogTable.id].value
    }
}
