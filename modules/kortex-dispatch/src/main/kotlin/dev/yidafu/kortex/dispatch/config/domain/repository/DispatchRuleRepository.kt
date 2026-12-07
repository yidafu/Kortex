package dev.yidafu.kortex.dispatch.config.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.dispatch.config.domain.table.ConditionNodeCarrier
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleStatus
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleTable
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStepsCarrier
import dev.yidafu.kortex.dispatch.config.domain.table.InputVarsCarrier
import dev.yidafu.kortex.dispatch.config.domain.table.StringListCarrier
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * 规则资产仓（一行一版本，D14/D47；读恒过滤逻辑删位；CAS version_no 更新——0 行 = 40902 调用面收口）。
 * 解析参与语义（读侧独立判定）= PUBLISHED ∧ 生效期内 ∧ 未删——状态与生效期正交（§2.4.7）。
 */

@Repository
class DispatchRuleRepository : DispatchRuleStore {
    override fun insert(row: DispatchRuleRow): Long =
        DispatchRuleTable
            .insert {
                it[ruleKey] = row.ruleKey
                it[version] = row.version
                it[name] = row.name
                it[status] = row.status.name
                it[assetSource] = row.source.name
                it[decisionVisible] = row.decisionVisible
                it[stepsJson] = DispatchStepsCarrier.encode(row.steps)
                it[inputVarsJson] = InputVarsCarrier.encode(row.inputVars)
                it[conditionJson] = ConditionNodeCarrier.encode(row.condition)
                it[conditionScript] = row.conditionScript
                it[geoListKeysJson] = StringListCarrier.encode(row.geoListKeys)
                it[effectiveFrom] = row.effectiveFrom
                it[effectiveTo] = row.effectiveTo
                it[deleted] = row.deleted
                it.stampCreated(DispatchRuleTable, row.createBy, row.createTime)
            }.let { checkNotNull(it)[DispatchRuleTable.id].value }

    fun findById(id: Long): DispatchRuleRow? =
        DispatchRuleTable
            .selectAll()
            .where { (DispatchRuleTable.id eq id) and DispatchRuleTable.deleted.eq(false) }
            .firstOrNull()
            ?.let(DispatchRuleRow::of)

    fun findByKeyVersion(
        ruleKey: String,
        version: Int,
    ): DispatchRuleRow? =
        DispatchRuleTable
            .selectAll()
            .where {
                (DispatchRuleTable.ruleKey eq ruleKey) and
                    (DispatchRuleTable.version eq version) and
                    DispatchRuleTable.deleted.eq(false)
            }.firstOrNull()
            ?.let(DispatchRuleRow::of)

    override fun listVersions(ruleKey: String): List<DispatchRuleRow> =
        DispatchRuleTable
            .selectAll()
            .where { (DispatchRuleTable.ruleKey eq ruleKey) and DispatchRuleTable.deleted.eq(false) }
            .orderBy(DispatchRuleTable.version to SortOrder.DESC)
            .map(DispatchRuleRow::of)

    /** 全版本最大号（含逻辑删除行——§7-15：取号统计含 deleted，删后重建不复用版本号） */
    override fun maxVersionIncludingDeleted(ruleKey: String): Int =
        DispatchRuleTable
            .selectAll()
            .where { DispatchRuleTable.ruleKey eq ruleKey }
            .maxOfOrNull { it[DispatchRuleTable.version] } ?: 0

    /** 活动草稿（同 rule_key 至多一个——服务层 40934 校验源） */
    fun findActiveDraft(ruleKey: String): DispatchRuleRow? =
        DispatchRuleTable
            .selectAll()
            .where {
                (DispatchRuleTable.ruleKey eq ruleKey) and
                    (DispatchRuleTable.status eq DispatchRuleStatus.DRAFT.name) and
                    DispatchRuleTable.deleted.eq(false)
            }.firstOrNull()
            ?.let(DispatchRuleRow::of)

    /**
     * 解析参与集（§2.4.7 读侧判定）：PUBLISHED ∧ 生效期内 ∧ 未删——**每 rule_key 版本唯一**
     * （§2.4.1 修订：历史版本不参与堆叠合并；生效期未到的次新版本不顶替在窗版本）。
     */
    fun findResolvable(
        ruleKeys: List<String>,
        now: OffsetDateTime,
    ): List<DispatchRuleRow> = findLatestPerKey(ruleKeys, now)

    /** 每 rule_key 取可解析集内最大 version（版本唯一解析；无钉版触发与沙箱共用） */
    fun findLatestPerKey(
        ruleKeys: List<String>,
        now: OffsetDateTime,
    ): List<DispatchRuleRow> = findResolved(ruleKeys, emptyMap(), now)

    /**
     * 解析集 = 逐 key 判定：钉版键精确命中（缺失即该 key 空缺、不回落）、未钉键取最新。
     * pins 里不属于 ruleKeys 的键一律忽略——「多带 pin 不会多解析」由本方法保证，
     * 不依赖调用方保证 pins ⊆ ruleKeys（防跨 key 串规则）。
     */
    fun findResolved(
        ruleKeys: List<String>,
        pins: Map<String, Int>,
        now: OffsetDateTime,
    ): List<DispatchRuleRow> {
        val rows = findResolvableVersions(ruleKeys, now)
        return ruleKeys.mapNotNull { key ->
            val candidates = rows.filter { it.ruleKey == key }
            val pinned = pins[key]
            if (pinned != null) {
                candidates.firstOrNull { it.version == pinned }
            } else {
                candidates.maxByOrNull { it.version }
            }
        }
    }

