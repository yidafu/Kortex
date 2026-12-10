package dev.yidafu.kortex.flow.web.mapper

import java.time.OffsetDateTime
import kotlinx.datetime.Instant

/*
 * 任务/定义两控制器共享 wire 助手单源（2026-12-06 行数预算拆分批 + jscpd 顺带收敛——
 * totalPages/enumOf/toWireInstant 此前 ×2 逐字双份〔FlowDefinitionController ↔ FlowTaskController〕；
 * web 协议层 kover 排除口径按 package 生效）。
 * 目录位 = `web/mapper/`（分层落码定式「映射器收各层根 mapper/」——协议层里只留端点与身份）。
 */

internal fun totalPages(
    total: Long,
    size: Int,
): Int = ((total + size - 1) / size).toInt()

/** 词表值 → 枚举安全窄化（库值越表 = 兜底而非抛——读面宽容） */
internal inline fun <reified E : Enum<E>> enumOf(
    value: String,
    parse: (String) -> E,
): E? = runCatching { parse(value) }.getOrNull()

/** java OffsetDateTime → kotlinx Instant（kotlinx-datetime 0.8 无互转扩展） */
internal fun OffsetDateTime.toWireInstant(): Instant = Instant.fromEpochMilliseconds(toInstant().toEpochMilli())
