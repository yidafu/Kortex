package dev.yidafu.kortex.design.dict.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_dict_type 字典类型（行为对齐原仓 FormChangelog 0030-form-001；表单域 §5.2）：
 * dict_key/structure 创建后不可改；无物理删除（启停制）故无 deleted 列；
 * 层级上限不落本表（配置项 kortex.design.dict.max-depth，缺省 4）。
 */

enum class DictStructure { FLAT, TREE }

enum class DictStatus { ENABLED, DISABLED }

object DictTypeTable : LongIdTable("kx_dict_type"), AuditColumns {
    val dictKey = varchar("dict_key", 64)
    val name = varchar("name", 128)
    val description = varchar("description", 512).nullable()
    val structure = varchar("structure", 8)
    val status = varchar("status", 16).default(DictStatus.ENABLED.name)
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_dict_type_key", dictKey)
        index(customIndexName = "idx_dict_type_status", isUnique = false, status)
    }
}

data class DictTypeRow(
    val id: Long,
    val dictKey: String,
    val name: String,
    val description: String?,
    val structure: DictStructure,
    val status: DictStatus,
    val versionNo: Long,
    val createBy: String,
    val createTime: OffsetDateTime,
    val updateBy: String,
    val updateTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): DictTypeRow =
            DictTypeRow(
                id = r[DictTypeTable.id].value,
                dictKey = r[DictTypeTable.dictKey],
                name = r[DictTypeTable.name],
                description = r[DictTypeTable.description],
                structure = DictStructure.valueOf(r[DictTypeTable.structure]),
                status = DictStatus.valueOf(r[DictTypeTable.status]),
                versionNo = r[DictTypeTable.versionNo],
                createBy = r[DictTypeTable.createBy],
                createTime = r[DictTypeTable.createTime],
                updateBy = r[DictTypeTable.updateBy],
                updateTime = r[DictTypeTable.updateTime],
            )
    }
}
