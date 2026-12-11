package dev.yidafu.kortex.runtime.formdata.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import java.math.BigDecimal
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_work_order 工单主表（ORDER 表组根——单据维度权威列集）：
 * R4 基本信息列（截止/坐标/主子类型/开始处理/完成时刻）+ R5 溯源双列 + R11 基础字段
 * （handler/pool/description/priority/assigned_at/close_reason）。管控列（status/时刻列）只经
 * 状态命令沉淀，表单数据不可写。六态值域 = WorkOrderStatus（生成枚举复用——spec 同源单一出处）。
 */

object WorkOrderTable : LongIdTable("kx_work_order"), AuditColumns {
    val businessKey = varchar("business_key", 64)
    val formKey = varchar("form_key", 64)
    val formVersion = integer("form_version")
    val dispatchReleaseId = varchar("dispatch_release_id", 64).nullable()
    val flowReleaseId = varchar("flow_release_id", 64).nullable()
    val woTypeCode = varchar("wo_type_code", 6)
    val woTypeSubCode = varchar("wo_type_sub_code", 6).nullable()
    val deptCode = varchar("dept_code", 64)
    val deptName = varchar("dept_name", 128)
    val title = varchar("title", 256).nullable()
    val description = varchar("description", 2048).nullable()
    val priority = varchar("priority", 16).default("NORMAL")
    val startedBy = varchar("started_by", 64)
    val startedByName = varchar("started_by_name", 64).nullable()
    val startedAt = timestampWithTimeZone("started_at")
    val handlerActor = varchar("handler_actor", 64).nullable()
    val handlerName = varchar("handler_name", 64).nullable()
    val poolKey = varchar("pool_key", 64).nullable()
    val poolName = varchar("pool_name", 128).nullable()
    val sourceChannel = varchar("source_channel", 16)
    val sourceSystem = varchar("source_system", 64).nullable()
    val deadlineAt = timestampWithTimeZone("deadline_at").nullable()
    val longitude = decimal("longitude", 10, 7).nullable()
    val latitude = decimal("latitude", 9, 7).nullable()
    val coordSystem = varchar("coord_system", 8).default("GCJ02")
    val processingStartedAt = timestampWithTimeZone("processing_started_at").nullable()
    val completedAt = timestampWithTimeZone("completed_at").nullable()
    val assignedAt = timestampWithTimeZone("assigned_at").nullable()
    val closeReason = varchar("close_reason", 32).nullable()
    val status = varchar("status", 24)
    val docVersion = integer("doc_version").default(1)
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_wo_business_key", businessKey)
        index(customIndexName = "idx_wo_status", isUnique = false, status)
        index(customIndexName = "idx_wo_type_code", isUnique = false, woTypeCode)
        index(customIndexName = "idx_wo_dept_code", isUnique = false, deptCode)
        index(customIndexName = "idx_wo_started_by", isUnique = false, startedBy)
        index(customIndexName = "idx_wo_started_at", isUnique = false, startedAt)
        index(customIndexName = "idx_wo_deadline_at", isUnique = false, deadlineAt)
        index(customIndexName = "idx_wo_status_handler", isUnique = false, status, handlerActor, assignedAt)
        index(customIndexName = "idx_wo_status_pool", isUnique = false, status, poolKey, assignedAt)
        index(customIndexName = "idx_wo_handler_actor", isUnique = false, handlerActor)
    }
}

/** 工单主表行载体（纯数据；唯一持久化接触点 = 伴生 of(ResultRow)） */
data class WorkOrderRow(
    val id: Long,
    val businessKey: String,
    val formKey: String,
    val formVersion: Int,
    val woTypeCode: String,
    val woTypeSubCode: String?,
    val deptCode: String,
    val deptName: String,
    val title: String?,
    val description: String?,
    val priority: String,
    val startedBy: String,
    val startedByName: String?,
    val startedAt: OffsetDateTime,
    val handlerActor: String?,
    val handlerName: String?,
    val poolKey: String?,
    val poolName: String?,
    val sourceChannel: String,
    val sourceSystem: String?,
    val deadlineAt: OffsetDateTime?,
    val longitude: BigDecimal?,
    val latitude: BigDecimal?,
    val coordSystem: String,
    val processingStartedAt: OffsetDateTime?,
    val completedAt: OffsetDateTime?,
    val assignedAt: OffsetDateTime?,
    val closeReason: String?,
    val status: String,
    val docVersion: Int,
    val versionNo: Long,
    override val createBy: String,
    override val createTime: OffsetDateTime,
    override val updateBy: String,
    override val updateTime: OffsetDateTime,
    val dispatchReleaseId: String? = null,
    val flowReleaseId: String? = null,
) : AuditColumnsCarrier {
    companion object {
        fun of(r: ResultRow): WorkOrderRow =
            WorkOrderRow(
                id = r[WorkOrderTable.id].value,
                businessKey = r[WorkOrderTable.businessKey],
                formKey = r[WorkOrderTable.formKey],
                formVersion = r[WorkOrderTable.formVersion],
                woTypeCode = r[WorkOrderTable.woTypeCode],
                woTypeSubCode = r[WorkOrderTable.woTypeSubCode],
                deptCode = r[WorkOrderTable.deptCode],
                deptName = r[WorkOrderTable.deptName],
                title = r[WorkOrderTable.title],
                description = r[WorkOrderTable.description],
                priority = r[WorkOrderTable.priority],
                startedBy = r[WorkOrderTable.startedBy],
                startedByName = r[WorkOrderTable.startedByName],
                startedAt = r[WorkOrderTable.startedAt],
                handlerActor = r[WorkOrderTable.handlerActor],
                handlerName = r[WorkOrderTable.handlerName],
                poolKey = r[WorkOrderTable.poolKey],
                poolName = r[WorkOrderTable.poolName],
                sourceChannel = r[WorkOrderTable.sourceChannel],
                sourceSystem = r[WorkOrderTable.sourceSystem],
                deadlineAt = r[WorkOrderTable.deadlineAt],
                longitude = r[WorkOrderTable.longitude],
                latitude = r[WorkOrderTable.latitude],
                coordSystem = r[WorkOrderTable.coordSystem],
                processingStartedAt = r[WorkOrderTable.processingStartedAt],
                completedAt = r[WorkOrderTable.completedAt],
                assignedAt = r[WorkOrderTable.assignedAt],
                closeReason = r[WorkOrderTable.closeReason],
                status = r[WorkOrderTable.status],
                docVersion = r[WorkOrderTable.docVersion],
                versionNo = r[WorkOrderTable.versionNo],
                createBy = r[WorkOrderTable.createBy],
                createTime = r[WorkOrderTable.createTime],
                updateBy = r[WorkOrderTable.updateBy],
                updateTime = r[WorkOrderTable.updateTime],
                dispatchReleaseId = r[WorkOrderTable.dispatchReleaseId],
                flowReleaseId = r[WorkOrderTable.flowReleaseId],
            )
    }
}

/** 审计四件套行载体混入（of(ResultRow) 伴生收口定式的公共面） */
interface AuditColumnsCarrier {
    val createBy: String
    val createTime: OffsetDateTime
    val updateBy: String
    val updateTime: OffsetDateTime
}
