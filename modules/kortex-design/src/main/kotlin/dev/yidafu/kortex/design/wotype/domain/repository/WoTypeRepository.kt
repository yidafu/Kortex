package dev.yidafu.kortex.design.wotype.domain.repository

import dev.yidafu.kortex.design.wotype.domain.table.WoTypeRow
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeStatus
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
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

    fun findByCodeAndStatus(
        typeCode: String,
        status: WoTypeStatus,
    ): WoTypeRow? =
        WoTypeTable
            .selectAll()
            .where { (WoTypeTable.typeCode eq typeCode) and (WoTypeTable.status eq status.name) }
            .firstOrNull()
            ?.let(WoTypeRow::of)
}
