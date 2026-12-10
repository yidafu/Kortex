package dev.yidafu.kortex.design.dict.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.KJson
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * kx_dict_item 字典项（行为对齐原仓 FormChangelog 0030-form-010）：
 * (dict_key, item_code) 联 UQ 不可改即存储码；parent_code 哨兵空串非 NULL
 * （根与 FLAT 恒空串，规避 PG NULLS DISTINCT 语义分支）；树形挂在项层。
 */

object DictItemTable : LongIdTable("kx_dict_item"), AuditColumns {
    val dictKey = varchar("dict_key", 64)
    val itemCode = varchar("item_code", 64)
    val label = varchar("label", 128)
    val parentCode = varchar("parent_code", 64).default("")
    val sortNo = integer("sort_no").default(0)
    val status = varchar("status", 16).default(DictStatus.ENABLED.name)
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
        uniqueIndex(customIndexName = "uk_dict_item", dictKey, itemCode)
        index(customIndexName = "idx_dict_item_parent", isUnique = false, dictKey, parentCode)
    }
}

data class DictItemRow(
    val id: Long,
    val dictKey: String,
    val itemCode: String,
    val label: String,
    val parentCode: String,
    val sortNo: Int,
    val status: DictStatus,
    val extJson: JsonElement?,
    val versionNo: Long,
    val createBy: String,
    val createTime: OffsetDateTime,
    val updateBy: String,
    val updateTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): DictItemRow =
            DictItemRow(
                id = r[DictItemTable.id].value,
                dictKey = r[DictItemTable.dictKey],
                itemCode = r[DictItemTable.itemCode],
                label = r[DictItemTable.label],
                parentCode = r[DictItemTable.parentCode],
                sortNo = r[DictItemTable.sortNo],
                status = DictStatus.valueOf(r[DictItemTable.status]),
                extJson = r[DictItemTable.extJson],
                versionNo = r[DictItemTable.versionNo],
                createBy = r[DictItemTable.createBy],
                createTime = r[DictItemTable.createTime],
                updateBy = r[DictItemTable.updateBy],
                updateTime = r[DictItemTable.updateTime],
            )
    }
}
