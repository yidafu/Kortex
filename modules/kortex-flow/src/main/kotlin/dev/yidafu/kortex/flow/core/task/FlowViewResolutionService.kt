package dev.yidafu.kortex.flow.core.task

import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.api.FlowViewResolutionApi
import dev.yidafu.kortex.flow.api.SubmitView
import dev.yidafu.kortex.flow.api.TaskViewRef
import dev.yidafu.kortex.flow.api.ViewBaseline
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceSnapshot
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.runtime.api.DocumentRelApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/*
 * F5 任务面编排 + R12-a 节点视图解析默认实现（表驱动默认实现归本域 task/；
 * 域间依赖全部经 kortex-api 契约接口：DocumentRelApi〔runtime.api 单据 rel 反查锚〕+
 * FlowFormDirectoryPort〔表单目录，app 装配桥 design 域〕；web 薄层随契约面批落）。
 */

/**
 * 节点视图解析默认实现（R12-a 起点 + R15-6 换轨）：
 * - 视图源 = 单据钉版结构（结构版本随绑定来源走：联合发布 → release.formVersion；节点绑定行 →
 *   row.formVersion；存量 → rel.formVersion——快照隔离）；
 * - 节点块绑定 = 三级降级链（输入从绑定行换为 release + nodeKey）：
 *   ① 实例头 release_id → 台账 nodeBindings 快照段（在途隔离：发布 v2 不扰在途 v1）
 *   ② `kx_node_binding` (defKey, processVersion, nodeKey) 行（无 release 的既有实例）
 *   ③ 发布版 IR 内嵌 kortex:formBinding（存量语义：绑定缺席 = 整表单展示退化只读）
 *   全臂落空 = 只读整表 + baseline=UNBOUND（合法存量形态，消费侧按档回落）；
 *   结构版本行查无 = 空集 + baseline=UNRESOLVABLE（数据异常，不冒充「整表单展示」也不放开写入）；
 * - viewMode 词表：START = 全块全编辑（发起新单，不查绑定）/ HISTORY = 全块零编辑 /
 *   null 或未知 = TASK（任务语义，走降级链）；
 * - editablePaths / rowOperationFlags 由可编辑块展开生成（actor 非空 = 可编辑三态之本人/候选态，
 *   空 = 只读态——一期二值口径，见 TaskViewRef.actor）。
 */
