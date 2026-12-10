package dev.yidafu.kortex.design.modeling.form.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.KJson
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * kx_form_field 表单字段行（行为对齐原仓 0030-form-040）：
 * uk(form_key, field_key) 含已废弃行——废弃 key 永不复用（42242 已发布不可变的结构承载）；
 * field_key 路径上限 196 = 三段 64×3 + 2 分隔点（子表列 `父键.子键`）。
 * ext_json = 校验规则/默认值/子表配置/条件联动/widgetConfig 自由扩展（JsonElement 载体）。
 */

object FormFieldTable : LongIdTable("kx_form_field"), AuditColumns {
    val formKey = varchar("form_key", 64)
    val fieldKey = varchar("field_key", 196)
    val parentFieldKey = varchar("parent_field_key", 64).nullable()
    val label = varchar("label", 128)
    val dataType = varchar("data_type", 32)
    val widget = varchar("widget", 64)
    val requiredFlag = bool("required_flag").default(false)
    val readonlyFlag = bool("readonly_flag").default(false)
    val hiddenFlag = bool("hidden_flag").default(false)
    val dictKey = varchar("dict_key", 64).nullable()
    val dictLeafOnly = bool("dict_leaf_only").default(true)
    val semanticRole = varchar("semantic_role", 16).nullable()
    val sensitivityLevel = varchar("sensitivity_level", 8).default("NONE")
    val sortNo = integer("sort_no").default(0)
    val groupName = varchar("group_name", 64).nullable()
    val deprecated = bool("deprecated").default(false)
    val extJson =
        jsonb(
            "ext_json",
            { KJson.default.encodeToString(JsonElement.serializer(), it) },
            { KJson.default.decodeFromString(JsonElement.serializer(), it) },
        ).nullable()
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_form_field", formKey, fieldKey)
        index(customIndexName = "idx_form_field_parent", isUnique = false, formKey, parentFieldKey)
        index(customIndexName = "idx_form_field_datatype", isUnique = false, formKey, dataType)
        index(customIndexName = "idx_form_field_dict", isUnique = false, dictKey)
        index(customIndexName = "idx_form_field_sensitivity", isUnique = false, sensitivityLevel)
    }
}

data class FormFieldRow(
    val id: Long,
    val formKey: String,
    val fieldKey: String,
    val parentFieldKey: String?,
    val label: String,
    val dataType: String,
    val widget: String,
    val requiredFlag: Boolean,
    val readonlyFlag: Boolean,
    val hiddenFlag: Boolean,
    val dictKey: String?,
    val dictLeafOnly: Boolean,
    val semanticRole: String?,
    val sensitivityLevel: String,
    val sortNo: Int,
    val groupName: String?,
    val deprecated: Boolean,
    val extJson: JsonElement?,
    val versionNo: Long,
    val createBy: String,
    val createTime: OffsetDateTime,
    val updateBy: String,
    val updateTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): FormFieldRow =
            FormFieldRow(
                id = r[FormFieldTable.id].value,
                formKey = r[FormFieldTable.formKey],
                fieldKey = r[FormFieldTable.fieldKey],
                parentFieldKey = r[FormFieldTable.parentFieldKey],
                label = r[FormFieldTable.label],
                dataType = r[FormFieldTable.dataType],
                widget = r[FormFieldTable.widget],
                requiredFlag = r[FormFieldTable.requiredFlag],
                readonlyFlag = r[FormFieldTable.readonlyFlag],
                hiddenFlag = r[FormFieldTable.hiddenFlag],
                dictKey = r[FormFieldTable.dictKey],
                dictLeafOnly = r[FormFieldTable.dictLeafOnly],
                semanticRole = r[FormFieldTable.semanticRole],
                sensitivityLevel = r[FormFieldTable.sensitivityLevel],
                sortNo = r[FormFieldTable.sortNo],
                groupName = r[FormFieldTable.groupName],
                deprecated = r[FormFieldTable.deprecated],
                extJson = r[FormFieldTable.extJson],
                versionNo = r[FormFieldTable.versionNo],
                createBy = r[FormFieldTable.createBy],
                createTime = r[FormFieldTable.createTime],
                updateBy = r[FormFieldTable.updateBy],
                updateTime = r[FormFieldTable.updateTime],
            )
    }
}
