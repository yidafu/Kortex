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
 * kx_form_layout 布局树草稿现态（行为对齐原仓 0030-form-050）：一表单一行，
 * layout_tree jsonb = 画布组件树（布局容器 + 字段引用），发布时与字段行合并进快照。
 */

object FormLayoutTable : LongIdTable("kx_form_layout"), AuditColumns {
    val formKey = varchar("form_key", 64)
    val layoutTree =
        jsonb(
            "layout_tree",
            { KJson.default.encodeToString(JsonElement.serializer(), it) },
            { KJson.default.decodeFromString(JsonElement.serializer(), it) },
        )
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_form_layout_key", formKey)
    }
}

data class FormLayoutRow(
    val id: Long,
    val formKey: String,
    val layoutTree: JsonElement,
    val versionNo: Long,
    val createBy: String,
    val createTime: OffsetDateTime,
    val updateBy: String,
    val updateTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): FormLayoutRow =
            FormLayoutRow(
                id = r[FormLayoutTable.id].value,
                formKey = r[FormLayoutTable.formKey],
                layoutTree = r[FormLayoutTable.layoutTree],
                versionNo = r[FormLayoutTable.versionNo],
                createBy = r[FormLayoutTable.createBy],
                createTime = r[FormLayoutTable.createTime],
                updateBy = r[FormLayoutTable.updateBy],
                updateTime = r[FormLayoutTable.updateTime],
            )
    }
}
