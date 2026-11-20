package dev.yidafu.kortex.message.rule.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.message.api.RecipientRuleDef
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * kx_msg_rule 规则资产（消息通知域核心设计 §2.3.1 列集 1:1——建表 = kortex-app V22，本对象仅
 * 运行时映射声明 D21 零建表职责）。规则状态机双轴（§2.5.9）：status × locked_template_version
 * 正交——新建初始 DISABLED；编辑置回 DISABLED 待发布且 locked 不清空；publish 不翻转 status。
 * 无逻辑删除列（§2.3.1 通用纪律②——停用 = status 可逆切换）；乐观锁 version_no（管理端实体）。
 */

/** 规则启停（可逆；ENABLED = 匹配参与判据——活跃规则缓存装载面，§2.7） */
enum class RuleStatus(
    val wire: String,
) {
    ENABLED("ENABLED"),
    DISABLED("DISABLED"),
    ;

    companion object {
        fun of(wire: String): RuleStatus = entries.first { it.wire == wire }
    }
}

/** 发送模式（IMMEDIATE / MERGE——merge_window_sec > 0 且 MERGE 才走合并路径，§2.5.10④） */
enum class SendMode(
    val wire: String,
) {
    IMMEDIATE("IMMEDIATE"),
    MERGE("MERGE"),
    ;

    companion object {
        fun of(wire: String): SendMode = entries.first { it.wire == wire }
    }
}

object MsgRuleTable : LongIdTable("kx_msg_rule"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")

    /** 业务身份键（uk 唯一不可改；种子幂等键同源） */
    val ruleKey = varchar("rule_key", 64)
    val name = varchar("name", 128)
    val status = varchar("status", 16).default(RuleStatus.DISABLED.wire)

    /** 事件类型锚（创建后不可改；MessageEvents wire 值） */
    val eventType = varchar("event_type", 64)

    /** 作用域单轴（R1 去流程化——NULL=全部，非空 = event.formKey 精确匹配；scope_node_key 删列） */
    val scopeFormKey = varchar("scope_form_key", 64).nullable()

    /** 条件脚本（D2 ②栈 QuickJS，唯一形态 function evaluate(ctx){...}；异常/沙箱缺席 = 不匹配 fail-closed） */
    val conditionScript = text("condition_script").nullable()
    val channelKey = varchar("channel_key", 64)
    val templateKey = varchar("template_key", 64)

    /** 发布锁定模板当前已发布最高版（F-M10-03；非空 = 已发布判据） */
    val lockedTemplateVersion = integer("locked_template_version").nullable()
    val recipientRules = jsonb("recipient_rules", RecipientRulesCarrier::serialize, RecipientRulesCarrier::deserialize)

    /** 抄送独立配置块（独立接收人；独立消息行 recipient_type=CC——可配独立模板面随 §7 批） */
    val ccRules = jsonb("cc_rules", RecipientRulesCarrier::serialize, RecipientRulesCarrier::deserialize).nullable()
    val sendMode = varchar("send_mode", 16).default(SendMode.IMMEDIATE.wire)
    val mergeWindowSec = integer("merge_window_sec").nullable()

    /** 发布版本（发布递增；新建 0） */
    val version = integer("version").default(0)

    /** 乐观锁 CAS（update 必填回传） */
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_msg_rule_key", ruleKey)
        index(customIndexName = "idx_msg_rule_status_event", isUnique = false, status, eventType)
    }
}

/** 规则行载体（纯数据；唯一持久化接触点 = 伴生 of(ResultRow)） */
data class MsgRuleRow(
    val id: Long,
    val tenantId: String,
    val ruleKey: String,
    val name: String,
    val status: RuleStatus,
    val eventType: String,
    val scopeFormKey: String?,
    val conditionScript: String?,
    val channelKey: String,
    val templateKey: String,
    val lockedTemplateVersion: Int?,
    val recipientRules: List<RecipientRuleDef>,
    val ccRules: List<RecipientRuleDef>?,
    val sendMode: SendMode,
    val mergeWindowSec: Int?,
    val version: Int,
    val versionNo: Long,
    val createBy: String,
    val createTime: OffsetDateTime,
    val updateBy: String,
    val updateTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): MsgRuleRow =
            MsgRuleRow(
                id = r[MsgRuleTable.id].value,
                tenantId = r[MsgRuleTable.tenantId],
                ruleKey = r[MsgRuleTable.ruleKey],
                name = r[MsgRuleTable.name],
                status = RuleStatus.of(r[MsgRuleTable.status]),
                eventType = r[MsgRuleTable.eventType],
                scopeFormKey = r[MsgRuleTable.scopeFormKey],
                conditionScript = r[MsgRuleTable.conditionScript],
                channelKey = r[MsgRuleTable.channelKey],
                templateKey = r[MsgRuleTable.templateKey],
                lockedTemplateVersion = r[MsgRuleTable.lockedTemplateVersion],
                recipientRules = r[MsgRuleTable.recipientRules],
                ccRules = r[MsgRuleTable.ccRules],
                sendMode = SendMode.of(r[MsgRuleTable.sendMode]),
                mergeWindowSec = r[MsgRuleTable.mergeWindowSec],
                version = r[MsgRuleTable.version],
                versionNo = r[MsgRuleTable.versionNo],
                createBy = r[MsgRuleTable.createBy],
                createTime = r[MsgRuleTable.createTime],
                updateBy = r[MsgRuleTable.updateBy],
                updateTime = r[MsgRuleTable.updateTime],
            )
    }
}
