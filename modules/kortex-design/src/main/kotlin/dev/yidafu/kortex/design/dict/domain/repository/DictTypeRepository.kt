package dev.yidafu.kortex.design.dict.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.design.dict.domain.table.DictStatus
import dev.yidafu.kortex.design.dict.domain.table.DictStructure
import dev.yidafu.kortex.design.dict.domain.table.DictTypeRow
import dev.yidafu.kortex.design.dict.domain.table.DictTypeTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * 字典类型仓（表单域 §5.2/§5.9.1）：仓不发起新事务；CAS 更新 = version_no 双条件（0 行交 core 抛 40902）。
 */

@Component
class DictTypeRepository {
    fun findByKey(dictKey: String): DictTypeRow? =
        DictTypeTable
            .selectAll()
            .where { DictTypeTable.dictKey eq dictKey }
            .firstOrNull()
            ?.let(DictTypeRow::of)

    /** 类型分页（keyword 命中 dict_key 或 name 两维——原仓同款检索面） */
    fun list(
        page: Int,
        size: Int,
        status: DictStatus?,
        structure: DictStructure?,
        keyword: String?,
    ): Pair<List<DictTypeRow>, Long> {
        val cond =
            combine(
                listOfNotNull(
                    status?.let { DictTypeTable.status eq it.name },
                    structure?.let { DictTypeTable.structure eq it.name },
                    keyword
                        ?.takeIf { k -> k.isNotBlank() }
                        ?.let { k -> (DictTypeTable.dictKey like "%$k%") or (DictTypeTable.name like "%$k%") },
                ),
            )
        val total = DictTypeTable.selectAll().where { cond }.count()
        val rows =
            DictTypeTable
                .selectAll()
                .where { cond }
                .orderBy(DictTypeTable.id to SortOrder.ASC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(DictTypeRow::of)
        return rows to total
    }

    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（表建模批同款口径）
    fun insert(
        dictKey: String,
        name: String,
        description: String?,
        structure: DictStructure,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        DictTypeTable
            .insert {
                it[DictTypeTable.dictKey] = dictKey
                it[DictTypeTable.name] = name
                it[DictTypeTable.description] = description
                it[DictTypeTable.structure] = structure.name
                it[status] = DictStatus.ENABLED.name
                it.stampCreated(DictTypeTable, actor, now)
            }.let { checkNotNull(it)[DictTypeTable.id].value }

    /** 元信息更新（name/description 可空列 = 传值才覆写；CAS version_no） */
    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（表建模批同款口径）
    fun updateMeta(
        dictKey: String,
        name: String?,
        description: String?,
        expectedVersion: Long,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        DictTypeTable.update({
            (DictTypeTable.dictKey eq dictKey) and (DictTypeTable.versionNo eq expectedVersion)
        }) {
            name?.let { v -> it[DictTypeTable.name] = v }
            description?.let { v -> it[DictTypeTable.description] = v }
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(DictTypeTable, actor, now)
        } > 0

    /** 启停（CAS version_no；无物理删除） */
    fun updateStatus(
        dictKey: String,
        target: DictStatus,
        expectedVersion: Long,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        DictTypeTable.update({
            (DictTypeTable.dictKey eq dictKey) and (DictTypeTable.versionNo eq expectedVersion)
        }) {
            it[status] = target.name
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(DictTypeTable, actor, now)
        } > 0
}

private fun combine(ops: List<Op<Boolean>>): Op<Boolean> =
    when (ops.size) {
        0 -> Op.TRUE
        else -> ops.reduce { acc, op -> acc and op }
    }
