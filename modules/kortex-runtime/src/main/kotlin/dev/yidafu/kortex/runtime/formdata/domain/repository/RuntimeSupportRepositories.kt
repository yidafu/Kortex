package dev.yidafu.kortex.runtime.formdata.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.runtime.formdata.domain.table.ExtensionRow
import dev.yidafu.kortex.runtime.formdata.domain.table.ExtensionTable
import dev.yidafu.kortex.runtime.formdata.domain.table.FormDataVersionRow
import dev.yidafu.kortex.runtime.formdata.domain.table.FormDataVersionTable
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderDraftRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderDraftTable
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderHandleRecordTable
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderPoolRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderPoolTable
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTransitionRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTransitionTable
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * 运行态支撑仓（迁移日志 + 人员办理台账 append-only / 工单池 / 普适延期 / 表单数据版本快照）。
 * 迁移日志 insert 唯一（禁 update/delete——§4.11.7 只增纪律，仓面不提供改写方法即防线）；
 * 迁移日志写入同事务双写人员办理台账（人员维度主索引，见 [WorkOrderHandleRecordTable]）。
 */

@Component
class WorkOrderTransitionRepository {
    @Suppress("LongParameterList") // 迁移日志行 = §4.11.7 列集平铺（append-only 权威行）
    fun insert(
        businessKey: String,
        seq: Long,
        fromStatus: String?,
        toStatus: String,
        action: String,
        actorKey: String,
        actorName: String?,
        reason: String?,
        eventId: String,
        occurredAt: OffsetDateTime,
        detail: JsonElement?,
        actor: String,
    ): Long {
        val id =
            WorkOrderTransitionTable
                .insert {
                    it[WorkOrderTransitionTable.businessKey] = businessKey
                    it[WorkOrderTransitionTable.seq] = seq
                    it[WorkOrderTransitionTable.fromStatus] = fromStatus
                    it[WorkOrderTransitionTable.toStatus] = toStatus
                    it[WorkOrderTransitionTable.action] = action
                    it[WorkOrderTransitionTable.actorKey] = actorKey
                    it[WorkOrderTransitionTable.actorName] = actorName
                    it[WorkOrderTransitionTable.reason] = reason
                    it[WorkOrderTransitionTable.eventId] = eventId
                    it[WorkOrderTransitionTable.occurredAt] = occurredAt
                    it[WorkOrderTransitionTable.detail] = detail
                    it.stampCreated(WorkOrderTransitionTable, actor, occurredAt)
                }.let { checkNotNull(it)[WorkOrderTransitionTable.id].value }
        // 同事务双写人员办理台账（同一 event_id：状态审计权威 + 人员维度主索引，幂等层③同锚）
        recordHandle(
            businessKey = businessKey,
            actorKey = actorKey,
            actorName = actorName,
            action = action,
            fromStatus = fromStatus,
            toStatus = toStatus,
            eventId = eventId,
            occurredAt = occurredAt,
            actor = actor,
        )
        return id
    }

    /** 非迁移动作（PRIORITY_CHANGE / 空派单）补记人员办理行；event_id 由调用方生成（幂等锚） */
    @Suppress("LongParameterList") // 台账行 = 人员办理列集平铺
    fun recordHandle(
        businessKey: String,
        actorKey: String,
        actorName: String?,
        action: String,
        fromStatus: String?,
        toStatus: String?,
        eventId: String,
        occurredAt: OffsetDateTime,
        actor: String,
    ) {
        WorkOrderHandleRecordTable.insert {
            it[WorkOrderHandleRecordTable.businessKey] = businessKey
            it[WorkOrderHandleRecordTable.actorKey] = actorKey
            it[WorkOrderHandleRecordTable.actorName] = actorName
            it[WorkOrderHandleRecordTable.action] = action
            it[WorkOrderHandleRecordTable.fromStatus] = fromStatus
            it[WorkOrderHandleRecordTable.toStatus] = toStatus
            it[WorkOrderHandleRecordTable.eventId] = eventId
            it[WorkOrderHandleRecordTable.occurredAt] = occurredAt
            it.stampCreated(WorkOrderHandleRecordTable, actor, occurredAt)
        }
    }

