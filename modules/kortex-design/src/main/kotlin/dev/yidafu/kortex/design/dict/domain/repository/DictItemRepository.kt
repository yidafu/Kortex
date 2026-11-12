package dev.yidafu.kortex.design.dict.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.design.dict.domain.table.DictItemRow
import dev.yidafu.kortex.design.dict.domain.table.DictItemTable
import dev.yidafu.kortex.design.dict.domain.table.DictStatus
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * 字典项仓（表单域 §5.2/§5.9.1）：树形约束校验在服务层全内存判定（项数量级小），
 * 仓只承载行读写；CAS 更新 = version_no 双条件（0 行交 core 抛 40902）。
 */

@Component
class DictItemRepository {
    fun findItem(
        dictKey: String,
        itemCode: String,
    ): DictItemRow? =
        DictItemTable
            .selectAll()
            .where { (DictItemTable.dictKey eq dictKey) and (DictItemTable.itemCode eq itemCode) }
            .firstOrNull()
            ?.let(DictItemRow::of)

    /** 全量项清单（树判定的数据源；按同级排序号与编码升序——契约清单语义） */
    fun listItems(
        dictKey: String,
        includeDisabled: Boolean,
    ): List<DictItemRow> =
        DictItemTable
            .selectAll()
            .where {
                if (includeDisabled) {
                    DictItemTable.dictKey eq dictKey
                } else {
                    (DictItemTable.dictKey eq dictKey) and (DictItemTable.status eq DictStatus.ENABLED.name)
                }
            }.orderBy(DictItemTable.sortNo to org.jetbrains.exposed.v1.core.SortOrder.ASC)
            .orderBy(DictItemTable.itemCode to org.jetbrains.exposed.v1.core.SortOrder.ASC)
            .map(DictItemRow::of)

    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（表建模批同款口径）
    fun insert(
        dictKey: String,
        itemCode: String,
        label: String,
        parentCode: String,
        sortNo: Int,
        extJson: JsonElement?,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        DictItemTable
            .insert {
                it[DictItemTable.dictKey] = dictKey
                it[DictItemTable.itemCode] = itemCode
                it[DictItemTable.label] = label
                it[DictItemTable.parentCode] = parentCode
                it[DictItemTable.sortNo] = sortNo
                it[DictItemTable.extJson] = extJson
                it[status] = DictStatus.ENABLED.name
                it.stampCreated(DictItemTable, actor, now)
            }.let { checkNotNull(it)[DictItemTable.id].value }

    /** 项编辑/启停/排序（label/sortNo/status/extJson 传值才覆写；item_code/parent 不可改——移动走 moveItem） */
    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（表建模批同款口径）
    fun update(
        id: Long,
        label: String?,
        sortNo: Int?,
        status: DictStatus?,
        extJson: JsonElement?,
        expectedVersion: Long,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        DictItemTable.update({ (DictItemTable.id eq id) and (DictItemTable.versionNo eq expectedVersion) }) {
            label?.let { v -> it[DictItemTable.label] = v }
            sortNo?.let { v -> it[DictItemTable.sortNo] = v }
            status?.let { v -> it[DictItemTable.status] = v.name }
            extJson?.let { v -> it[DictItemTable.extJson] = v }
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(DictItemTable, actor, now)
        } > 0

    /** 子树移动 = 重挂 parent_code（编码不可变，仅归属变化；CAS version_no） */
    fun move(
        id: Long,
        newParentCode: String,
        expectedVersion: Long,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        DictItemTable.update({ (DictItemTable.id eq id) and (DictItemTable.versionNo eq expectedVersion) }) {
            it[parentCode] = newParentCode
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(DictItemTable, actor, now)
        } > 0
}
