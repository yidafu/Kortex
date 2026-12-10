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
 * kx_form_version 发布快照（行为对齐原仓 0030-form-060）：发布后不可变——
 * R6 二元锁定载体 = 快照内 bindings + tableVersions（每引用表结构版本集）；
 * dict_keys/deprecated_keys 冗余列 = 发布态引用分析免解析全量快照。
 */

object FormVersionTable : LongIdTable("kx_form_version"), AuditColumns {
    val formKey = varchar("form_key", 64)
    val version = integer("version")
    val snapshot =
        jsonb(
            "snapshot",
            { KJson.default.encodeToString(JsonElement.serializer(), it) },
            { KJson.default.decodeFromString(JsonElement.serializer(), it) },
        )
    private val stringList = ListSerializer(String.serializer())

    val dictKeys =
        jsonb(
            "dict_keys",
            { KJson.default.encodeToString(stringList, it) },
            { KJson.default.decodeFromString(stringList, it) },
        ).nullable()
    val deprecatedKeys =
        jsonb(
            "deprecated_keys",
            { KJson.default.encodeToString(stringList, it) },
            { KJson.default.decodeFromString(stringList, it) },
        ).nullable()
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_form_version", formKey, version)
        index(customIndexName = "idx_form_version_key", isUnique = false, formKey)
    }
}

data class FormVersionRow(
    val id: Long,
    val formKey: String,
    val version: Int,
    val snapshot: JsonElement,
    val dictKeys: List<String>?,
    val deprecatedKeys: List<String>?,
    val createBy: String,
    val createTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): FormVersionRow =
            FormVersionRow(
                id = r[FormVersionTable.id].value,
                formKey = r[FormVersionTable.formKey],
                version = r[FormVersionTable.version],
                snapshot = r[FormVersionTable.snapshot],
                dictKeys = r[FormVersionTable.dictKeys],
                deprecatedKeys = r[FormVersionTable.deprecatedKeys],
                createBy = r[FormVersionTable.createBy],
                createTime = r[FormVersionTable.createTime],
            )
    }
}