    /** 人员历史可见域谓词（scope=HANDLED）：business_key ∈ 该 actor 经手工单集（子查询下推） */
    fun handledBusinessKeyScope(actor: String): Op<Boolean> {
        val handled =
            WorkOrderHandleRecordTable
                .select(WorkOrderHandleRecordTable.businessKey)
                .where { WorkOrderHandleRecordTable.actorKey eq actor }
                .withDistinct()
        return WorkOrderTable.businessKey inSubQuery handled
    }

    fun findByEventId(eventId: String): WorkOrderTransitionRow? =
        WorkOrderTransitionTable.selectAll().where { WorkOrderTransitionTable.eventId eq eventId }.singleOrNull()?.let(
            WorkOrderTransitionRow::of,
        )

    /** 同单同动作同操作人的历史迁移行（幂等记录过期后的同键重放反查——event_id 由行 from/to 重算比对） */
    fun findReplayCandidates(
        businessKey: String,
        action: String,
        actorKey: String,
    ): List<WorkOrderTransitionRow> =
        WorkOrderTransitionTable
            .selectAll()
            .where {
                (WorkOrderTransitionTable.businessKey eq businessKey) and
                    (WorkOrderTransitionTable.action eq action) and
                    (WorkOrderTransitionTable.actorKey eq actorKey)
            }.orderBy(WorkOrderTransitionTable.seq to org.jetbrains.exposed.v1.core.SortOrder.DESC)
            .map(WorkOrderTransitionRow::of)

