package dev.yidafu.kortex.message.rule.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.message.api.RecipientRuleDef
import dev.yidafu.kortex.message.rule.domain.table.MsgRuleRow
import dev.yidafu.kortex.message.rule.domain.table.MsgRuleTable
import dev.yidafu.kortex.message.rule.domain.table.RuleStatus
import dev.yidafu.kortex.message.rule.domain.table.SendMode
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * 规则仓（消息通知域核心设计 §2.5.7 rule/domain/repository 行为面：findByKey / page 查询族 /
 * version_no CAS update 族〔update 置回 DISABLED / publish 锁版 / enable / disable〕 /
 * listActive 缓存装载源 / listAll 对账面）。仓不发起新事务（事务由 core 服务层收口，规则 5）。
 * 仓层 UQ 兜底：insert 撞 uk_msg_rule_key 23505 上抛由服务层 rethrow 收口 40970。
 */

/** 规则管理面查询筛选（page 参数；status/eventType 可空 = 不过滤） */
data class RuleQuery(
    val eventType: String? = null,
    val status: RuleStatus? = null,
    val page: Int,
    val size: Int,
)

/** 规则创建命令（新建初始 DISABLED——locked=null / version=0 / version_no=0 固化在仓层） */
data class RuleCreateCommand(
    val ruleKey: String,
    val name: String,
    val eventType: String,
    val scopeFormKey: String?,
    val conditionScript: String?,
    val channelKey: String,
    val templateKey: String,
    val recipientRules: List<RecipientRuleDef>,
    val ccRules: List<RecipientRuleDef>?,
    val sendMode: SendMode,
    val mergeWindowSec: Int?,
)

/** 规则编辑命令（rule_key/event_type 不在编辑面——创建后不可改；操作人盖戳经仓方法参数） */
data class RuleUpdateCommand(
    val name: String,
    val scopeFormKey: String?,
    val conditionScript: String?,
    val channelKey: String,
    val templateKey: String,
    val recipientRules: List<RecipientRuleDef>,
    val ccRules: List<RecipientRuleDef>?,
    val sendMode: SendMode,
    val mergeWindowSec: Int?,
    val expectedVersionNo: Long,
)

@Repository
class MsgRuleRepository {
    /** 新建（DISABLED/locked=null/version=0/version_no=0 固化在仓层——字段面 = 创建命令单参承载） */
    fun insert(
        cmd: RuleCreateCommand,
        actor: String,
    ) {
        MsgRuleTable.insert { row ->
            row[MsgRuleTable.ruleKey] = cmd.ruleKey
            row[MsgRuleTable.name] = cmd.name
            row[MsgRuleTable.status] = RuleStatus.DISABLED.wire
            row[MsgRuleTable.eventType] = cmd.eventType
            row[MsgRuleTable.scopeFormKey] = cmd.scopeFormKey
            row[MsgRuleTable.conditionScript] = cmd.conditionScript
            row[MsgRuleTable.channelKey] = cmd.channelKey
            row[MsgRuleTable.templateKey] = cmd.templateKey
            row[MsgRuleTable.lockedTemplateVersion] = null
            row[MsgRuleTable.recipientRules] = cmd.recipientRules
            row[MsgRuleTable.ccRules] = cmd.ccRules
            row[MsgRuleTable.sendMode] = cmd.sendMode.wire
            row[MsgRuleTable.mergeWindowSec] = cmd.mergeWindowSec
            row[version] = 0
            row[versionNo] = 0
            row.stampCreated(MsgRuleTable, actor)
        }
    }

    fun findByKey(ruleKey: String): MsgRuleRow? =
        MsgRuleTable
            .selectAll()
            .where { MsgRuleTable.ruleKey eq ruleKey }
            .limit(1)
            .firstOrNull()
            ?.let(MsgRuleRow::of)

    fun page(query: RuleQuery): Pair<List<MsgRuleRow>, Long> {
        val predicate =
            buildList {
                add(Op.TRUE)
                query.eventType?.let { add(MsgRuleTable.eventType eq it) }
                query.status?.let { add(MsgRuleTable.status eq it.wire) }
            }.reduce { acc, cond -> acc and cond }
        val total = MsgRuleTable.selectAll().where { predicate }.count()
        val rows =
            MsgRuleTable
                .selectAll()
                .where { predicate }
                .orderBy(MsgRuleTable.id to SortOrder.ASC)
                .limit(query.size)
                .offset(((query.page - 1).coerceAtLeast(0)).toLong() * query.size)
                .map(MsgRuleRow::of)
        return rows to total
    }

