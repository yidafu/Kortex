package dev.yidafu.kortex.message.template.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.message.template.domain.table.MsgTemplateRow
import dev.yidafu.kortex.message.template.domain.table.MsgTemplateTable
import dev.yidafu.kortex.message.template.domain.table.TemplateStatus
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * 模板仓（消息通知域核心设计 §2.5.7 template/domain/repository 行为面：findByKeyAndVersion /
 * latestPublished〔发布锁与回退链解析源〕/ highestPublished〔规则发布锁定取版〕/
 * findLatest〔管理端详情/编辑面〕/ listLatestByChannel 每键最新版投影分页）。仓不发起新事务。
 */

/** 模板草稿命令（键 + 渠道归属 + 正文双字段——新建/编辑共承载；version 由服务层派生后随方法参） */
data class TemplateDraftCommand(
    val templateKey: String,
    val channelKey: String,
    val title: String,
    val body: String,
)

@Repository
class MsgTemplateRepository {
    fun insert(
        cmd: TemplateDraftCommand,
        version: Int,
        actor: String,
        now: OffsetDateTime,
    ) {
        MsgTemplateTable.insert { row ->
            row[MsgTemplateTable.templateKey] = cmd.templateKey
            row[MsgTemplateTable.version] = version
            row[MsgTemplateTable.channelKey] = cmd.channelKey
            row[MsgTemplateTable.title] = cmd.title
            row[MsgTemplateTable.body] = cmd.body
            row[MsgTemplateTable.status] = TemplateStatus.DRAFT.wire
            row.stampCreated(MsgTemplateTable, actor, now)
        }
    }

    /** 精确键版本（发布锁匹配 / 回退链装载源——锁定版精确匹配，§2.5.1 步骤 4） */
    fun findByKeyAndVersion(
        templateKey: String,
        version: Int,
    ): MsgTemplateRow? =
        MsgTemplateTable
            .selectAll()
            .where { (MsgTemplateTable.templateKey eq templateKey) and (MsgTemplateTable.version eq version) }
            .limit(1)
            .firstOrNull()
            ?.let(MsgTemplateRow::of)

    /** 键当前最高版（含 DRAFT——新建同键新草稿版本号派生源） */
    fun findMaxVersion(templateKey: String): Int? =
        MsgTemplateTable
            .selectAll()
            .where { MsgTemplateTable.templateKey eq templateKey }
            .orderBy(MsgTemplateTable.version to SortOrder.DESC)
            .limit(1)
            .firstOrNull()
            ?.get(MsgTemplateTable.version)

    /** 键当前最高已发布版（规则发布锁定取版——锁定版本不存在 = 422 校验失败，§2.5.9） */
    fun findHighestPublishedVersion(templateKey: String): Int? =
        MsgTemplateTable
            .selectAll()
            .where { (MsgTemplateTable.templateKey eq templateKey) and (MsgTemplateTable.status eq TemplateStatus.PUBLISHED.wire) }
            .orderBy(MsgTemplateTable.version to SortOrder.DESC)
            .limit(1)
            .firstOrNull()
            ?.get(MsgTemplateTable.version)

    /** 键最高已发布版行（C-36 回退链第二级——渠道默认模板 renderStrict 装载源） */
    fun findLatestPublished(templateKey: String): MsgTemplateRow? {
        val version = findHighestPublishedVersion(templateKey) ?: return null
        return findByKeyAndVersion(templateKey, version)
    }

    /** 键最高版行（任意状态——管理端详情/编辑投影） */
    fun findLatest(templateKey: String): MsgTemplateRow? {
        val version = findMaxVersion(templateKey) ?: return null
        return findByKeyAndVersion(templateKey, version)
    }

    /** 每键最新版行集（列表投影——资产数小全量返回，§2.6.1 #6；分页内存收口） */
    fun listLatest(): List<MsgTemplateRow> {
        val latestVersions =
            MsgTemplateTable
                .selectAll()
                .orderBy(MsgTemplateTable.templateKey to SortOrder.ASC, MsgTemplateTable.version to SortOrder.DESC)
                .map(MsgTemplateRow::of)
        return latestVersions
            .groupBy { it.templateKey }
            .map { (_, rows) -> rows.first() }
    }

    /** 编辑 CAS（仅 DRAFT 可编辑面由服务层守卫；PUBLISHED 行进本方法 = 0 行拒绝） */
    fun updateDraft(
        cmd: TemplateDraftCommand,
        version: Int,
        actor: String,
    ): MsgTemplateRow? {
        val updated =
            MsgTemplateTable.update(
                {
                    (MsgTemplateTable.templateKey eq cmd.templateKey) and
                        (MsgTemplateTable.version eq version) and
                        (MsgTemplateTable.status eq TemplateStatus.DRAFT.wire)
                },
            ) { row ->
                row[MsgTemplateTable.channelKey] = cmd.channelKey
                row[MsgTemplateTable.title] = cmd.title
                row[MsgTemplateTable.body] = cmd.body
                row.stampUpdated(MsgTemplateTable, actor)
            }
        return if (updated > 0) findByKeyAndVersion(cmd.templateKey, version) else null
    }

    /** 发布 CAS（DRAFT → PUBLISHED 版本冻结；PUBLISHED 行进本方法 = 0 行拒绝——publish 幂等面同收口） */
    fun publish(
        templateKey: String,
        version: Int,
        actor: String,
    ): MsgTemplateRow? {
        val updated =
            MsgTemplateTable.update(
                {
                    (MsgTemplateTable.templateKey eq templateKey) and
                        (MsgTemplateTable.version eq version) and
                        (MsgTemplateTable.status eq TemplateStatus.DRAFT.wire)
                },
            ) { row ->
                row[MsgTemplateTable.status] = TemplateStatus.PUBLISHED.wire
                row.stampUpdated(MsgTemplateTable, actor)
            }
        return if (updated > 0) findByKeyAndVersion(templateKey, version) else null
    }

    /** 对账/排障读面 */
    fun listAll(): List<MsgTemplateRow> =
        MsgTemplateTable
            .selectAll()
            .where { Op.TRUE }
            .orderBy(MsgTemplateTable.id to SortOrder.ASC)
            .map(MsgTemplateRow::of)

    /** 渠道引用反查计数（渠道 usage 面——§2.6.1 #14） */
    fun countByChannel(channelKey: String): Long =
        MsgTemplateTable
            .selectAll()
            .where { MsgTemplateTable.channelKey eq channelKey }
            .count()
}
