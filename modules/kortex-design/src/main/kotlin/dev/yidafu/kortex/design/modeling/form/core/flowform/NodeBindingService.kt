package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.model.NodeBindingBlock
import dev.yidafu.kortex.design.api.model.NodeBindingSave
import dev.yidafu.kortex.design.api.model.NodeBindingView
import dev.yidafu.kortex.design.modeling.form.core.LayoutBlocks
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.flow.api.FlowApiErrorCodes
import dev.yidafu.kortex.flow.api.FlowFormAssetReadPort
import dev.yidafu.kortex.flow.api.ProcessBlockModeRef
import dev.yidafu.kortex.flow.api.ProcessNodeBindingRef
import dev.yidafu.kortex.flow.api.ProcessNodeDispatchRef
import dev.yidafu.kortex.flow.api.ProcessNodeRef
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 节点 × 块绑定写/读服务（R15-3——流程表单设计核心设计 §6 + §12.1#6/#7）：
 * - 读（GET #6）：草稿扩展投影 = kortex:formBinding 展开（flow 装配桥解析——design 零 XML 依赖），
 *   按 userTask 文档序对齐 nodeName；未绑流程 / flow 端口缺位 / 无草稿 = 空数组诚实降级；
 * - 写（PUT #7）：全量替换 + 草稿 CAS（versionNo = kx_process_def.draft_version_no，失配 40980
 *   经端口透传）——形态校验 42201 聚合前置（mode 封闭集 VIEW|EDIT / blockKey ∈ 当前块目录 /
 *   nodeKey ∈ 流程 userTask 集 / nodeKey 重复），跨族保存携带 kortex:dispatch 现态清单
 *   （ProcessDraftXml 族全量替换语义——另一族原文保留）。
 *
 * 载体口径：投影与保存载荷直接复用 wire NodeBindingView（跨域契约形——FlowWiring 桥 bindingsJson
 * 即 NodeBindingView JSON 序列，双源禁忌下不再造 core 镜像载体；DispatchDslSpec 同理）。
 */

/** 节点扩展族 JSON 编解码（跨族保存的现态承载——FlowWiring 桥 decode 形态单源对齐，禁漂移） */
internal object NodeExtensionCodec {
    /** 绑定族 → bridge bindingsJson（NodeBindingView JSON 序列——nodeType 恒 userTask） */
    fun bindingsJson(bindings: List<ProcessNodeBindingRef>): String =
        KJson.default.encodeToString(
            ListSerializer(NodeBindingView.serializer()),
            bindings.map { ref ->
                NodeBindingView(
                    nodeKey = ref.nodeKey,
                    nodeType = NODE_TYPE_USER_TASK,
                    blocks = ref.blocks.map { NodeBindingBlock(blockKey = it.blockKey, mode = it.mode) },
                )
            },
        )

    /** 分派族 → bridge dispatchSpecsJson（DispatchDslSpec JSON 序列——specJson 原文归一重编码，坏条目跳过） */
    fun dispatchSpecsJson(specs: List<ProcessNodeDispatchRef>): String =
        KJson.default.encodeToString(
            ListSerializer(DispatchDslSpec.serializer()),
            specs.mapNotNull { ref ->
                runCatching {
                    KJson.default.decodeFromString(DispatchDslSpec.serializer(), ref.specJson)
                }.getOrNull()
            },
        )
}

/** 块 × 模式词表（§6.1 两态封闭集——VIEW 只读展示 / EDIT 可编辑） */
val NODE_BINDING_MODES: Set<String> = setOf("VIEW", "EDIT")

/** 绑定投影节点类型恒值（草稿集锚 = BPMN userTask——网关/系统任务不绑块，§6.1） */
const val NODE_TYPE_USER_TASK = "userTask"