class FlowViewResolutionService(
    private val store: ExecutionStore,
    private val relApi: DocumentRelApi,
    private val directory: FlowFormDirectoryPort,
    private val releases: FlowFormReleaseRepository,
) : FlowViewResolutionApi {
    override fun resolve(
        businessKey: String,
        nodeKey: String,
        actor: String?,
    ): SubmitView? = resolve(TaskViewRef(businessKey = businessKey, nodeKey = nodeKey, actor = actor))

    override fun resolve(ref: TaskViewRef): SubmitView? {
        val rel = relApi.relOf(ref.businessKey) ?: return null
        val snapshot = store.loadInstance(ref.businessKey)
        val mode = modeOf(ref.viewMode)
        val nodeKey = ref.nodeKey ?: nodeKeyOfTask(snapshot, ref.taskId)
        val bound =
            if (mode == ViewMode.TASK && nodeKey != null) {
                boundOf(snapshot, rel.formKey, rel.formVersion, nodeKey)
            } else {
                null
            }
        val formKey = bound?.formKey ?: rel.formKey
        val formVersion = bound?.formVersion ?: rel.formVersion
        val structure =
            directory.structureOf(formKey, formVersion)
                ?: // 已发布版本的结构行不可变且永久在场——查无 = 数据异常。异常不冒充「整表单展示」：
                // 块集与字段集一律空（呈现面靠 baseline 保住原样，写入面靠 baseline 收紧），
                // 不把「查不到结构」偷换成「全量可编辑」。
                return SubmitView(
                    formKey = formKey,
                    formVersion = formVersion,
                    baseline = ViewBaseline.UNRESOLVABLE,
                )
        // 可用块集判据：臂给出**非空**块集才算有绑定基线。绑定行 / manifest 命中但块载体缺失、
        // 非数组、空数组 = 没给出可用块，与未命中同档（UNBOUND）——呈现走结构目录兜底、可编辑零，
        // 但档位如实标注：消费侧不再把「无从判定」当成「绑定说了要这些块」。
        val boundBlocks = bound?.blocks?.takeIf { it.isNotEmpty() }
        val displayBlocks =
            when (mode) {
                ViewMode.START, ViewMode.HISTORY -> structure.blocks
                ViewMode.TASK -> boundBlocks?.map { it.blockKey } ?: structure.blocks
            }
        val editableBlocks =
            when (mode) {
                // 发起面 = 新单入口（当前版本结构全量开放——START 不查绑定）
                ViewMode.START -> {
                    structure.blocks
                }

                ViewMode.HISTORY -> {
                    emptyList()
                }

                ViewMode.TASK -> {
                    if (ref.actor == null) {
                        emptyList()
                    } else {
                        boundBlocks
                            ?.filter { it.editable }
                            ?.map { it.blockKey }
                            .orEmpty()
                    }
                }
            }
        return SubmitView(
            formKey = formKey,
            formVersion = formVersion,
            displayFieldKeys = displayBlocks.flatMap { structure.fieldsByBlock[it].orEmpty() },
            editableFieldKeys = editableBlocks.flatMap { structure.fieldsByBlock[it].orEmpty() },
            // rowOperationFlags 由可编辑块内子表行操作展开——一期空集（子表行操作随二期块×行操作词表）
            rowOperationFlags = emptyList(),
            displayBlocks = displayBlocks,
            editableBlocks = editableBlocks,
            // 档位显式化：TASK 且无可用块集（三臂全空 / 块载体不可用）= 无绑定基线（存量实例 /
            // 独立表单——合法形态，呈现整表单、零可编辑）；START / HISTORY 与命中绑定同为常态
            baseline =
                if (mode == ViewMode.TASK && boundBlocks == null) {
                    ViewBaseline.UNBOUND
                } else {
                    ViewBaseline.BOUND
                },
        )
    }

    /**
     * 节点块绑定降级链——臂命中即返（携该来源的结构版本）；全臂落空 = null。
     * 命中臂的块集仍可能为空（块列缺失 / 非数组 / 空数组）——调用侧按「空集 = 无可用基线」判档。
     */
    private fun boundOf(
        snapshot: InstanceSnapshot?,
        fallbackFormKey: String,
        fallbackFormVersion: Int,
        nodeKey: String,
    ): Bound? {
        // ① 联合发布快照钉版（在途隔离权威臂——manifest nodeBindings 段为发布期拷贝；该节点无绑定则续臂）
        val release = snapshot?.releaseId?.let(releases::findByReleaseId)
        if (release != null) {
            val blocks = manifestBlocksOf(release.nodeBindings, nodeKey)
            if (blocks.isNotEmpty()) return Bound(release.formKey, release.formVersion, blocks)
        }
        // ② 节点绑定行（(defKey, processVersion, nodeKey) UK——无 release 的既有实例；blocks 列直存
        //    块数组 `[{blockKey, mode}]`，与台账 manifest 的节点包裹形态不同层）
        val row = snapshot?.let { releases.findNodeBinding(it.defKey, it.version, nodeKey) }
        if (row != null) return Bound(row.formKey, row.formVersion, blockArrayOf(row.blocks as? JsonArray))
        // ③ 发布版 IR 内嵌扩展（存量语义：绑定缺席 = 整表单展示退化，editable 空）
        val irBinding = snapshot?.ir?.node(nodeKey)?.formBinding ?: return null
        return Bound(
            fallbackFormKey,
            fallbackFormVersion,
            irBinding.blocks.map { BlockRef(it.blockKey, it.editable) },
        )
    }

    /** taskId → nodeKey（任务行反查；查无 = null——TASK 语义缺节点则退化只读整表） */
    private fun nodeKeyOfTask(
        snapshot: InstanceSnapshot?,
        taskId: Long?,
    ): String? = taskId?.let { id -> snapshot?.tasks?.firstOrNull { it.id == id }?.nodeKey }

    /**
     * 台账 manifest 块集解析（`[{nodeKey, blocks:[{blockKey, mode}]}]` 节点包裹数组，按 nodeKey 筛段）。
     * 形态不合法元素跳过（历史脏数据零崩——空集回落下一臂）。
     */
    private fun manifestBlocksOf(
        raw: JsonElement,
        nodeKey: String,
    ): List<BlockRef> =
        (raw as? JsonArray)
            .orEmpty()
            .mapNotNull { it as? JsonObject } // 非对象元素跳过（脏数据零崩）
            .filter { it["nodeKey"]?.jsonPrimitive?.content == nodeKey }
            .flatMap { node -> blockArrayOf(node["blocks"] as? JsonArray) }

    /** 块数组解析（`[{blockKey, mode}]`——manifest 段与绑定行 blocks 列同形；mode = EDIT 即可编辑） */
    private fun blockArrayOf(array: JsonArray?): List<BlockRef> =
        array
            ?.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val key = obj["blockKey"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                BlockRef(key, obj["mode"]?.jsonPrimitive?.content == MODE_EDIT)
            }.orEmpty()

    private fun modeOf(raw: String?): ViewMode =
        when (raw) {
            VIEW_START -> ViewMode.START
            VIEW_HISTORY -> ViewMode.HISTORY
            else -> ViewMode.TASK
        }

    /** 块引用（blockKey × 可编辑——manifest mode / IR editable 双源归一） */
    private data class BlockRef(
        val blockKey: String,
        val editable: Boolean,
    )

    /** 绑定命中产物（块集 + 结构版本——快照隔离：结构按该来源版本取） */
    private data class Bound(
        val formKey: String,
        val formVersion: Int,
        val blocks: List<BlockRef>,
    )

    private enum class ViewMode { START, TASK, HISTORY }

    private companion object {
        const val VIEW_START = "START"
        const val VIEW_HISTORY = "HISTORY"
        const val MODE_EDIT = "EDIT"
    }
}