    /**
     * 触发级钉版解析：精确 (ruleKey, version) 命中可解析集——钉版 DISABLED / 出生效窗 =
     * 该 key 空缺，**不回落其它版本**（重发布不改在途行为的钉版语义）。
     */
    fun findPinned(
        pins: Map<String, Int>,
        now: OffsetDateTime,
    ): List<DispatchRuleRow> = findResolved(pins.keys.toList(), pins, now)

    /** 可解析候选全集（PUBLISHED ∧ 生效期内 ∧ 未删；生效期窗内存滤——状态与生效期正交） */
    private fun findResolvableVersions(
        ruleKeys: List<String>,
        now: OffsetDateTime,
    ): List<DispatchRuleRow> =
        if (ruleKeys.isEmpty()) {
            emptyList()
        } else {
            val base =
                (DispatchRuleTable.ruleKey inList ruleKeys.distinct()) and
                    (DispatchRuleTable.status eq DispatchRuleStatus.PUBLISHED.name) and
                    DispatchRuleTable.deleted.eq(false)
            DispatchRuleTable
                .selectAll()
                .where { base }
                .map(DispatchRuleRow::of)
                .filter { row ->
                    (row.effectiveFrom == null || !row.effectiveFrom.isAfter(now)) &&
                        (row.effectiveTo == null || !row.effectiveTo.isBefore(now))
                }
        }

    /** 管理面分页（keyword 按 rule_key 模糊；status 过滤） */
    fun page(
        keyword: String?,
        status: DispatchRuleStatus?,
        page: Int,
        size: Int,
    ): Pair<List<DispatchRuleRow>, Long> {
        val ops =
            buildList {
                add(DispatchRuleTable.deleted.eq(false))
                keyword?.takeIf { it.isNotBlank() }?.let { add(DispatchRuleTable.ruleKey like "%$it%") }
                status?.let { add(DispatchRuleTable.status eq it.name) }
            }
        val predicate = ops.reduce { a, b -> a and b }
        val total = DispatchRuleTable.selectAll().where { predicate }.count()
        val items =
            DispatchRuleTable
                .selectAll()
                .where { predicate }
                .orderBy(DispatchRuleTable.id to SortOrder.DESC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(DispatchRuleRow::of)
        return items to total
    }

    /** CAS 全字段更新（草稿态；0 行 = 版本冲突/状态漂移——调用面 requireCas） */
    fun casUpdate(
        id: Long,
        expectedVersionNo: Long,
        row: DispatchRuleRow,
    ): Boolean =
        DispatchRuleTable.update({
            (DispatchRuleTable.id eq id) and (DispatchRuleTable.versionNo eq expectedVersionNo)
        }) {
            it[name] = row.name
            it[stepsJson] = DispatchStepsCarrier.encode(row.steps)
            it[inputVarsJson] = InputVarsCarrier.encode(row.inputVars)
            it[conditionJson] = ConditionNodeCarrier.encode(row.condition)
            it[conditionScript] = row.conditionScript
            it[geoListKeysJson] = StringListCarrier.encode(row.geoListKeys)
            it[effectiveFrom] = row.effectiveFrom
            it[effectiveTo] = row.effectiveTo
            it[versionNo] = expectedVersionNo + 1
            it.stampUpdated(DispatchRuleTable, row.updateBy, row.updateTime)
        } > 0

    /** 状态迁移 CAS（publish/disable/enable——version 不动：一行一版本，新版本 = 另存新草稿） */
    override fun casTransition(
        id: Long,
        expectedVersionNo: Long,
        newStatus: DispatchRuleStatus,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        DispatchRuleTable.update({
            (DispatchRuleTable.id eq id) and (DispatchRuleTable.versionNo eq expectedVersionNo)
        }) {
            it[status] = newStatus.name
            it[versionNo] = expectedVersionNo + 1
            it.stampUpdated(DispatchRuleTable, actor, now)
        } > 0

    /** 逻辑删 CAS（删除前置引用反查在服务层） */
    fun casDelete(
        id: Long,
        expectedVersionNo: Long,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        DispatchRuleTable.update({
            (DispatchRuleTable.id eq id) and (DispatchRuleTable.versionNo eq expectedVersionNo)
        }) {
            it[deleted] = true
            it[versionNo] = expectedVersionNo + 1
            it.stampUpdated(DispatchRuleTable, actor, now)
        } > 0

    /** 引用反查（geo_list_keys_json 引用存在性——jsonb 无 LIKE，规则量百级内存滤除） */
    fun countReferencingGeoList(listKey: String): Long =
        DispatchRuleTable
            .selectAll()
            .where { DispatchRuleTable.deleted.eq(false) }
            .map { StringListCarrier.decode(it[DispatchRuleTable.geoListKeysJson]) }
            .count { keys -> listKey in keys.orEmpty() }
            .toLong()
}