    /** 活跃规则集原始行（ENABLED 全量——缓存装载源；行解码在缓存侧逐行容错，§2.5.1 坏行容错） */
    fun listActiveRows(): List<ResultRow> =
        MsgRuleTable
            .selectAll()
            .where { MsgRuleTable.status eq RuleStatus.ENABLED.wire }
            .orderBy(MsgRuleTable.id to SortOrder.ASC)
            .map { it }

    /** 全量（注册表 ↔ 种子规则对账断言面，§6-3） */
    fun listAll(): List<MsgRuleRow> =
        MsgRuleTable
            .selectAll()
            .orderBy(MsgRuleTable.id to SortOrder.ASC)
            .map(MsgRuleRow::of)

    /**
     * 编辑 CAS（version_no 前置；编辑置回 DISABLED 待发布——locked 不清空，§2.5.9 状态机；
     * 0 行 = 并发改写返回 null 由服务层收口 40902）。
     */
    fun updateDetails(
        ruleKey: String,
        cmd: RuleUpdateCommand,
        actor: String,
    ): MsgRuleRow? {
        val updated =
            MsgRuleTable.update({ (MsgRuleTable.ruleKey eq ruleKey) and (MsgRuleTable.versionNo eq cmd.expectedVersionNo) }) { row ->
                row[MsgRuleTable.name] = cmd.name
                row[MsgRuleTable.scopeFormKey] = cmd.scopeFormKey
                row[MsgRuleTable.conditionScript] = cmd.conditionScript
                row[MsgRuleTable.channelKey] = cmd.channelKey
                row[MsgRuleTable.templateKey] = cmd.templateKey
                row[MsgRuleTable.recipientRules] = cmd.recipientRules
                row[MsgRuleTable.ccRules] = cmd.ccRules
                row[MsgRuleTable.sendMode] = cmd.sendMode.wire
                row[MsgRuleTable.mergeWindowSec] = cmd.mergeWindowSec
                row[MsgRuleTable.status] = RuleStatus.DISABLED.wire
                row[MsgRuleTable.versionNo] = cmd.expectedVersionNo + 1
                row.stampUpdated(MsgRuleTable, actor)
            }
        return if (updated > 0) findByKey(ruleKey) else null
    }

    /** 发布 CAS：version 递增 + 锁定模板版（F-M10-03；发布与启停正交不翻转 status） */
    fun publish(
        ruleKey: String,
        expectedVersionNo: Long,
        lockedTemplateVersion: Int,
        actor: String,
    ): MsgRuleRow? {
        val current = findByKey(ruleKey) ?: return null
        val updated =
            MsgRuleTable.update({ (MsgRuleTable.ruleKey eq ruleKey) and (MsgRuleTable.versionNo eq expectedVersionNo) }) { row ->
                row[MsgRuleTable.lockedTemplateVersion] = lockedTemplateVersion
                row[MsgRuleTable.version] = current.version + 1
                row[MsgRuleTable.versionNo] = expectedVersionNo + 1
                row.stampUpdated(MsgRuleTable, actor)
            }
        return if (updated > 0) findByKey(ruleKey) else null
    }

    /** 启停 CAS（可逆幂等——已处目标态时服务层短路不落库） */
    fun setStatus(
        ruleKey: String,
        expectedVersionNo: Long,
        status: RuleStatus,
        actor: String,
    ): MsgRuleRow? {
        val updated =
            MsgRuleTable.update({ (MsgRuleTable.ruleKey eq ruleKey) and (MsgRuleTable.versionNo eq expectedVersionNo) }) { row ->
                row[MsgRuleTable.status] = status.wire
                row[MsgRuleTable.versionNo] = expectedVersionNo + 1
                row.stampUpdated(MsgRuleTable, actor)
            }
        return if (updated > 0) findByKey(ruleKey) else null
    }

    /** 状态行计数（IT 种子幂等断言面） */
    fun countByStatus(status: RuleStatus): Long =
        MsgRuleTable
            .selectAll()
            .where { MsgRuleTable.status eq status.wire }
            .count()

    /** 渠道引用反查计数（渠道 usage 面——§2.6.1 #14） */
    fun countByChannel(channelKey: String): Long =
        MsgRuleTable
            .selectAll()
            .where { MsgRuleTable.channelKey eq channelKey }
            .count()
}