    /** 时间线（seq 升序分页；§4.11.8 读义务） */
    fun pageByBusinessKey(
        businessKey: String,
        page: Int,
        size: Int,
    ): Pair<List<WorkOrderTransitionRow>, Long> {
        val total =
            WorkOrderTransitionTable.selectAll().where { WorkOrderTransitionTable.businessKey eq businessKey }.count()
        val items =
            WorkOrderTransitionTable
                .selectAll()
                .where { WorkOrderTransitionTable.businessKey eq businessKey }
                .orderBy(WorkOrderTransitionTable.seq to org.jetbrains.exposed.v1.core.SortOrder.ASC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(WorkOrderTransitionRow::of)
        return items to total
    }
}

@Component
class WorkOrderPoolRepository {
    @Suppress("LongParameterList") // 池行 = §4.11.6 列集平铺 + 审计双尾参（表建模批同款口径）
    fun insert(
        poolKey: String,
        name: String,
        scopeType: String,
        scopeKeys: JsonElement?,
        strategy: String,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        WorkOrderPoolTable
            .insert {
                it[WorkOrderPoolTable.poolKey] = poolKey
                it[WorkOrderPoolTable.name] = name
                it[WorkOrderPoolTable.scopeType] = scopeType
                it[WorkOrderPoolTable.scopeKeys] = scopeKeys
                it[WorkOrderPoolTable.strategy] = strategy
                it.stampCreated(WorkOrderPoolTable, actor, now)
            }.let { checkNotNull(it)[WorkOrderPoolTable.id].value }

    fun findByKey(poolKey: String): WorkOrderPoolRow? =
        WorkOrderPoolTable
            .selectAll()
            .where { WorkOrderPoolTable.poolKey eq poolKey }
            .singleOrNull()
            ?.let(WorkOrderPoolRow::of)

    /** 池启用 guard（DISABLED 拒落单） */
    fun isEnabled(poolKey: String): Boolean = findByKey(poolKey)?.status == "ENABLED"
}

@Component
class ExtensionRepository {
    @Suppress("LongParameterList") // 延期申请行 = §4.9.2 列集平铺（审批人解析结果申请时固化）
    fun insert(
        businessKey: String,
        applicant: String,
        origDeadlineAt: OffsetDateTime?,
        requestedDeadlineAt: OffsetDateTime,
        reason: String,
        dispatchRuleKey: String?,
        approverSource: String,
        resolvedApprovers: JsonElement,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        ExtensionTable
            .insert {
                it[ExtensionTable.businessKey] = businessKey
                it[ExtensionTable.applicant] = applicant
                it[ExtensionTable.origDeadlineAt] = origDeadlineAt
                it[ExtensionTable.requestedDeadlineAt] = requestedDeadlineAt
                it[ExtensionTable.reason] = reason
                it[ExtensionTable.status] = "PENDING"
                it[ExtensionTable.dispatchRuleKey] = dispatchRuleKey
                it[ExtensionTable.approverSource] = approverSource
                it[ExtensionTable.resolvedApprovers] = resolvedApprovers
                it.stampCreated(ExtensionTable, actor, now)
            }.let { checkNotNull(it)[ExtensionTable.id].value }

    fun findById(
        businessKey: String,
        extensionId: Long,
    ): ExtensionRow? =
        ExtensionTable
            .selectAll()
            .where { (ExtensionTable.id eq extensionId) and (ExtensionTable.businessKey eq businessKey) }
            .singleOrNull()
            ?.let(ExtensionRow::of)

    fun findPendingByBusinessKey(businessKey: String): ExtensionRow? =
        ExtensionTable
            .selectAll()
            .where { (ExtensionTable.businessKey eq businessKey) and (ExtensionTable.status eq "PENDING") }
            .singleOrNull()
            ?.let(ExtensionRow::of)

    fun listByBusinessKey(businessKey: String): List<ExtensionRow> =
        ExtensionTable.selectAll().where { ExtensionTable.businessKey eq businessKey }.map(ExtensionRow::of)

    /** PENDING 存在性批查（WB1 摘要富化 IN ②——deadlineMark EXTENSION_PENDING 优先级最高臂） */
    fun listPendingBusinessKeys(businessKeys: Collection<String>): Set<String> =
        if (businessKeys.isEmpty()) {
            emptySet()
        } else {
            ExtensionTable
                .selectAll()
                .where { (ExtensionTable.status eq "PENDING") and (ExtensionTable.businessKey inList businessKeys.toList()) }
                .map { it[ExtensionTable.businessKey] }
                .toSet()
        }

    /** 审批操作 CAS（PENDING → 终态；0 行 = 40991 状态冲突——幂等层②） */
    @Suppress("LongParameterList") // CAS 双尾参（actor/now）+ 终态三列——域定式
    fun casResolve(
        extensionId: Long,
        toStatus: String,
        approverActor: String,
        approveComment: String?,
        actor: String,
        now: OffsetDateTime,
    ): ExtensionRow? {
        val updated =
            ExtensionTable.update({ (ExtensionTable.id eq extensionId) and (ExtensionTable.status eq "PENDING") }) {
                it[ExtensionTable.status] = toStatus
                it[ExtensionTable.approverActor] = approverActor
                it[ExtensionTable.approvedAt] = now
                it[ExtensionTable.approveComment] = approveComment
                it.stampUpdated(ExtensionTable, actor, now)
            } > 0
        return if (!updated) {
            null
        } else {
            ExtensionTable
                .selectAll()
                .where { ExtensionTable.id eq extensionId }
                .single()
                .let(ExtensionRow::of)
        }
    }
}

@Component
class FormDataVersionRepository {
    fun insert(
        businessKey: String,
        docVersion: Int,
        payload: JsonElement,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        FormDataVersionTable
            .insert {
                it[FormDataVersionTable.businessKey] = businessKey
                it[FormDataVersionTable.docVersion] = docVersion
                it[FormDataVersionTable.payload] = payload
                it[FormDataVersionTable.createBy] = actor
                it[FormDataVersionTable.createTime] = now
            }.let { checkNotNull(it)[FormDataVersionTable.id].value }

    fun findByBusinessKeyAndVersion(
        businessKey: String,
        docVersion: Int,
    ): FormDataVersionRow? =
        FormDataVersionTable
            .selectAll()
            .where { (FormDataVersionTable.businessKey eq businessKey) and (FormDataVersionTable.docVersion eq docVersion) }
            .singleOrNull()
            ?.let(FormDataVersionRow::of)

    fun latestVersion(businessKey: String): Int? =
        FormDataVersionTable
            .selectAll()
            .where { FormDataVersionTable.businessKey eq businessKey }
            .maxOfOrNull { it[FormDataVersionTable.docVersion] }

    /** 版本链（docVersion 升序——WB2 versions 端点；未知单据 = 空集不 404） */
    fun listByBusinessKey(businessKey: String): List<FormDataVersionRow> =
        FormDataVersionTable
            .selectAll()
            .where { FormDataVersionTable.businessKey eq businessKey }
            .orderBy(FormDataVersionTable.docVersion to org.jetbrains.exposed.v1.core.SortOrder.ASC)
            .map(FormDataVersionRow::of)
}

/** 草稿保存命令（WB3——CAS 载体 + payload 树；versionNo 仅 PUT 携带） */
data class DraftSaveCommand(
    val formKey: String,
    val schemaVersion: Int,
    val title: String?,
    val payload: JsonElement,
)

@Component
class WorkOrderDraftRepository {
    fun insert(
        draftId: String,
        cmd: DraftSaveCommand,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        WorkOrderDraftTable
            .insert {
                it[WorkOrderDraftTable.draftId] = draftId
                it[WorkOrderDraftTable.formKey] = cmd.formKey
                it[WorkOrderDraftTable.schemaVersion] = cmd.schemaVersion
                it[WorkOrderDraftTable.title] = cmd.title
                it[WorkOrderDraftTable.payload] = cmd.payload
                it[WorkOrderDraftTable.versionNo] = 0
                it[WorkOrderDraftTable.deleted] = false
                it.stampCreated(WorkOrderDraftTable, actor, now)
            }.let { checkNotNull(it)[WorkOrderDraftTable.id].value }

    /** PUT CAS（version_no 期望值单写者；0 行 = null 交 core 分类 40902） */
    fun casUpdate(
        draftId: String,
        expectedVersionNo: Long,
        cmd: DraftSaveCommand,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        WorkOrderDraftTable.update({
            (WorkOrderDraftTable.draftId eq draftId) and
                (WorkOrderDraftTable.deleted eq false) and
                (WorkOrderDraftTable.versionNo eq expectedVersionNo)
        }) {
            it[WorkOrderDraftTable.formKey] = cmd.formKey
            it[WorkOrderDraftTable.schemaVersion] = cmd.schemaVersion
            it[WorkOrderDraftTable.title] = cmd.title
            it[WorkOrderDraftTable.payload] = cmd.payload
            it[WorkOrderDraftTable.versionNo] = expectedVersionNo + 1
            it.stampUpdated(WorkOrderDraftTable, actor, now)
        } > 0

    /** 逻辑删（提交成功清理 / 草稿箱手动删除；仅本人——actor 闸在 core） */
    fun softDelete(
        draftId: String,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        WorkOrderDraftTable.update({ (WorkOrderDraftTable.draftId eq draftId) and (WorkOrderDraftTable.deleted eq false) }) {
            it[WorkOrderDraftTable.deleted] = true
            it.stampUpdated(WorkOrderDraftTable, actor, now)
        } > 0

    fun findByDraftId(draftId: String): WorkOrderDraftRow? =
        WorkOrderDraftTable
            .selectAll()
            .where { WorkOrderDraftTable.draftId eq draftId }
            .singleOrNull()
            ?.let(WorkOrderDraftRow::of)

    /** 清单（本人视角 + formKey 反查；update_time DESC 序——P2-08 反查恢复数据面） */
    fun pageByActor(
        actor: String,
        formKey: String?,
        page: Int,
        size: Int,
    ): Pair<List<WorkOrderDraftRow>, Long> {
        val base: org.jetbrains.exposed.v1.core.Op<Boolean> =
            (WorkOrderDraftTable.createBy eq actor) and (WorkOrderDraftTable.deleted eq false)
        val predicate = if (formKey == null) base else base and (WorkOrderDraftTable.formKey eq formKey)
        val total = WorkOrderDraftTable.selectAll().where { predicate }.count()
        val items =
            WorkOrderDraftTable
                .selectAll()
                .where { predicate }
                .orderBy(WorkOrderDraftTable.updateTime to org.jetbrains.exposed.v1.core.SortOrder.DESC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(WorkOrderDraftRow::of)
        return items to total
    }
}
