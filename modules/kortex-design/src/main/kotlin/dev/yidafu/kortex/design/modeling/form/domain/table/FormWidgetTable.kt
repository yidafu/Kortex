package dev.yidafu.kortex.design.modeling.form.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.KJson
import java.time.OffsetDateTime
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * kx_form_widget 组件类型注册表（D20 权威源；行为对齐原仓 0030-form-070）：
 * 三来源 BUILTIN/CUSTOM/PLUGIN；dataType 封闭集不开放注册（写面校验随 C1）；
 * default_for = 默认组件声明（dataType×字典形态全表唯一——DB 硬闸 = 迁移内 20 个
 * uk_form_widget_default_<wire> 部分唯一索引；应用层校验随 C1 写面）。
 */

enum class WidgetSource { BUILTIN, CUSTOM, PLUGIN }

enum class WidgetStatus { ENABLED, DISABLED }

enum class WidgetDictStructure { FLAT, TREE }

object FormWidgetTable : LongIdTable("kx_form_widget"), AuditColumns {
    val widgetKey = varchar("widget_key", 64)
    val name = varchar("name", 128)
    val description = varchar("description", 512).nullable()
    val icon = varchar("icon", 64).nullable()
    val category = varchar("category", 32).nullable()
    val sortNo = integer("sort_no").default(0)
    private val stringList = ListSerializer(String.serializer())
    val dataTypes =
        jsonb(
            "data_types",
            { KJson.default.encodeToString(stringList, it) },
            { KJson.default.decodeFromString(stringList, it) },
        )
    val defaultFor =
        jsonb(
            "default_for",
            { KJson.default.encodeToString(stringList, it) },
            { KJson.default.decodeFromString(stringList, it) },
        ).nullable()
    val dictStructure = varchar("dict_structure", 8).nullable()
    val configSchema =
        jsonb(
            "config_schema",
            { KJson.default.encodeToString(JsonElement.serializer(), it) },
            { KJson.default.decodeFromString(JsonElement.serializer(), it) },
        ).nullable()
    val renderer = varchar("renderer", 64).nullable()
    val assetSource = varchar("source", 16)
    val pluginId = varchar("plugin_id", 64).nullable()
    val status = varchar("status", 16).default(WidgetStatus.ENABLED.name)
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_form_widget_key", widgetKey)
        index(customIndexName = "idx_form_widget_source", isUnique = false, assetSource)
        index(customIndexName = "idx_form_widget_status", isUnique = false, status)
    }
}

data class FormWidgetRow(
    val id: Long,
    val widgetKey: String,
    val name: String,
    val description: String?,
    val icon: String?,
    val category: String?,
    val sortNo: Int,
    val dataTypes: List<String>,
    val defaultFor: List<String>?,
    val dictStructure: String?,
    val configSchema: JsonElement?,
    val renderer: String?,
    val source: WidgetSource,
    val pluginId: String?,
    val status: WidgetStatus,
    val versionNo: Long,
    val createBy: String,
    val createTime: OffsetDateTime,
    val updateBy: String,
    val updateTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): FormWidgetRow =
            FormWidgetRow(
                id = r[FormWidgetTable.id].value,
                widgetKey = r[FormWidgetTable.widgetKey],
                name = r[FormWidgetTable.name],
                description = r[FormWidgetTable.description],
                icon = r[FormWidgetTable.icon],
                category = r[FormWidgetTable.category],
                sortNo = r[FormWidgetTable.sortNo],
                dataTypes = r[FormWidgetTable.dataTypes],
                defaultFor = r[FormWidgetTable.defaultFor],
                dictStructure = r[FormWidgetTable.dictStructure],
                configSchema = r[FormWidgetTable.configSchema],
                renderer = r[FormWidgetTable.renderer],
                source = WidgetSource.valueOf(r[FormWidgetTable.assetSource]),
                pluginId = r[FormWidgetTable.pluginId],
                status = WidgetStatus.valueOf(r[FormWidgetTable.status]),
                versionNo = r[FormWidgetTable.versionNo],
                createBy = r[FormWidgetTable.createBy],
                createTime = r[FormWidgetTable.createTime],
                updateBy = r[FormWidgetTable.updateBy],
                updateTime = r[FormWidgetTable.updateTime],
            )
    }
}
