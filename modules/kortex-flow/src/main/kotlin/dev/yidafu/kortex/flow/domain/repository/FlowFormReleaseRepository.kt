package dev.yidafu.kortex.flow.domain.repository

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.flow.api.NodeRuleRef
import dev.yidafu.kortex.flow.domain.table.FlowFormReleaseTable
import dev.yidafu.kortex.flow.domain.table.NodeBindingTable
import java.time.OffsetDateTime
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert
import org.springframework.stereotype.Component

/*
 * 流程表单 R15 仓（kx_flow_form_release / kx_node_binding——R15-1 只读投影 + R15-4 写面落位）。
 * INSERT-only 台账零逻辑删位（§9.1 不可变）；仓不发起新事务，事务边界在 core 服务层（平台定式）。
 */

/** release 行载体（INSERT-only 台账读投影——manifest jsonb 五段 + 指针三件 + 审计三尾） */
data class FlowFormReleaseRow(
    val releaseId: String,
    val formKey: String,
    val processDefKey: String,
    val releaseVersion: Int,
    val formVersion: Int,
    val processVersion: Int,
    val tableVersions: Map<String, Int>,
    val tableGroup: JsonElement,
    val blocks: JsonElement,
    val nodeBindings: JsonElement,
    val dispatchRefs: JsonElement,
    val irHash: String,
    val manifestHash: String,
    val idempotencyKey: String?,
    val publishedBy: String,
    val publishedAt: OffsetDateTime,
    val woDispatchRef: NodeRuleRef? = null,
)

/** 节点绑定行载体（kx_node_binding——R15-6 视图解析第二臂；blocks = `[{blockKey, mode}]` 原文） */
data class NodeBindingRow(
    val nodeKey: String,
    val formKey: String,
    val formVersion: Int,
    val blocks: JsonElement,
)

@Component
class FlowFormReleaseRepository {
    /**
     * 节点绑定行读（R15-6 §10.2 降级链第二臂——(processDefKey, processVersion, nodeKey) UK 单行；
     * 查无 = null 续下一臂）。[NodeBindingRow.blocks] = `[{blockKey, mode}]` JSON 数组原文。
     */
    fun findNodeBinding(
        processDefKey: String,
        processVersion: Int,
        nodeKey: String,
    ): NodeBindingRow? =
        NodeBindingTable
            .selectAll()
            .where {
                (NodeBindingTable.processDefKey eq processDefKey) and
                    (NodeBindingTable.processVersion eq processVersion) and
                    (NodeBindingTable.nodeKey eq nodeKey)
            }.firstOrNull()
            ?.let { r ->
                NodeBindingRow(
                    nodeKey = r[NodeBindingTable.nodeKey],
                    formKey = r[NodeBindingTable.formKey],
                    formVersion = r[NodeBindingTable.formVersion],
                    blocks = r[NodeBindingTable.blocks],
                )
            }

    /** 最新发布版本号（INSERT-only 台账 latest = max(release_version)——§8.3；无发布 = null） */
    fun latestReleaseVersion(formKey: String): Int? =
        FlowFormReleaseTable
            .select(FlowFormReleaseTable.releaseVersion)
            .where { FlowFormReleaseTable.formKey eq formKey }
            .maxOfOrNull { it[FlowFormReleaseTable.releaseVersion] }

    /** 表单 → 最近绑定流程键（INSERT-only 台账最新行 processDefKey——校验臂 resolve 源；无发布 = null） */
    fun latestProcessDefKey(formKey: String): String? =
        FlowFormReleaseTable
            .select(FlowFormReleaseTable.processDefKey)
            .where { FlowFormReleaseTable.formKey eq formKey }
            .orderBy(FlowFormReleaseTable.releaseVersion to SortOrder.DESC)
            .limit(1)
            .firstOrNull()
            ?.get(FlowFormReleaseTable.processDefKey)

    /** 幂等回放读（§8.2 同键回放首结果——idempotency_key UK；查无 = null 首发通道） */
    fun findByIdempotencyKey(idempotencyKey: String): FlowFormReleaseRow? =
        FlowFormReleaseTable
            .selectAll()
            .where { FlowFormReleaseTable.idempotencyKey eq idempotencyKey }
            .firstOrNull()
            ?.let(::of)

    /** 快照详情读（§12.1#13——查无 = null 消费方 40440 收口） */
    fun findByVersion(
        formKey: String,
        releaseVersion: Int,
    ): FlowFormReleaseRow? =
        FlowFormReleaseTable
            .selectAll()
            .where { (FlowFormReleaseTable.formKey eq formKey) and (FlowFormReleaseTable.releaseVersion eq releaseVersion) }
            .firstOrNull()
            ?.let(::of)

    /**
     * 钉版解析读（R15-6 §9.2——(formKey, processDefKey) 组合的最新台账行；发起入口写 kx_flow_execution
     * .release_id 的唯一取值源）。按组合查而非「formKey 最新行」再比 defKey——换绑流程后排他，避免新单
     * 错钉旧组合。查无 = null（无联合发布基线：独立表单 / 纯审批流程合法形态，不 fail-fast）。
     */
    fun findLatestByFormAndProcess(
        formKey: String,
        processDefKey: String,
    ): FlowFormReleaseRow? =
        FlowFormReleaseTable
            .selectAll()
            .where {
                (FlowFormReleaseTable.formKey eq formKey) and (FlowFormReleaseTable.processDefKey eq processDefKey)
            }.orderBy(FlowFormReleaseTable.releaseVersion to SortOrder.DESC)
            .limit(1)
            .firstOrNull()
            ?.let(::of)

