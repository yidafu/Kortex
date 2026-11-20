package dev.yidafu.kortex.sla.urge.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_urge_record 催办频控行（§2.3.7——原表名 kx_task_urge_record 换轨单据面：频控键 task_id →
 * business_key，task_id 列不迁移〔单据面催办无任务粒度〕；uk 首列已覆盖按单查询，Kortex2 不另建
 * idx_task_urge_business）。无 version_no（只追加豁免——窗口判定 = 条件 UPDATE 影响行数，
 * 无乐观锁编辑语义，§2.3.1）。自动催办不经频控行（截止值防重为自动通道唯一防重——双通道独立）。
 */

object UrgeRecordTable : LongIdTable("kx_urge_record"), AuditColumns {
    val businessKey = varchar("business_key", 64)
    val recipientActorKey = varchar("recipient_actor_key", 64)

    /** 窗口判定锚（条件 UPDATE 谓词 last_urge_time < now − 窗口） */
    val lastUrgeTime = timestampWithTimeZone("last_urge_time")

    /** 累计催办次数（放行时 +1；urgeCountOf 按单取 max——催办事件载荷计数） */
    val urgeCount = integer("urge_count").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_urge_record_business_recipient", businessKey, recipientActorKey)
    }
}

/** 催办频控行载体（纯数据） */
data class UrgeRecordRow(
    val id: Long,
    val businessKey: String,
    val recipientActorKey: String,
    val lastUrgeTime: OffsetDateTime,
    val urgeCount: Int,
) {
    companion object {
        fun of(r: ResultRow): UrgeRecordRow =
            UrgeRecordRow(
                id = r[UrgeRecordTable.id].value,
                businessKey = r[UrgeRecordTable.businessKey],
                recipientActorKey = r[UrgeRecordTable.recipientActorKey],
                lastUrgeTime = r[UrgeRecordTable.lastUrgeTime],
                urgeCount = r[UrgeRecordTable.urgeCount],
            )
    }
}
