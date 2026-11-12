package dev.yidafu.kortex.design.modeling.form.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_form_def 表单定义主表（行为对齐原仓 FormChangelog 0030-form-030；K2 裁剪：tenant_id 预留不建列）。
 * wo_type_code UQ = 一类型至多被一表单绑定兜底（PG NULLS DISTINCT 放行多 NULL，R10 单值绑定）；
 * 主锁 CAS = version_no（裁决 M3），状态持久化 = status 列 + status+version_no 双条件 CAS。
 */

enum class FormStatus { DRAFT, PUBLISHED, DISABLED }

/** 表单资产来源（D34；A2 创建恒 CUSTOM，BUILTIN 随资产包批次） */
enum class FormSource { BUILTIN, CUSTOM }

object FormDefTable : LongIdTable("kx_form_def"), AuditColumns {
    val formKey = varchar("form_key", 64)
    val name = varchar("name", 128)
    val category = varchar("category", 64).nullable()
    val description = varchar("description", 512).nullable()
    val woTypeCode = varchar("wo_type_code", 6).nullable()
    val status = varchar("status", 16).default(FormStatus.DRAFT.name)
    val currentVersion = integer("current_version").default(0)
    val fieldsFinalized = bool("fields_finalized").default(false)
    val deleted = bool("deleted").default(false)
    val assetSource = varchar("source", 16).default(FormSource.CUSTOM.name)
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_form_key", formKey)
        uniqueIndex(customIndexName = "uk_form_wo_type_code", woTypeCode)
        index(customIndexName = "idx_form_def_category", isUnique = false, category)
        index(customIndexName = "idx_form_def_status", isUnique = false, status)
        index(customIndexName = "idx_form_def_source", isUnique = false, assetSource)
    }
}

data class FormDefRow(
    val id: Long,
    val formKey: String,
    val name: String,
    val category: String?,
    val description: String?,
    val woTypeCode: String?,
    val status: FormStatus,
    val currentVersion: Int,
    val fieldsFinalized: Boolean,
    val deleted: Boolean,
    val source: FormSource,
    val versionNo: Long,
    val createBy: String,
    val createTime: java.time.OffsetDateTime,
    val updateBy: String,
    val updateTime: java.time.OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): FormDefRow =
            FormDefRow(
                id = r[FormDefTable.id].value,
                formKey = r[FormDefTable.formKey],
                name = r[FormDefTable.name],
                category = r[FormDefTable.category],
                description = r[FormDefTable.description],
                woTypeCode = r[FormDefTable.woTypeCode],
                status = FormStatus.valueOf(r[FormDefTable.status]),
                currentVersion = r[FormDefTable.currentVersion],
                fieldsFinalized = r[FormDefTable.fieldsFinalized],
                deleted = r[FormDefTable.deleted],
                source = FormSource.valueOf(r[FormDefTable.assetSource]),
                versionNo = r[FormDefTable.versionNo],
                createBy = r[FormDefTable.createBy],
                createTime = r[FormDefTable.createTime],
                updateBy = r[FormDefTable.updateBy],
                updateTime = r[FormDefTable.updateTime],
            )
    }
}