    /** 按发布 ID 读（R15-6 §10.2——实例头钉版 release_id 反查台账行，视图解析首选臂） */
    fun findByReleaseId(releaseId: String): FlowFormReleaseRow? =
        FlowFormReleaseTable
            .selectAll()
            .where { FlowFormReleaseTable.releaseId eq releaseId }
            .firstOrNull()
            ?.let(::of)

    /** 新单钉版：先选匹配的最新行，再判断有无规则。清除配置的新行会屏蔽旧配置。 */
    fun findWorkOrderReleaseId(
        formKey: String,
        processDefKey: String,
        formVersion: Int,
    ): String? =
        FlowFormReleaseTable
            .select(FlowFormReleaseTable.releaseId, FlowFormReleaseTable.woDispatchRef)
            .where {
                (FlowFormReleaseTable.formKey eq formKey) and
                    (FlowFormReleaseTable.processDefKey eq processDefKey) and
                    (FlowFormReleaseTable.formVersion eq formVersion)
            }.orderBy(FlowFormReleaseTable.releaseVersion to SortOrder.DESC)
            .limit(1)
            .firstOrNull()
            ?.takeIf { it[FlowFormReleaseTable.woDispatchRef] != null }
            ?.get(FlowFormReleaseTable.releaseId)

    fun findWorkOrderRef(releaseId: String): NodeRuleRef? =
        FlowFormReleaseTable
            .select(FlowFormReleaseTable.woDispatchRef)
            .where { FlowFormReleaseTable.releaseId eq releaseId }
            .firstOrNull()
            ?.get(FlowFormReleaseTable.woDispatchRef)

    /** 发布历史分页（release_version 倒序——最新在前；行数 = 台账全量） */
    fun listPage(
        formKey: String,
        page: Int,
        size: Int,
    ): Pair<List<FlowFormReleaseRow>, Long> {
        val scope = FlowFormReleaseTable.selectAll().where { FlowFormReleaseTable.formKey eq formKey }
        val total = scope.count()
        val rows =
            scope
                .orderBy(FlowFormReleaseTable.releaseVersion to SortOrder.DESC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(::of)
        return rows to total
    }

    /** 台账插行（单事务内唯一写入口；UK (form_key, release_version) 兜底并发——23505 调用面收口 40981） */
    fun insertRelease(row: FlowFormReleaseRow) {
        FlowFormReleaseTable.insert {
            it[releaseId] = row.releaseId
            it[FlowFormReleaseTable.formKey] = row.formKey
            it[processDefKey] = row.processDefKey
            it[releaseVersion] = row.releaseVersion
            it[formVersion] = row.formVersion
            it[processVersion] = row.processVersion
            it[tableVersions] =
                KJson.default.encodeToJsonElement(
                    MapSerializer(String.serializer(), Int.serializer()),
                    row.tableVersions,
                )
            it[tableGroup] = row.tableGroup
            it[blocks] = row.blocks
            it[nodeBindings] = row.nodeBindings
            it[dispatchRefs] = row.dispatchRefs
            it[woDispatchRef] = row.woDispatchRef
            it[irHash] = row.irHash
            it[manifestHash] = row.manifestHash
            it[idempotencyKey] = row.idempotencyKey
            it[publishedBy] = row.publishedBy
            it[publishedAt] = row.publishedAt
        }
    }

    /**
     * 节点绑定行 upsert（§8.2 幂等——UK (process_def_key, process_version, node_key) 同版本重发幂等；
     * blocks = `[{blockKey, mode}]` JSON 数组原文）
     */
    @Suppress("LongParameterList") // 列集插入面（Exposed 列位直映——收参数对象只加解包噪音，ProcessDefinitionRepository 同款口径）
    fun upsertNodeBinding(
        processDefKey: String,
        processVersion: Int,
        nodeKey: String,
        formKey: String,
        formVersion: Int,
        blocks: JsonElement,
        at: OffsetDateTime,
    ) {
        NodeBindingTable.upsert(
            NodeBindingTable.processDefKey,
            NodeBindingTable.processVersion,
            NodeBindingTable.nodeKey,
        ) {
            it[NodeBindingTable.processDefKey] = processDefKey
            it[NodeBindingTable.processVersion] = processVersion
            it[NodeBindingTable.nodeKey] = nodeKey
            it[NodeBindingTable.formKey] = formKey
            it[NodeBindingTable.formVersion] = formVersion
            it[NodeBindingTable.blocks] = blocks
            it[createdAt] = at
        }
    }

    private fun of(r: ResultRow): FlowFormReleaseRow =
        FlowFormReleaseRow(
            releaseId = r[FlowFormReleaseTable.releaseId],
            formKey = r[FlowFormReleaseTable.formKey],
            processDefKey = r[FlowFormReleaseTable.processDefKey],
            releaseVersion = r[FlowFormReleaseTable.releaseVersion],
            formVersion = r[FlowFormReleaseTable.formVersion],
            processVersion = r[FlowFormReleaseTable.processVersion],
            tableVersions =
                (r[FlowFormReleaseTable.tableVersions] as? JsonObject)
                    ?.jsonObject
                    ?.mapValues { it.value.jsonPrimitive.int }
                    .orEmpty(),
            tableGroup = r[FlowFormReleaseTable.tableGroup],
            blocks = r[FlowFormReleaseTable.blocks],
            nodeBindings = r[FlowFormReleaseTable.nodeBindings],
            dispatchRefs = r[FlowFormReleaseTable.dispatchRefs],
            woDispatchRef = r[FlowFormReleaseTable.woDispatchRef],
            irHash = r[FlowFormReleaseTable.irHash],
            manifestHash = r[FlowFormReleaseTable.manifestHash],
            idempotencyKey = r[FlowFormReleaseTable.idempotencyKey],
            publishedBy = r[FlowFormReleaseTable.publishedBy],
            publishedAt = r[FlowFormReleaseTable.publishedAt],
        )
}
