package dev.yidafu.kortex.flow.domain.repository

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.domain.table.ProcessDefTable
import dev.yidafu.kortex.flow.domain.table.ProcessPublishSnapshotTable
import dev.yidafu.kortex.flow.domain.table.ProcessVersionTable
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.andWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/*
 * 定义资产仓储（kx_process_def / kx_process_version / kx_process_publish_snapshot；
 * 仓不发起新事务，事务边界在 core 服务层——平台定式）。行载体纯数据 + 唯一持久化接触点 = 伴生 of。
 */

/** 定义资产行（kx_process_def；R15-3 增草稿两列——draftXml/draftVersionNo 草稿轴投影） */
data class ProcessDefRow(
    val id: Long,
    val processDefKey: String,
    val name: String,
    val description: String?,
    val categoryKey: String?,
    val source: String,
    val status: String,
    val deleted: Boolean,
    val versionNo: Long,
    val draftXml: String?,
    val draftVersionNo: Long,
) {
    val suspended: Boolean get() = status == STATUS_SUSPENDED

    companion object {
        const val STATUS_EDITING = "EDITING"
        const val STATUS_PUBLISHED = "PUBLISHED"
        const val STATUS_SUSPENDED = "SUSPENDED"
        const val STATUS_DELETED = "DELETED"

        fun of(r: ResultRow): ProcessDefRow =
            ProcessDefRow(
                id = r[ProcessDefTable.id].value,
                processDefKey = r[ProcessDefTable.processDefKey],
                name = r[ProcessDefTable.name],
                description = r[ProcessDefTable.description],
                categoryKey = r[ProcessDefTable.categoryKey],
                source = r[ProcessDefTable.assetSource],
                status = r[ProcessDefTable.status],
                deleted = r[ProcessDefTable.deleted],
                versionNo = r[ProcessDefTable.versionNo],
                draftXml = r[ProcessDefTable.draftXml],
                draftVersionNo = r[ProcessDefTable.draftVersionNo],
            )
    }
}

/** 版本资产行（kx_process_version——发布后不可变） */
data class ProcessVersionRow(
    val id: Long,
    val processDefKey: String,
    val version: Int,
    val bpmnXml: String,
    val ir: ProcessIr,
    val irSchemaVersion: Int,
    val irHash: String,
    val compilerVersion: String,
    val publishedAt: OffsetDateTime?,
)

class ProcessDefinitionRepository {
    fun findDef(defKey: String): ProcessDefRow? =
        ProcessDefTable
            .selectAll()
            .where { (ProcessDefTable.processDefKey eq defKey) and (ProcessDefTable.deleted eq false) }
            .firstOrNull()
            ?.let(ProcessDefRow::of)

    @Suppress("LongParameterList") // 列集插入面（Exposed 列位直映——收参数对象只加解包噪音，runtime 仓同款口径）
    fun insertDef(
        defKey: String,
        defName: String,
        defCategoryKey: String?,
        defSource: String,
        actor: String,
        at: OffsetDateTime,
    ): Long =
        ProcessDefTable
            .insert {
                it[processDefKey] = defKey
                it[ProcessDefTable.name] = defName
                it[categoryKey] = defCategoryKey
                it[assetSource] = defSource
                it[status] = ProcessDefRow.STATUS_EDITING
                it[createBy] = actor
                it[createTime] = at
                it[updateBy] = actor
                it[updateTime] = at
            }.let { checkNotNull(it)[ProcessDefTable.id].value }

