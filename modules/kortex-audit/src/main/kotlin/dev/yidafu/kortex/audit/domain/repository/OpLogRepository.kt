package dev.yidafu.kortex.audit.domain.repository

import dev.yidafu.kortex.audit.domain.table.OpLogRow
import dev.yidafu.kortex.audit.domain.table.OpLogTable
import dev.yidafu.kortex.common.db.stampCreated
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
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

/** 操作日志查询过滤（A1 三读端点 §2-8——九承接项；participantActor 非空 = 参与视角收敛 actor_key） */
data class OpLogQueryFilter(
    val keyword: String? = null,
    val businessKey: String? = null,
    val actorId: String? = null,
    val logType: String? = null,
    val opType: String? = null,
    val traceId: String? = null,
    val createdFrom: OffsetDateTime? = null,
    val createdTo: OffsetDateTime? = null,
    val participantActor: String? = null,
)

/** 查询面（读侧只追加表；排序 DESC(create_time, id) 与契约一致） */
fun OpLogRepository.page(
    filter: OpLogQueryFilter,
    page: Int,
    size: Int,
): Pair<List<OpLogRow>, Long> {
    val predicate = predicateOf(filter)
    val total = OpLogTable.selectAll().where { predicate }.count()
    val rows =
        OpLogTable
            .selectAll()
            .where { predicate }
            .orderBy(OpLogTable.createTime to SortOrder.DESC, OpLogTable.id to SortOrder.DESC)
            .limit(size)
            .offset(((page - 1).coerceAtLeast(0) * size).toLong())
            .map(OpLogRow::of)
    return rows to total
}

fun OpLogRepository.findById(id: Long): OpLogRow? =
    OpLogTable
        .selectAll()
        .where { OpLogTable.id eq id }
        .singleOrNull()
        ?.let(OpLogRow::of)

fun OpLogRepository.listByTrace(
    traceId: String,
    participantActor: String?,
): List<OpLogRow> {
    val predicate =
        (OpLogTable.traceId eq traceId) and
            (participantActor?.let { OpLogTable.actorKey eq it } ?: Op.TRUE)
    return OpLogTable
        .selectAll()
        .where { predicate }
        .orderBy(OpLogTable.createTime to SortOrder.ASC, OpLogTable.id to SortOrder.ASC)
        .map(OpLogRow::of)
}

private fun predicateOf(filter: OpLogQueryFilter): Op<Boolean> {
    var predicate: Op<Boolean> = Op.TRUE
    filter.keyword
        ?.takeIf { it.isNotBlank() }
        ?.let { kw -> predicate = predicate and ((OpLogTable.businessKey like "%$kw%") or (OpLogTable.traceId like "%$kw%")) }
    filter.businessKey?.let { predicate = predicate and (OpLogTable.businessKey eq it) }
    filter.actorId?.let { predicate = predicate and (OpLogTable.actorKey eq it) }
    filter.logType?.let { predicate = predicate and (OpLogTable.logType eq it) }
    filter.opType?.let { predicate = predicate and (OpLogTable.opType eq it) }
    filter.traceId?.let { predicate = predicate and (OpLogTable.traceId eq it) }
    filter.createdFrom?.let { predicate = predicate and (OpLogTable.createTime greaterEq it) }
    filter.createdTo?.let { predicate = predicate and (OpLogTable.createTime lessEq it) }
    filter.participantActor?.let { predicate = predicate and (OpLogTable.actorKey eq it) }
    return predicate
}
