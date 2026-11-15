package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.model.NodeBindingBlock
import dev.yidafu.kortex.design.api.model.NodeBindingView
import dev.yidafu.kortex.design.api.model.NodeDispatchStep
import dev.yidafu.kortex.design.api.model.NodeDispatchView
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormSource
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.flow.api.FlowFormAssetReadPort
import dev.yidafu.kortex.flow.api.NodeExtensionSnapshot
import dev.yidafu.kortex.flow.api.ProcessBlockModeRef
import dev.yidafu.kortex.flow.api.ProcessDefRef
import dev.yidafu.kortex.flow.api.ProcessNodeBindingRef
import dev.yidafu.kortex.flow.api.ProcessNodeDispatchRef
import dev.yidafu.kortex.flow.api.ProcessNodeRef
import dev.yidafu.kortex.runtime.api.PublishConfigView
import java.time.OffsetDateTime
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 写缝 fake 族（R15-3 服务单测共用——FlowFormAssetReadPort 契约级内存态：族全量替换 + CAS 计数 +
 * 定义就位三语义与 FlowWiring 桥同形；XML 级真身归 kortex-flow 自测 + app 桥 IT/E2E 承载，
 * 本 fake 只钉 design↔port 契约面）。
 */

/** 流程草稿内存态（绑定/分派族 + CAS 版本） */
internal class FakeDraft(
    val userTasks: List<ProcessNodeRef>,
    var versionNo: Long = 0L,
    var bindings: List<ProcessNodeBindingRef> = emptyList(),
    var dispatches: List<ProcessNodeDispatchRef> = emptyList(),
)

/** FlowFormAssetReadPort 契约 fake（merge = decode 载荷 + CAS + 版本 +1；ensure = 定义表三态；open 供缺臂变体覆写） */
open class FakeFlowFormPort : FlowFormAssetReadPort {
    internal val drafts = mutableMapOf<String, FakeDraft>()
    val defs = mutableMapOf<String, ProcessDefRef>()

    fun draft(
        defKey: String,
        userTasks: List<ProcessNodeRef>,
    ) {
        drafts[defKey] = FakeDraft(userTasks)
    }

    /** 草稿族直写（绕过 JSON 通道的内存预置——list 投影测试供源） */
    fun mergeForTest(
        defKey: String,
        bindings: List<ProcessNodeBindingRef> = emptyList(),
        dispatches: List<ProcessNodeDispatchRef> = emptyList(),
    ) {
        val existing = drafts.getValue(defKey)
        existing.bindings = bindings
        existing.dispatches = dispatches
    }

    override fun latestReleaseVersion(formKey: String): Int? = null

    override fun processDraftXml(processDefKey: String): String? = drafts[processDefKey]?.let { "<bpmn/>" }

    override fun processDraftVersionNo(processDefKey: String): Long? = drafts[processDefKey]?.versionNo

    override fun listUserTasks(processDefKey: String): List<ProcessNodeRef> = drafts[processDefKey]?.userTasks.orEmpty()

    override fun listNodeExtensions(processDefKey: String): NodeExtensionSnapshot? =
        drafts[processDefKey]?.let { NodeExtensionSnapshot(it.bindings, it.dispatches) }

    override fun mergeNodeExtensions(
        processDefKey: String,
        expectedDraftVersion: Long,
        formKey: String,
        formVersion: Int,
        bindingsJson: String,
        dispatchSpecsJson: String,
        actor: String,
        now: OffsetDateTime,
    ): Long {
        val draft =
            drafts[processDefKey]
                ?: throw KortexException(ErrorCodes.VALIDATION_FAILED, "流程草稿基座缺失：$processDefKey")
        if (draft.versionNo != expectedDraftVersion) {
            throw KortexException(ErrorCode(40980, "PROC_DRAFT_CONFLICT"), "草稿 CAS 失配（fake 契约复刻）")
        }
        draft.bindings =
            KJson.default
                .decodeFromString(ListSerializer(NodeBindingView.serializer()), bindingsJson)
                .map { view ->
                    ProcessNodeBindingRef(view.nodeKey, formKey, formVersion, view.blocks.map { ProcessBlockModeRef(it.blockKey, it.mode) })
                }
        draft.dispatches =
            KJson.default
                .decodeFromString(ListSerializer(DispatchDslSpec.serializer()), dispatchSpecsJson)
                .map { KJson.default.encodeToString(DispatchDslSpec.serializer(), it) }
                .map { json -> ProcessNodeDispatchRef(nodeKeyOf(json), json) }
        draft.versionNo += 1
        return draft.versionNo
    }

