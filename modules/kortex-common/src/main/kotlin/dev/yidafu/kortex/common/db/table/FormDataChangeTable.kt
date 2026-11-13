package dev.yidafu.kortex.common.db.table

import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_form_data_change 平台表（schema 权威源；D21 禁 SchemaUtils 运行期建表，变迁走 Exposed Migrations diff）。
 * C2 收编定案（2026-11-13）：kx_idempotency_record / kx_outbox_event 两对象随幂等（intake.api）与
 * 发件箱（message.api）契约收编迁出——分别由 kortex-intake / kortex-message 域 Table 对象承载
 * （表结构不变，迁移链零影响）。kx_form_data_change 为跨域平台表（runtime 写接管审计壳写面 +
 * 审计域读面双消费，域间零依赖裁定下两侧均只能引 common）——唯一权威对象保留在此；
 * 复合主键 (id, create_time) 分区预留位与 idx_fdc_business_row 随归档批 A7+ 联裁（迁移只增不改）。
 */

/**
 * kx_form_data_change 表单数据变更（审计壳；语义对齐原仓 audit 域同表）：业务动态表列级前后值
 * （表名 + 行标识 + 列名；主记录切换记 __main_row__）。写路径 = GatewayBusinessDataWritePort
 * 内置审计壳（与默认级联同管道同口径），读面随审计域 A3 批。行载体 FormDataChangeRow 落审计域
 * （读面投影——本对象仅列映射权威）。
 */
object FormDataChangeTable : LongIdTable("kx_form_data_change") {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val opLogId = long("op_log_id").default(0)
    val businessKey = varchar("business_key", 64)

    /** 变更表名（业务动态表物理名；Kotlin 属性名 dataTable 避开 Table.tableName 成员遮蔽） */
    val dataTable = varchar("table_name", 128)
    val rowKey = varchar("row_key", 64)
    val parentRowKey = varchar("parent_row_key", 64).nullable()
    val columnName = varchar("column_name", 64)
    val fieldPath = varchar("field_path", 256).nullable()
    val fieldLabel = varchar("field_label", 128).nullable()
    val changeType = varchar("change_type", 24)
    val beforeValue = text("before_value").nullable()
    val afterValue = text("after_value").nullable()
    val masked = bool("masked").default(false)
    val createTime = timestampWithTimeZone("create_time")

    init {
        index(customIndexName = "idx_form_data_change_bk", isUnique = false, businessKey, createTime)
    }
}
