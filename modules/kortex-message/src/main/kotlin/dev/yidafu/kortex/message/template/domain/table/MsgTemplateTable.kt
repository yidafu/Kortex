package dev.yidafu.kortex.message.template.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * kx_msg_template 模板资产（消息通知域核心设计 §2.3.1 列集 1:1——建表 = kortex-app V22）。
 * template_key + version 复合唯一（同键新草稿版本形态）；发布后版本不可变（F-M10-03——
 * 仅 DRAFT 可编辑，PUBLISHED 40971）；渠道差异化各建各的（渠道列区分）。
 * 无乐观锁 version_no（§2.3.1 通用纪律③——并发安全由「仅 DRAFT 可编辑 + 发布不可变」承载，§7-12）。
 */

/** 模板状态机（DRAFT → PUBLISHED 单向；调整 = 同键新草稿版本） */
enum class TemplateStatus(
    val wire: String,
) {
    DRAFT("DRAFT"),
    PUBLISHED("PUBLISHED"),
    ;

    companion object {
        fun of(wire: String): TemplateStatus = entries.first { it.wire == wire }
    }
}

object MsgTemplateTable : LongIdTable("kx_msg_template"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val templateKey = varchar("template_key", 64)
    val version = integer("version")
    val channelKey = varchar("channel_key", 64)
    val title = varchar("title", 255)

    /** `{{key}}` 占位（渲染语义 §2.5.2——render 宽松 / renderStrict 严格） */
    val body = text("body")
    val status = varchar("status", 16).default(TemplateStatus.DRAFT.wire)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_msg_template_key_version", templateKey, version)
    }
}

/** 模板行载体（纯数据；唯一持久化接触点 = 伴生 of(ResultRow)） */
data class MsgTemplateRow(
    val id: Long,
    val tenantId: String,
    val templateKey: String,
    val version: Int,
    val channelKey: String,
    val title: String,
    val body: String,
    val status: TemplateStatus,
    val createBy: String,
    val createTime: OffsetDateTime,
    val updateBy: String,
    val updateTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): MsgTemplateRow =
            MsgTemplateRow(
                id = r[MsgTemplateTable.id].value,
                tenantId = r[MsgTemplateTable.tenantId],
                templateKey = r[MsgTemplateTable.templateKey],
                version = r[MsgTemplateTable.version],
                channelKey = r[MsgTemplateTable.channelKey],
                title = r[MsgTemplateTable.title],
                body = r[MsgTemplateTable.body],
                status = TemplateStatus.of(r[MsgTemplateTable.status]),
                createBy = r[MsgTemplateTable.createBy],
                createTime = r[MsgTemplateTable.createTime],
                updateBy = r[MsgTemplateTable.updateBy],
                updateTime = r[MsgTemplateTable.updateTime],
            )
    }
}
