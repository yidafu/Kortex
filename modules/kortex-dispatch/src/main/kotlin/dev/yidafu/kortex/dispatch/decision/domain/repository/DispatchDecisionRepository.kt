package dev.yidafu.kortex.dispatch.decision.domain.repository

import dev.yidafu.kortex.dispatch.config.domain.table.StringListCarrier
import dev.yidafu.kortex.dispatch.decision.domain.table.CandidatesCarrier
import dev.yidafu.kortex.dispatch.decision.domain.table.DispatchDecisionRow
import dev.yidafu.kortex.dispatch.decision.domain.table.DispatchDecisionTable
import dev.yidafu.kortex.dispatch.decision.domain.table.FilterTraceCarrier
import dev.yidafu.kortex.dispatch.decision.domain.table.HitChainCarrier
import dev.yidafu.kortex.dispatch.decision.domain.table.WriteBackCarrier
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Repository

/*
 * 决策日志仓（只追加 + 查询面；不发起新事务——事务声明在 core 服务层，§2.4.5 方法面表）。
 * 查询谓词 = traceId / instanceId / taskId / businessKey / assigneeKey（final_assignee_keys
 * 逗号连接锚——按人员查询承原仓唯一实现面，§7-14）。
 */

@Repository
class DispatchDecisionRepository {
    fun insert(row: DispatchDecisionRow): Long =
        DispatchDecisionTable
            .insert {
                it[traceId] = row.traceId
                it[processDefKey] = row.processDefKey
                it[processVersion] = row.processVersion
                it[processInstanceId] = row.processInstanceId
                it[nodeKey] = row.nodeKey
                it[taskId] = row.taskId
                it[businessKey] = row.businessKey
                it[parentDecisionId] = row.parentDecisionId
                it[dispatchRole] = row.dispatchRole
                it[triggerType] = row.triggerType
                it[manualReason] = row.manualReason
                it[actorId] = row.actorId
                it[actorName] = row.actorName
                it[inputSnapshotJson] = row.inputSnapshot
                it[matchedRegionKey] = row.matchedRegionKey
                it[matchedRegionLevel] = row.matchedRegionLevel
                it[geoIndexVersion] = row.geoIndexVersion
                it[strategyType] = row.strategyType
                it[applyMode] = row.applyMode
                it[combineMode] = row.combineMode
                it[ruleHitChainJson] = HitChainCarrier.encode(row.ruleHitChain)
                it[primaryRuleKey] = row.primaryRuleKey
                it[primaryRuleVersion] = row.primaryRuleVersion
                it[candidatesJson] = CandidatesCarrier.encode(row.candidates)
                it[filterTraceJson] = FilterTraceCarrier.encode(row.filterTrace)
                it[finalAssigneesJson] = StringListCarrier.encode(row.finalAssignees)
                it[finalAssigneeKeys] = row.finalAssigneeKeys
                it[multiPersonStrategy] = row.multiPersonStrategy
                it[writeBackJson] = WriteBackCarrier.encode(row.writeBack)
                it[fallbackReason] = row.fallbackReason
                it[fallbackLevel] = row.fallbackLevel
                it[durationMs] = row.durationMs
                it[createBy] = row.createBy
                it[createTime] = row.createTime
                it[updateBy] = row.createBy
                it[updateTime] = row.createTime
            }.let { checkNotNull(it)[DispatchDecisionTable.id].value }

    fun findById(id: Long): DispatchDecisionRow? =
        DispatchDecisionTable
            .selectAll()
            .where { DispatchDecisionTable.id eq id }
            .firstOrNull()
            ?.let(DispatchDecisionRow::of)

    /** 分页查询（谓词由 core 组装传入——仓零业务谓词知识） */
    fun page(
        predicate: Op<Boolean>,
        page: Int,
        size: Int,
    ): Pair<List<DispatchDecisionRow>, Long> {
        val total = DispatchDecisionTable.selectAll().where { predicate }.count()
        val items =
            DispatchDecisionTable
                .selectAll()
                .where { predicate }
                .orderBy(DispatchDecisionTable.id to SortOrder.DESC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(DispatchDecisionRow::of)
        return items to total
    }

    /** 兜底原因分布（stats 端点聚合：全量行内存归并——决策量 = 触发量，起步规模免 SQL 聚合） */
    fun fallbackReasonCounts(predicate: Op<Boolean>): Map<String, Int> =
        DispatchDecisionTable
            .selectAll()
            .where { predicate }
            .map { it[DispatchDecisionTable.fallbackReason] ?: "NONE" }
            .groupingBy { it }
            .eachCount()

    fun count(predicate: Op<Boolean>): Long = DispatchDecisionTable.selectAll().where { predicate }.count()

    /** 测试面清库（生产禁用——决策行只追加） */
    internal fun deleteAll() {
        DispatchDecisionTable.deleteWhere { Op.TRUE }
    }

    companion object {
        /** 谓词组装助手（page/stats 消费——core 零 Op 细节知识） */
        fun predicateOf(
            instanceId: String?,
            taskId: String?,
            businessKey: String?,
            traceId: String?,
            assigneeKey: String?,
        ): Op<Boolean> {
            val ops =
                buildList {
                    instanceId?.let { add(DispatchDecisionTable.processInstanceId eq it) }
                    taskId?.let { add(DispatchDecisionTable.taskId eq it) }
                    businessKey?.let { add(DispatchDecisionTable.businessKey eq it) }
                    traceId?.let { add(DispatchDecisionTable.traceId eq it) }
                    assigneeKey?.let { add(DispatchDecisionTable.finalAssigneeKeys like "%$it%") }
                }
            return if (ops.isEmpty()) Op.TRUE else ops.reduce { a, b -> a and b }
        }
    }
}
