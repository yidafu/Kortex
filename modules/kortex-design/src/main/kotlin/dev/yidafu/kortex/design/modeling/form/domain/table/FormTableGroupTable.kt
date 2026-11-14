package dev.yidafu.kortex.design.modeling.form.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_form_table_group 表组草稿（R15 §3.4 载体——流程表单设计核心设计 §13.1 列集；
 * V18__flow_form_release.sql 逐列人工对照一致——Exposed Migrations diff 工具挂账基建批，
 * 手写 SQL 人工审核即权威——规则 7 Table 对象 = schema 唯一权威源，迁移 SQL 为其投影）。
 *
 * 可变草稿面：version_no CAS（表组全量替换保存面，R15-2 批落写通道——本批只读投影）；
 * 一表一次第一层约束 = uk (form_key, table_name)（同 form 重复 42201；跨族发布锁定 42249
 * 落 kx_table_registry.owner_form_key，表结构子域既有面）。
 */

/** 表组角色封闭集（R15-d；与 spec 同源 enum 就近声明——spec 侧裸字符串，此处仅领域内部判别用） */
enum class TableGroupRole { MAIN, SUB, MANAGED, ASSOC }

object FormTableGroupTable : LongIdTable("kx_form_table_group"), AuditColumns {
    val formKey = varchar("form_key", 64)
    val dataTable = varchar("table_name", 64)
    val role = varchar("role", 16)
    val parentTableName = varchar("parent_table_name", 64).nullable()
    val joinColumn = varchar("join_column", 64).nullable()
    val displayName = varchar("display_name", 128).nullable()
    val sortNo = integer("sort_no").default(0)
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_form_table_group", formKey, dataTable)
        index(customIndexName = "idx_form_table_group_form", isUnique = false, formKey)
        index(customIndexName = "idx_form_table_group_table", isUnique = false, dataTable)
    }
}

/** 表组草稿行（纯数据类型，唯一持久化接触点 = 伴生 of——持久化栈替换时连伴生一起换） */
data class FormTableGroupRow(
    val id: Long,
    val formKey: String,
    val tableName: String,
    val role: TableGroupRole,
    val parentTableName: String?,
    val joinColumn: String?,
    val displayName: String?,
    val sortNo: Int,
    val versionNo: Long,
    val createBy: String,
    val createTime: java.time.OffsetDateTime,
    val updateBy: String,
    val updateTime: java.time.OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): FormTableGroupRow =
            FormTableGroupRow(
                id = r[FormTableGroupTable.id].value,
                formKey = r[FormTableGroupTable.formKey],
                tableName = r[FormTableGroupTable.dataTable],
                role = TableGroupRole.valueOf(r[FormTableGroupTable.role]),
                parentTableName = r[FormTableGroupTable.parentTableName],
                joinColumn = r[FormTableGroupTable.joinColumn],
                displayName = r[FormTableGroupTable.displayName],
                sortNo = r[FormTableGroupTable.sortNo],
                versionNo = r[FormTableGroupTable.versionNo],
                createBy = r[FormTableGroupTable.createBy],
                createTime = r[FormTableGroupTable.createTime],
                updateBy = r[FormTableGroupTable.updateBy],
                updateTime = r[FormTableGroupTable.updateTime],
            )
    }
}
