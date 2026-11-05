package dev.yidafu.kortex.common.db

import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.Column

/**
 * 审计四件套契约（承原仓 common.db.AuditColumns）：create_by / create_time / update_by / update_time。
 * 平台自有表时间列一律 timestamptz（D42 教训：naive TIMESTAMP 实测差 8h），载体 OffsetDateTime。
 * 盖戳助手（stampCreated / stampUpdated）随首个写链路落码收编。
 */
interface AuditColumns {
    val createBy: Column<String>
    val createTime: Column<OffsetDateTime>
    val updateBy: Column<String>
    val updateTime: Column<OffsetDateTime>
}