    override fun ensureDefinition(
        processDefKey: String,
        name: String?,
        createIfAbsent: Boolean,
        actor: String,
        now: OffsetDateTime,
    ): ProcessDefRef? =
        defs[processDefKey]
            ?: if (createIfAbsent) {
                val ref = ProcessDefRef(processDefKey, name ?: processDefKey, "EDITING", null)
                defs[processDefKey] = ref
                ref
            } else {
                null
            }

    /** specJson → nodeKey（fake 归一回读——DSL 载体 nodeKey 字段权威） */
    private fun nodeKeyOf(specJson: String): String = KJson.default.decodeFromString(DispatchDslSpec.serializer(), specJson).nodeKey
}

// ------------------------------------------------------------ 共享 fixture（R15-3 服务/校验单测共用；命名避让各文件 private 同名位）

/** 聚合源 fake（def/layout/group 三读——FlowFormAssetSource 替换缝） */
internal class FakeFlowAssetSource(
    private val defRow: FormDefRow?,
    private val layout: JsonElement = JsonObject(emptyMap()),
) : FlowFormAssetSource {
    override fun findDef(formKey: String): FormDefRow? = defRow

    override fun layoutOf(formKey: String): JsonElement = layout

    override fun tableGroupRows(formKey: String): List<FormTableGroupRow> = emptyList()
}

/** 流程表单 def 行（R15-3 单测口径——publishConfig.approvalKey 可配） */
internal fun defBnd(
    formKey: String = "ff_bnd",
    approvalKey: String? = "std-approval",
): FormDefRow =
    FormDefRow(
        id = 1L,
        formKey = formKey,
        name = "节点扩展单测表单",
        category = null,
        description = null,
        woTypeCode = "20100",
        status = FormStatus.DRAFT,
        currentVersion = 0,
        fieldsFinalized = false,
        deleted = false,
        source = FormSource.CUSTOM,
        versionNo = 0,
        createBy = "unit",
        createTime = NOW_BND,
        updateBy = "unit",
        updateTime = NOW_BND,
        publishConfig = PublishConfigView(approvalKey = approvalKey),
    )

internal val NOW_BND: OffsetDateTime = OffsetDateTime.parse("2026-11-15T00:00:00Z")

internal val JsonObjectEmpty: JsonObject = JsonObject(emptyMap())

/** 布局 blocks 段目录（已知块键集——保存形态校验/Check18 供源） */
internal fun blocksLayout(vararg blockKeys: String): JsonElement =
    buildJsonObject {
        put(
            "blocks",
            buildJsonArray {
                blockKeys.forEachIndexed { index, key ->
                    add(
                        buildJsonObject {
                            put("blockKey", key)
                            put("title", key)
                            put("sortNo", index)
                        },
                    )
                }
            },
        )
    }

internal fun processNodeBindingRefOf(
    nodeKey: String,
    vararg blocks: Pair<String, String>,
): ProcessNodeBindingRef =
    ProcessNodeBindingRef(
        nodeKey,
        "ff_bnd",
        0,
        blocks.map { ProcessBlockModeRef(it.first, it.second) },
    )

internal fun bindingViewOf(
    nodeKey: String,
    vararg blocks: Pair<String, String>,
): NodeBindingView =
    NodeBindingView(
        nodeKey = nodeKey,
        nodeType = "userTask",
        blocks = blocks.map { NodeBindingBlock(it.first, it.second) },
    )

internal fun dispatchViewOf(
    nodeKey: String,
    dispatcher: String = "PERSON",
) = NodeDispatchView(
    nodeKey = nodeKey,
    steps =
        listOf(
            NodeDispatchStep(
                dispatcher = dispatcher,
                op = "REPLACE",
                runIf = "ALWAYS",
                config = buildJsonObject { put("user", "a") },
            ),
        ),
    enabled = true,
)
