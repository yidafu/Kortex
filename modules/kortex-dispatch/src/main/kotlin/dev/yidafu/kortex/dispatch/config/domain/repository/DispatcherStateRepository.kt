package dev.yidafu.kortex.dispatch.config.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.dispatch.config.domain.table.DispatcherStateRow
import dev.yidafu.kortex.dispatch.config.domain.table.DispatcherStateTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * 分派器启停仓（§2.3.5）：单行 upsert 无更新竞争（无 version_no）；无行 = 启用缺省语义。
 * 停用行集供 DispatchRegistrar 注册表过滤 + 能力清单叠加（条目保留）。
 */

@Repository
class DispatcherStateRepository {
    fun findByTypeKey(typeKey: String): DispatcherStateRow? =
        DispatcherStateTable
            .selectAll()
            .where { DispatcherStateTable.typeKey eq typeKey }
            .firstOrNull()
            ?.let(DispatcherStateRow::of)

    fun listAll(): List<DispatcherStateRow> = DispatcherStateTable.selectAll().map(DispatcherStateRow::of)

    /** 停用键集（注册表过滤消费——无行 = 启用，D25 缺省语义） */
    fun disabledTypeKeys(): Set<String> =
        DispatcherStateTable
            .selectAll()
            .where { DispatcherStateTable.enabled eq false }
            .map { it[DispatcherStateTable.typeKey] }
            .toSet()

    /** upsert：有行更新 enabled，无行插入（单行无竞争——直接 try insert 后 update） */
    fun upsert(
        typeKey: String,
        enabled: Boolean,
        actor: String,
        now: OffsetDateTime,
    ) {
        val updated =
            DispatcherStateTable.update({ DispatcherStateTable.typeKey eq typeKey }) {
                it[DispatcherStateTable.enabled] = enabled
                it.stampUpdated(DispatcherStateTable, actor, now)
            }
        if (updated == 0) {
            DispatcherStateTable.insert {
                it[DispatcherStateTable.typeKey] = typeKey
                it[DispatcherStateTable.enabled] = enabled
                it.stampCreated(DispatcherStateTable, actor, now)
            }
        }
    }
}
