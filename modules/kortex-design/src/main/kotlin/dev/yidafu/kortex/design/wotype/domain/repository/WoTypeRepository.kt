package dev.yidafu.kortex.design.wotype.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeRow
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeSource
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeStatus
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/** 工单类型仓（A2 最小读面；管理面 CRUD 随 C1） */
@Component
class WoTypeRepository {
    fun findByCode(typeCode: String): WoTypeRow? =
        WoTypeTable
            .selectAll()
            .where { WoTypeTable.typeCode eq typeCode }
            .firstOrNull()
            ?.let(WoTypeRow::of)

    /** 前缀占用探针（uk_wo_type_prefix 唯一性应用层预检——42236 面） */
    fun findByPrefix(prefix: String): WoTypeRow? =
        WoTypeTable
            .selectAll()
            .where { WoTypeTable.prefix eq prefix }
            .firstOrNull()
            ?.let(WoTypeRow::of)

    /** 同父同名探针（uk_wo_type_parent_name 唯一性应用层预检——42236 面） */
    fun findByParentAndName(
        parentCode: String,
        name: String,
    ): WoTypeRow? =
        WoTypeTable
            .selectAll()
            .where { (WoTypeTable.parentCode eq parentCode) and (WoTypeTable.name eq name) }
            .firstOrNull()
            ?.let(WoTypeRow::of)

    fun findByCodeAndStatus(
        typeCode: String,
        status: WoTypeStatus,
    ): WoTypeRow? =
        WoTypeTable
            .selectAll()
            .where { (WoTypeTable.typeCode eq typeCode) and (WoTypeTable.status eq status.name) }
            .firstOrNull()
            ?.let(WoTypeRow::of)

    /** 插入载荷（level/parentCode 由码派生——服务层保证） */
    data class WoTypeInsert(
        val typeCode: String,
        val name: String,
        val level: Int,
        val parentCode: String,
        val sortNo: Int,
        val prefix: String?,
        val actor: String,
        val now: OffsetDateTime,
    )

    /** 插入（status/source 缺省启用 + CUSTOM） */
    fun insert(row: WoTypeInsert): Long =
        WoTypeTable
            .insert {
                it[WoTypeTable.typeCode] = row.typeCode
                it[WoTypeTable.name] = row.name
                it[WoTypeTable.level] = row.level
                it[WoTypeTable.parentCode] = row.parentCode
                it[WoTypeTable.sortNo] = row.sortNo
                it[WoTypeTable.prefix] = row.prefix
                it[assetSource] = WoTypeSource.CUSTOM.name
                it.stampCreated(WoTypeTable, row.actor, row.now)
            }.let { checkNotNull(it)[WoTypeTable.id].value }

    /** 编辑载荷（编码与前缀不可改） */
    data class WoTypeEdit(
        val typeCode: String,
        val name: String?,
        val sortNo: Int?,
        val expectedVersion: Long,
        val actor: String,
        val now: OffsetDateTime,
    )

    /** 改名/同级排序（CAS version_no） */
    fun update(edit: WoTypeEdit): Boolean =
        WoTypeTable.update({ (WoTypeTable.typeCode eq edit.typeCode) and (WoTypeTable.versionNo eq edit.expectedVersion) }) {
            edit.name?.let { v -> it[WoTypeTable.name] = v }
            edit.sortNo?.let { v -> it[WoTypeTable.sortNo] = v }
            it[versionNo] = edit.expectedVersion + 1
            it.stampUpdated(WoTypeTable, edit.actor, edit.now)
        } > 0

    /** 启停（CAS version_no；无物理删除） */
    fun updateStatus(
        typeCode: String,
        target: WoTypeStatus,
        expectedVersion: Long,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        WoTypeTable.update({ (WoTypeTable.typeCode eq typeCode) and (WoTypeTable.versionNo eq expectedVersion) }) {
            it[status] = target.name
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(WoTypeTable, actor, now)
        } > 0

    /** 全量行（source 筛选；树形态组装在服务层） */
    fun listAll(source: WoTypeSource?): List<WoTypeRow> =
        WoTypeTable
            .selectAll()
            .where {
                if (source != null) {
                    WoTypeTable.assetSource eq source.name
                } else {
                    Op.TRUE
                }
            }.map(WoTypeRow::of)
}
