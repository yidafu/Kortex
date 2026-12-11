package dev.yidafu.kortex.design.modeling.form.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.runtime.api.PublishConfigView
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * kx_form_def 表单定义主表（行为对齐原仓 FormChangelog 0030-form-030；K2 裁剪：tenant_id 预留不建列）。
 * wo_type_code UQ = 一类型至多被一表单绑定兜底（PG NULLS DISTINCT 放行多 NULL，R10 单值绑定）；
 * 主锁 CAS = version_no（裁决 M3），状态持久化 = status 列 + status+version_no 双条件 CAS。
 * publish_config 列（V3 增列，C9 起映射）= 表单组级发布配置声明（接管/SLA/延期键——随发布锁定进
 * 快照消费面）；编辑器写面随元数据管理批，映射先行供桥接适配器与发布校验 Check14 消费。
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
    val publishConfig =
        jsonb(
            "publish_config",
            { KJson.default.encodeToString(PublishConfigView.serializer(), it) },
            { KJson.default.decodeFromString(PublishConfigView.serializer(), it) },
        ).nullable()
    val woDispatchSpec =
        jsonb(
            "wo_dispatch_spec",
            { KJson.default.encodeToString(DispatchDslSpec.serializer(), it) },
            { KJson.default.decodeFromString(DispatchDslSpec.serializer(), it) },
        ).nullable()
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
    val createTime: OffsetDateTime,
    val updateBy: String,
    val updateTime: OffsetDateTime,
    /** 表单组级发布配置声明（列缺省/解析失败降级空配置——键全空 = 默认通道；编辑器写面随元数据管理批） */
    val publishConfig: PublishConfigView = PublishConfigView(),
    val woDispatchSpec: DispatchDslSpec? = null,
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
                publishConfig = r[FormDefTable.publishConfig] ?: PublishConfigView(),
                woDispatchSpec = r[FormDefTable.woDispatchSpec],
                createBy = r[FormDefTable.createBy],
                createTime = r[FormDefTable.createTime],
                updateBy = r[FormDefTable.updateBy],
                updateTime = r[FormDefTable.updateTime],
            )
    }
}
