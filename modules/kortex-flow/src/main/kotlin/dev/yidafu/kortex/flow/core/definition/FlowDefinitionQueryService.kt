package dev.yidafu.kortex.flow.core.definition

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.core.task.MAX_PAGE_SIZE
import dev.yidafu.kortex.flow.domain.repository.ProcessDefRow
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessVersionRow
import java.time.OffsetDateTime

/*
 * 定义面读门面（读写各自成面）：清单翻页、定义详情、版本清单与单版本明细在此装配，
 * 协议层只留「词表窄化 + wire 投影」。三条口径写在门面内，不散到端点：
 *   1. 分页钳制（`page ≥ 1`、`size 1..MAX_PAGE_SIZE`）——越界入参不打到 SQL 层（负 OFFSET 与
 *      LIMIT 0 在 PG 上是语句错，不是空页）；响应回生效值，调用方知道自己拿到的是哪一页。
 *   2. 事务边界——一次读面请求一条事务；清单页的「行 + 最新已发布版本号」补列同处一条事务，
 *      翻页不再看到半新半旧的两段拼合（今天补列在第二条事务里）。
 *   3. 定义不存在的 40412 归门面——「没有这个定义」是领域事实，不该由端点各自判。
 */

/** 分页钳制口径与任务清单同（单源取 `MAX_PAGE_SIZE`）；返回生效值 */
internal fun clampPaging(
    page: Int,
    size: Int,
): Pair<Int, Int> = maxOf(page, 1) to size.coerceIn(1, MAX_PAGE_SIZE)

/** 清单查询（source / categoryKey / status 为可选等值筛选；缺省第 1 页每页 20） */
data class DefinitionListQuery(
    val source: String? = null,
    val categoryKey: String? = null,
    val status: String? = null,
    val page: Int = 1,
    val size: Int = 20,
)

/**
 * 清单行（定义行 + 最新已发布版本号——清单与状态变更回读的共同形状）。
 * 不含版本明细列：清单只报「最新是第几版」，明细随详情端点出，逐行解码 IR 的代价不进列表查询。
 */
data class DefinitionListItem(
    val defKey: String,
    val name: String,
    val description: String?,
    val categoryKey: String?,
    val source: String,
    val status: String,
    val latestVersion: Int?,
    val draftVersionNo: Long,
)

data class DefinitionListPage(
    val rows: List<DefinitionListItem>,
    val page: Int,
    val size: Int,
    val total: Long,
)

/** 定义详情（定义行 + 最新已发布版本的投影列；无已发布版本时三列整体不出数） */
data class DefinitionDetailView(
    val defKey: String,
    val name: String,
    val description: String?,
    val categoryKey: String?,
    val source: String,
    val status: String,
    val latestVersion: Int?,
    val latestIrHash: String?,
    val publishedAt: OffsetDateTime?,
)

/** 版本摘要行（IR 不进契约，摘要只带到哈希与编译器版本） */
data class DefinitionVersionSummary(
    val defKey: String,
    val version: Int,
    val irHash: String,
    val compilerVersion: String,
    val publishedAt: OffsetDateTime?,
)

data class DefinitionVersionPage(
    val rows: List<DefinitionVersionSummary>,
    val page: Int,
    val size: Int,
    val total: Long,
)

/** 单版本明细（BPMN 原文 + 哈希；快照引用是协议形状，由协议层拼） */
data class DefinitionVersionDetail(
    val defKey: String,
    val version: Int,
    val bpmnXml: String,
    val irHash: String,
    val compilerVersion: String,
    val publishedAt: OffsetDateTime?,
)

class FlowDefinitionQueryService(
    private val repo: ProcessDefinitionRepository,
    private val tx: TransactionExecutor,
) {
    /** 定义清单页（逻辑删除过滤 + 三可选筛选，id 升序稳定翻页；版本号逐定义补列 = 挂账的 N+1，见类注） */
    fun page(query: DefinitionListQuery = DefinitionListQuery()): DefinitionListPage {
        val (page, size) = clampPaging(query.page, query.size)
        return tx.inTransaction {
            val (rows, total) = repo.listDefs(page, size, query.source, query.categoryKey, query.status)
            DefinitionListPage(
                rows = rows.map { row -> row.toItem(repo.latestPublishedVersion(row.processDefKey)?.version) },
                page = page,
                size = size,
                total = total,
            )
        }
    }

    /** 单定义清单项（写面动作后的回读形状：定义行 + 最新已发布版本号） */
    fun item(defKey: String): DefinitionListItem =
        tx.inTransaction {
            requireDef(defKey).toItem(repo.latestPublishedVersion(defKey)?.version)
        }

    /** 定义详情（`latestVersion` / `latestIrHash` / `publishedAt` 同取自最新已发布版本行） */
    fun detail(defKey: String): DefinitionDetailView =
        tx.inTransaction {
            val def = requireDef(defKey)
            val latest = repo.latestPublishedVersion(defKey)
            DefinitionDetailView(
                defKey = def.processDefKey,
                name = def.name,
                description = def.description,
                categoryKey = def.categoryKey,
                source = def.source,
                status = def.status,
                latestVersion = latest?.version,
                latestIrHash = latest?.irHash,
                publishedAt = latest?.publishedAt,
            )
        }

    /** 版本清单（版本倒序，最新在前；切页在仓定序之后，total 报全集） */
    fun versions(
        defKey: String,
        page: Int = 1,
        size: Int = 20,
    ): DefinitionVersionPage =
        tx.inTransaction {
            val def = requireDef(defKey)
            projectVersions(def.processDefKey, repo.listVersions(def.processDefKey), page, size)
        }

    /** 单版本明细（定义或版本任一不存在都报 40412——文案分开，指认的是不同的缺失） */
    fun versionDetail(
        defKey: String,
        version: Int,
    ): DefinitionVersionDetail =
        tx.inTransaction {
            requireDef(defKey)
            val row =
                repo.findVersion(defKey, version)
                    ?: throw KortexException(FlowErrorCodes.DEF_NOT_FOUND, "定义版本不存在：$defKey#$version")
            DefinitionVersionDetail(defKey, row.version, row.bpmnXml, row.irHash, row.compilerVersion, row.publishedAt)
        }

    /** 纯投影（钳制 + 切页）——与仓解耦，翻页口径可单测钉死 */
    internal fun projectVersions(
        defKey: String,
        rows: List<ProcessVersionRow>,
        page: Int,
        size: Int,
    ): DefinitionVersionPage {
        val (p, s) = clampPaging(page, size)
        return DefinitionVersionPage(
            rows = rows.drop((p - 1) * s).take(s).map { it.toSummary(defKey) },
            page = p,
            size = s,
            total = rows.size.toLong(),
        )
    }

    private fun requireDef(defKey: String): ProcessDefRow =
        repo.findDef(defKey) ?: throw KortexException(FlowErrorCodes.DEF_NOT_FOUND, "定义不存在：$defKey")

    private fun ProcessDefRow.toItem(latestVersion: Int?) =
        DefinitionListItem(
            defKey = processDefKey,
            name = name,
            description = description,
            categoryKey = categoryKey,
            source = source,
            status = status,
            latestVersion = latestVersion,
            draftVersionNo = draftVersionNo,
        )

    private fun ProcessVersionRow.toSummary(defKey: String) =
        DefinitionVersionSummary(
            defKey = defKey,
            version = version,
            irHash = irHash,
            compilerVersion = compilerVersion,
            publishedAt = publishedAt,
        )
}