@Service
class NodeBindingService(
    private val assets: FlowFormAssetSource,
    private val audit: AuditRecorder,
    /** 流程域模块缺位（独立 design 运行面）= null：读恒空数组 / 写 50101 显式可辨 */
    @Autowired(required = false) private val flowAssets: FlowFormAssetReadPort?,
) {
    /**
     * 节点绑定草稿投影（40439 = formKey 查无；其余缺位族 = 空数组诚实降级——R15-1 口径）。
     * 草稿 userTask 全集并集投影（2026-11-27 矩阵死锁缺口修复）：未绑任务以空 blocks 出列——
     * 步⑤矩阵列源 = 本投影，只回已存行则新画流程永远开不出列（R15-6 E2E API 直写未暴露）；
     * 绑定语义判据 = blocks 非空（readiness ⑤ boundKeys / Check18 同口径），空行不洗真。
     */
    @Transactional(readOnly = true)
    fun list(formKey: String): List<NodeBindingView> = listForProcess(requireFlowForm(assets, formKey).publishConfig.approvalKey)

    internal fun listForProcess(processKey: String?): List<NodeBindingView> {
        val defKey = processKey ?: return emptyList()
        val port = flowAssets ?: return emptyList()
        val tasks = port.listUserTasks(defKey)
        if (tasks.isEmpty()) return emptyList()
        val nameByNode = tasks.associate { it.nodeKey to it.nodeName }
        // 草稿演进残留（绑定 nodeKey 已不在 userTask 集）= 读面跳过——写面 merge 前置校验拦截新写入
        val savedByNode =
            port
                .listNodeExtensions(defKey)
                ?.bindings
                ?.filter { it.nodeKey in nameByNode }
                ?.associateBy { it.nodeKey }
                .orEmpty()
        return tasks.map { task ->
            val row = savedByNode[task.nodeKey]
            NodeBindingView(
                nodeKey = task.nodeKey,
                nodeType = NODE_TYPE_USER_TASK,
                nodeName = task.nodeName,
                blocks =
                    row
                        ?.blocks
                        ?.map { NodeBindingBlock(blockKey = it.blockKey, mode = it.mode) }
                        .orEmpty(),
            )
        }
    }

    /** 流程草稿 userTask 序（④⑤⑥ readiness 与 #18 未绑臂判定锚；未绑流程 / 端口缺位 = 空集） */
    fun userTaskRefs(formKey: String): List<ProcessNodeRef> =
        userTaskRefsForProcess(requireFlowForm(assets, formKey).publishConfig.approvalKey)

    internal fun userTaskRefsForProcess(processKey: String?): List<ProcessNodeRef> {
        val defKey = processKey ?: return emptyList()
        val port = flowAssets ?: return emptyList()
        return port.listUserTasks(defKey)
    }

    /**
     * 节点绑定全量替换保存（40439 / 40412 未绑流程 / 50101 flow 缺位 / 40980 CAS / 42201 形态聚合；
     * 返回保存后投影）。mergeNodeExtensions 写通道携分派族现态原文（另一族零扰动）。
     */
    @Transactional
    fun save(
        formKey: String,
        save: NodeBindingSave,
    ): List<NodeBindingView> {
        val def = requireFlowForm(assets, formKey)
        val defKey = def.publishConfig.approvalKey ?: throw processNotLinkedError()
        val port = flowAssets ?: throw notAssembledError()
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)

        val taskKeys = port.listUserTasks(defKey).map { it.nodeKey }.toSet()
        val knownBlocks = LayoutBlocks.parse(assets.layoutOf(formKey)).map { it.blockKey }.toSet()
        val issues = shapeIssues(save.bindings, taskKeys, knownBlocks)
        if (issues.isNotEmpty()) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "节点绑定保存校验未通过（${issues.size} 项）", issues)
        }

        val currentDispatch = port.listNodeExtensions(defKey)?.dispatchSpecs.orEmpty()
        port.mergeNodeExtensions(
            defKey,
            save.versionNo,
            formKey,
            def.currentVersion,
            NodeExtensionCodec.bindingsJson(
                save.bindings.map { view ->
                    ProcessNodeBindingRef(
                        nodeKey = view.nodeKey,
                        formKey = formKey,
                        formVersion = def.currentVersion,
                        blocks = view.blocks.map { ProcessBlockModeRef(it.blockKey, it.mode) },
                    )
                },
            ),
            NodeExtensionCodec.dispatchSpecsJson(currentDispatch),
            actor,
            now,
        )
        audit.record(
            AuditEntry(
                "FORM_NODE_BINDING_SAVE",
                formKey,
                actor,
                buildJsonObject {
                    put("nodes", save.bindings.size)
                    put("processDefKey", defKey)
                },
            ),
        )
        return list(formKey)
    }

    // ------------------------------------------------------------ 内部装配

    /** 形态聚检（mode 词表 / 块目录 / userTask 集 / nodeKey 重复——42201 聚合；空 blocks 放行归 #18 发布闸） */
    private fun shapeIssues(
        bindings: List<NodeBindingView>,
        taskKeys: Set<String>,
        knownBlocks: Set<String>,
    ): List<FieldIssue> {
        val issues = mutableListOf<FieldIssue>()
        val seen = HashSet<String>()
        for (binding in bindings) {
            if (!seen.add(binding.nodeKey)) issues += FieldIssue(binding.nodeKey, "节点绑定重复：${binding.nodeKey}")
            if (binding.nodeKey !in taskKeys) issues += FieldIssue(binding.nodeKey, "节点不在流程草稿 userTask 集：${binding.nodeKey}")
            for (block in binding.blocks) {
                if (block.mode !in NODE_BINDING_MODES) {
                    issues += FieldIssue(binding.nodeKey, "模式非法（VIEW/EDIT 封闭集）：${binding.nodeKey} × ${block.blockKey} = ${block.mode}")
                }
                if (block.blockKey !in knownBlocks) {
                    issues += FieldIssue(binding.nodeKey, "块不在块目录：${binding.nodeKey} → ${block.blockKey}")
                }
            }
        }
        return issues
    }

    /**
     * 未绑流程写拒绝（40412——先经 PUT /flow-forms/{formKey}/process 绑定；返回异常形态——
     * `?: throw` 调用点直抛，避开 `?: Nothing 函数` 编译的 KotlinNothingValueException 不可覆盖合成臂
     * 〔流程域内核批同款教训〕）。
     */
    private fun processNotLinkedError(): KortexException = KortexException(FlowApiErrorCodes.PROCESS_DEF_NOT_FOUND, "表单未绑定流程定义（先经④创建/绑定流程）")

    /** flow 装配缺位写拒绝（50101——独立 design 运行面诚实可辨，非静默失败；返回异常形态同上注） */
    private fun notAssembledError(): KortexException = KortexException(ErrorCodes.NOT_IMPLEMENTED, "流程域模块未装配——节点绑定保存不可用")
}
