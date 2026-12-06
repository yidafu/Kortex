package dev.yidafu.kortex.flow.core.task

import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.api.FlowViewResolutionApi
import dev.yidafu.kortex.flow.api.SubmitView
import dev.yidafu.kortex.flow.api.TaskViewRef
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceSnapshot
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.runtime.api.DocumentRelApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/*
 * F5 任务面编排 + R12-a 节点视图解析默认实现（流程域核心设计 §2.14——表驱动默认实现归本域 task/；
 * 域间依赖全部经 kortex-api 契约接口：DocumentRelApi〔runtime.api 单据 rel 反查锚〕+
 * FlowFormDirectoryPort〔表单目录，app 装配桥 design 域〕；web 薄层随契约面批落）。
 */

/**
 * 节点视图解析默认实现（R12-a 起点 + R15-6 §10.2 换轨）：
 * - 视图源 = 单据钉版结构（结构版本随绑定来源走：联合发布 → release.formVersion；节点绑定行 →
 *   row.formVersion；存量 → rel.formVersion——快照隔离 §9.2）；
 * - 节点块绑定 = 三级降级链（§10.2「输入从绑定行换为 release + nodeKey」）：
 *   ① 实例头 release_id → 台账 nodeBindings 快照段（在途隔离：发布 v2 不扰在途 v1）
 *   ② `kx_node_binding` (defKey, processVersion, nodeKey) 行（无 release 的既有实例）
 *   ③ 发布版 IR 内嵌 kortex:formBinding（存量语义：绑定缺席 = 整表单展示退化只读）
 *   全臂落空 = 只读整表（displayBlocks 空 → editable 空，消费侧按 degraded 呈现，§6.4 不静默放开）；
 * - viewMode 词表（§10.4）：START = 全块全编辑（发起新单，不查绑定）/ HISTORY = 全块零编辑 /
 *   null 或未知 = TASK（任务语义，走降级链）；
 * - editablePaths / rowOperationFlags 由可编辑块展开生成（assignee 非空 = 可编辑三态之本人/候选态，
 *   空 = 只读态——一期二值口径，§2.14）。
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
        assignee: String?,
    ): SubmitView? = resolve(TaskViewRef(businessKey = businessKey, nodeKey = nodeKey, assignee = assignee))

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
        val structure = directory.structureOf(formKey, formVersion) ?: return null
        val displayBlocks =
            when (mode) {
                ViewMode.START, ViewMode.HISTORY -> structure.blocks
                ViewMode.TASK -> bound?.blocks?.map { it.blockKey }?.ifEmpty { structure.blocks } ?: structure.blocks
            }
        val editableBlocks =
            when (mode) {
                // 发起面 = 新单入口（当前版本结构全量开放——§10.4 START 不查绑定）
                ViewMode.START -> {
                    structure.blocks
                }

                ViewMode.HISTORY -> {
                    emptyList()
                }

                ViewMode.TASK -> {
                    if (ref.assignee == null) {
                        emptyList()
                    } else {
                        bound
                            ?.blocks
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
        )
    }

    /**
     * 节点块绑定降级链（§10.2 三臂）——臂命中即返（携该来源的结构版本）；
     * 全臂落空 = null（调用侧整表单展示退化，维持存量只读语义）。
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
