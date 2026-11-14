package dev.yidafu.kortex.flow.core.task

import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.api.FlowViewResolutionApi
import dev.yidafu.kortex.flow.api.SubmitView
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.runtime.api.DocumentRelApi

/*
 * F5 任务面编排 + R12-a 节点视图解析默认实现（流程域核心设计 §2.14——表驱动默认实现归本域 task/；
 * 域间依赖全部经 kortex-api 契约接口：DocumentRelApi〔runtime.api 单据 rel 反查锚〕+
 * FlowFormDirectoryPort〔表单目录，app 装配桥 design 域〕；web 薄层随契约面批落）。
 */

/**
 * 节点视图解析默认实现（R12-a——绑定行块集合 + 任务上下文 → SubmitView）：
 * - 视图源 = 单据钉版快照（businessKey → rel.formKey/formVersion → 版本结构：块目录 + 块→字段归属）；
 * - 节点块绑定 = 发布版 IR formBinding.blocks（执行树装载单源）；绑定缺席 = 整表单展示退化；
 * - editablePaths / rowOperationFlags 由可编辑块展开生成（assignee 非空 = 可编辑三态之本人/候选态，
 *   空 = 只读态——一期二值口径，§2.14）。
 */
class FlowViewResolutionService(
    private val store: ExecutionStore,
    private val relApi: DocumentRelApi,
    private val directory: FlowFormDirectoryPort,
) : FlowViewResolutionApi {
    override fun resolve(
        businessKey: String,
        nodeKey: String,
        assignee: String?,
    ): SubmitView? {
        val rel = relApi.relOf(businessKey) ?: return null
        val structure = directory.structureOf(rel.formKey, rel.formVersion) ?: return null
        val binding =
            store
                .loadInstance(businessKey)
                ?.ir
                ?.node(nodeKey)
                ?.formBinding
        val displayBlocks =
            binding
                ?.blocks
                ?.map { it.blockKey }
                ?.ifEmpty { structure.blocks }
                ?: structure.blocks
        val editableBlocks =
            if (assignee == null) {
                emptyList()
            } else {
                binding
                    ?.blocks
                    ?.filter { it.editable }
                    ?.map { it.blockKey }
                    .orEmpty()
            }
        val editableKeys = editableBlocks.flatMap { structure.fieldsByBlock[it].orEmpty() }
        return SubmitView(
            formKey = rel.formKey,
            formVersion = rel.formVersion,
            displayFieldKeys = displayBlocks.flatMap { structure.fieldsByBlock[it].orEmpty() },
            editableFieldKeys = editableKeys,
            // rowOperationFlags 由可编辑块内子表行操作展开——一期空集（子表行操作随二期块×行操作词表）
            rowOperationFlags = emptyList(),
        )
    }
}
