package dev.yidafu.kortex.common.db

import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder

/*
 * 四件审计列契约与盖戳助手（语义照搬原仓 common.db.AuditColumns 2026-11-01 收口件）：
 * 平台自有表统一声明 create_by/create_time/update_by/update_time 四列（timestamptz，D42——
 * naive TIMESTAMP 实测差 8h），语句块内一行盖戳——
 * ```
 * XxxTable.insert {
 *     // …业务列…
 *     it.stampCreated(XxxTable, actorKey)              // 四列同值同刻
 * }
 * XxxTable.update({ … }) {
 *     // …业务列…
 *     it.stampUpdated(XxxTable, actorKey)              // update 两列同值同刻
 * }
 * ```
 * insert / update 语句块均可用（InsertStatement 与 UpdateStatement 的公共父类即 UpdateBuilder）；
 * 时间统一 OffsetDateTime.now(ZoneOffset.UTC)（timestamptz 下 UTC 显式为准）。
 */

/** 四件审计列契约：create_by/create_time/update_by/update_time（列类型全仓同构：varchar(64) + timestamptz） */
interface AuditColumns {
    val createBy: Column<String>
    val createTime: Column<OffsetDateTime>
    val updateBy: Column<String>
    val updateTime: Column<OffsetDateTime>
}

/** 新建盖戳：四列一次写齐（createBy/updateBy 同 actor、createTime/updateTime 同刻） */
fun UpdateBuilder<*>.stampCreated(
    cols: AuditColumns,
    actorKey: String,
    now: OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC),
) {
    set(cols.createBy, actorKey)
    set(cols.createTime, now)
    set(cols.updateBy, actorKey)
    set(cols.updateTime, now)
}

/** 更新盖戳：update_by/update_time 两列一次写齐（同 actor 同刻） */
fun UpdateBuilder<*>.stampUpdated(
    cols: AuditColumns,
    actorKey: String,
    now: OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC),
) {
    set(cols.updateBy, actorKey)
    set(cols.updateTime, now)
}