    /** 定义级挂起 / 激活（M4①——仅阻新发起；CAS version_no 防并发状态写） */
    fun casStatus(
        defKey: String,
        expectedVersionNo: Long,
        toStatus: String,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        ProcessDefTable.update(
            { (ProcessDefTable.processDefKey eq defKey) and (ProcessDefTable.versionNo eq expectedVersionNo) },
        ) {
            it[status] = toStatus
            it[versionNo] = expectedVersionNo + 1
            it[updateBy] = actor
            it[updateTime] = now
        } > 0

    /**
     * 草稿保存 CAS（R15-3——draft_version_no 计数器；0 行 = 失配/查无，调用面收口 40980/40412。
     * 与定义态 version_no 正交：草稿保存不推进 version_no、状态变更不动 draft_version_no）
     */
    fun casSaveDraft(
        defKey: String,
        expectedDraftVersionNo: Long,
        draftXml: String,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        ProcessDefTable.update(
            { (ProcessDefTable.processDefKey eq defKey) and (ProcessDefTable.draftVersionNo eq expectedDraftVersionNo) },
        ) {
            it[ProcessDefTable.draftXml] = draftXml
            it[ProcessDefTable.draftVersionNo] = expectedDraftVersionNo + 1
            it[updateBy] = actor
            it[updateTime] = now
        } > 0

    /**
     * 草稿置发布基线（R15-4 ——联合发布消费草稿后清 draft_xml，draft_version_no 计数器保留
     *〔CAS 连续性〕；CAS expectedDraftVersionNo 防并发 PUT draft 丢稿——0 行 = 并发新草稿在场，
     * 保留不动（发布钉住的是校验通过的版本，新草稿留待下一轮））
     */
    fun clearDraft(
        defKey: String,
        expectedDraftVersionNo: Long,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        ProcessDefTable.update(
            { (ProcessDefTable.processDefKey eq defKey) and (ProcessDefTable.draftVersionNo eq expectedDraftVersionNo) },
        ) {
            it[ProcessDefTable.draftXml] = null
            it[updateBy] = actor
            it[updateTime] = now
        } > 0

    fun nextVersion(defKey: String): Int =
        (
            ProcessVersionTable
                .selectAll()
                .where { ProcessVersionTable.processDefKey eq defKey }
                .maxOfOrNull { it[ProcessVersionTable.version] } ?: 0
        ) + 1

    /** 版本行数（「此前有没有版本行」的直接观测——首次发布判定不从号数推断） */
    fun countVersions(defKey: String): Long =
        ProcessVersionTable
            .selectAll()
            .where { ProcessVersionTable.processDefKey eq defKey }
            .count()

    @Suppress("LongParameterList") // 列集插入面（同上）
    fun insertVersion(
        defKey: String,
        versionNo: Int,
        xml: String,
        ir: ProcessIr,
        hash: String,
        compiler: String,
        published: OffsetDateTime,
        actor: String,
    ): Long =
        ProcessVersionTable
            .insert {
                it[processDefKey] = defKey
                it[ProcessVersionTable.version] = versionNo
                it[bpmnXml] = xml
                it[irJson] = KJson.default.encodeToJsonElement(ProcessIr.serializer(), ir)
                it[irSchemaVersion] = ProcessIr.CURRENT_VERSION
                it[ProcessVersionTable.irHash] = hash
                it[ProcessVersionTable.compilerVersion] = compiler
                it[ProcessVersionTable.publishedAt] = published
                it[createBy] = actor
                it[createTime] = published
                it[updateBy] = actor
                it[updateTime] = published
            }.let { checkNotNull(it)[ProcessVersionTable.id].value }

    fun findVersion(
        defKey: String,
        version: Int,
    ): ProcessVersionRow? =
        ProcessVersionTable
            .selectAll()
            .where { (ProcessVersionTable.processDefKey eq defKey) and (ProcessVersionTable.version eq version) }
            .firstOrNull()
            ?.let(::toVersionRow)

    /** 最新已发布版本（ir_json 在场 = 发布版本——草稿轴一期不存在，全版本即发布版本） */
    fun latestPublishedVersion(defKey: String): ProcessVersionRow? =
        ProcessVersionTable
            .selectAll()
            .where { ProcessVersionTable.processDefKey eq defKey }
            .maxByOrNull { it[ProcessVersionTable.version] }
            ?.let(::toVersionRow)

    /** 定义清单（web 面——逻辑删除过滤 + source / category / status 可选筛选，id 升序稳定翻页） */
    fun listDefs(
        page: Int,
        size: Int,
        source: String?,
        categoryKey: String?,
        status: String?,
    ): Pair<List<ProcessDefRow>, Long> {
        val scope =
            ProcessDefTable
                .selectAll()
                .where { ProcessDefTable.deleted eq false }
        val filtered =
            listOfNotNull(
                source?.let { ProcessDefTable.assetSource eq it },
                categoryKey?.let { ProcessDefTable.categoryKey eq it },
                status?.let { ProcessDefTable.status eq it },
            ).fold(scope) { q, cond -> q.andWhere { cond } }
        val total = filtered.count()
        val rows =
            filtered
                .orderBy(ProcessDefTable.id to SortOrder.ASC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(ProcessDefRow::of)
        return rows to total
    }

    /** 版本清单（web 面——版本倒序，最新在前） */
    fun listVersions(defKey: String): List<ProcessVersionRow> =
        ProcessVersionTable
            .selectAll()
            .where { ProcessVersionTable.processDefKey eq defKey }
            .orderBy(ProcessVersionTable.version to SortOrder.DESC)
            .map(::toVersionRow)

    @Suppress("LongParameterList") // 列集插入面（同上）
    fun insertSnapshot(
        defKey: String,
        versionNo: Int,
        snapshot: JsonElement,
        references: JsonElement?,
        hash: String,
        at: OffsetDateTime,
    ) {
        ProcessPublishSnapshotTable.insert {
            it[processDefKey] = defKey
            it[processVersion] = versionNo
            it[ProcessPublishSnapshotTable.snapshotJson] = snapshot
            it[ProcessPublishSnapshotTable.referencesJson] = references
            it[ProcessPublishSnapshotTable.irHash] = hash
            it[createdAt] = at
        }
    }

    private fun toVersionRow(r: ResultRow): ProcessVersionRow =
        ProcessVersionRow(
            id = r[ProcessVersionTable.id].value,
            processDefKey = r[ProcessVersionTable.processDefKey],
            version = r[ProcessVersionTable.version],
            bpmnXml = r[ProcessVersionTable.bpmnXml],
            ir = KJson.default.decodeFromJsonElement(ProcessIr.serializer(), checkNotNull(r[ProcessVersionTable.irJson])),
            irSchemaVersion = r[ProcessVersionTable.irSchemaVersion],
            irHash = r[ProcessVersionTable.irHash],
            compilerVersion = r[ProcessVersionTable.compilerVersion],
            publishedAt = r[ProcessVersionTable.publishedAt],
        )
}
