package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.model.NodeDispatchSave
import dev.yidafu.kortex.design.api.model.NodeDispatchView
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.dispatch.api.DispatchDslStep
import dev.yidafu.kortex.dispatch.api.NodeDispatchDsl
import dev.yidafu.kortex.flow.api.FlowApiErrorCodes
import dev.yidafu.kortex.flow.api.FlowFormAssetReadPort
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 节点分派写/读服务（R15-3——流程表单设计核心设计 §7 + §12.1#8/#9）：
 * - 读（GET #8）：kortex:dispatch 扩展文本（DSL JSON 原文）→ DispatchDslSpec 解码（词表/形态校验
 *   单源 NodeDispatchDsl——design 与 dispatch 两域共用，禁双源）；坏条目跳过（写面已校验，防御臂）；
 * - 写（PUT #9）：全量替换 + 草稿 CAS（失配 40980 经端口透传）——保存档形态校验 42201 聚合前置
 *   （nodeKey ∈ userTask 集 + NodeDispatchDsl.validateSpec 保存档口径：compile = null 跳过编译臂、
 *   allowedVars = null 跳过变量越界臂——发布档 Check19 才注入），跨族保存携带 kortex:formBinding
 *   现态清单（ProcessDraftXml 族全量替换语义——另一族原文保留）。
 *
 * 投影载体 = DispatchDslSpec（kortex-api dispatch.api 单源 DSL 载体——NodeDispatchView wire 逐字段
 * 同构，web/mapper 收口线格式；ctx.nodeDispatchSpecs 即本载体直供 Check19）。
 */

@Service
class NodeDispatchService(
    private val bindings: NodeBindingService,
    private val assets: FlowFormAssetSource,
    private val audit: AuditRecorder,
    /** 流程域模块缺位（独立 design 运行面）= null：读恒空数组 / 写 50101 显式可辨 */
    @Autowired(required = false) private val flowAssets: FlowFormAssetReadPort?,
) {
    /** 节点分派草稿投影（40439 = formKey 查无；未绑流程 / 端口缺位 / 无草稿 = 空数组诚实降级） */
    @Transactional(readOnly = true)
    fun list(formKey: String): List<DispatchDslSpec> = listForProcess(requireFlowForm(assets, formKey).publishConfig.approvalKey)

    internal fun listForProcess(processKey: String?): List<DispatchDslSpec> {
        val defKey = processKey ?: return emptyList()
        val port = flowAssets ?: return emptyList()
        val snapshot = port.listNodeExtensions(defKey) ?: return emptyList()
        return snapshot.dispatchSpecs.mapNotNull { ref ->
            runCatching { KJson.default.decodeFromString(DispatchDslSpec.serializer(), ref.specJson) }.getOrNull()
        }
    }

    /**
     * 节点分派全量替换保存（40439 / 40412 未绑流程 / 50101 flow 缺位 / 40980 CAS / 42201 形态聚合；
     * 返回保存后投影）。mergeNodeExtensions 写通道携绑定族现态原文（另一族零扰动）。
     */
    @Transactional
    fun save(
        formKey: String,
        save: NodeDispatchSave,
    ): List<DispatchDslSpec> {
        val def = requireFlowForm(assets, formKey)
        val defKey =
            def.publishConfig.approvalKey
                ?: throw KortexException(FlowApiErrorCodes.PROCESS_DEF_NOT_FOUND, "表单未绑定流程定义（先经④创建/绑定流程）")
        val port =
            flowAssets
                ?: throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "流程域模块未装配——节点分派保存不可用")
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)

        val specs = save.nodes.map(::toSpec)
        val taskKeys = bindings.userTaskRefs(formKey).map { it.nodeKey }.toSet()
        val issues = shapeIssues(specs, taskKeys)
        if (issues.isNotEmpty()) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "节点分派保存校验未通过（${issues.size} 项）", issues)
        }

        val currentBindings = port.listNodeExtensions(defKey)?.bindings.orEmpty()
        port.mergeNodeExtensions(
            defKey,
            save.versionNo,
            formKey,
            def.currentVersion,
            NodeExtensionCodec.bindingsJson(currentBindings),
            KJson.default.encodeToString(ListSerializer(DispatchDslSpec.serializer()), specs),
            actor,
            now,
        )
        audit.record(
            AuditEntry(
                "FORM_NODE_DISPATCH_SAVE",
                formKey,
                actor,
                buildJsonObject {
                    put("nodes", specs.size)
                    put("processDefKey", defKey)
                },
            ),
        )
        return list(formKey)
    }

    // ------------------------------------------------------------ 内部装配

    /** wire NodeDispatchView → DSL 载体（逐字段同构投影——词表校验归 validateSpec 单源） */
    private fun toSpec(view: NodeDispatchView): DispatchDslSpec =
        DispatchDslSpec(
            nodeKey = view.nodeKey,
            steps =
                view.steps.map {
                    DispatchDslStep(dispatcher = it.dispatcher, op = it.op, runIf = it.runIf, config = it.config)
                },
            multiPersonStrategy = view.multiPersonStrategy,
            fallbackChain = view.fallbackChain,
            condition = view.condition,
            enabled = view.enabled,
        )

    /** 保存档形态聚检（nodeKey ∈ userTask 集 + validateSpec 七臂保存档——42201 聚合；config 臂 = 须为 object） */
    private fun shapeIssues(
        specs: List<DispatchDslSpec>,
        taskKeys: Set<String>,
    ): List<FieldIssue> =
        specs.flatMap { spec ->
            buildList {
                if (spec.nodeKey !in taskKeys) add(FieldIssue(spec.nodeKey, "节点不在流程草稿 userTask 集：${spec.nodeKey}"))
                // 保存档口径：compile = null（编译臂随发布 Check19 注入 QuickJS）/ allowedVars = null（变量越界臂同）
                NodeDispatchDsl.validateSpec(spec).forEach { add(FieldIssue(spec.nodeKey, it)) }
            }
        }
}
