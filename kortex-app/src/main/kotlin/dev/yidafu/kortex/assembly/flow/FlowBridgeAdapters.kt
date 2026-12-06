package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.model.NodeBindingView
import dev.yidafu.kortex.design.modeling.form.core.snapshot.FieldNode
import dev.yidafu.kortex.design.modeling.form.core.snapshot.FormSnapshot
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotAssembler
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.flow.api.FlowFormAssetReadPort
import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.api.FormDirectoryRef
import dev.yidafu.kortex.flow.api.FormVersionStructure
import dev.yidafu.kortex.flow.api.NodeExtensionSnapshot
import dev.yidafu.kortex.flow.api.ProcessBlockModeRef
import dev.yidafu.kortex.flow.api.ProcessDefRef
import dev.yidafu.kortex.flow.api.ProcessNodeBindingRef
import dev.yidafu.kortex.flow.api.ProcessNodeDispatchRef
import dev.yidafu.kortex.flow.api.ProcessNodeRef
import dev.yidafu.kortex.flow.core.definition.DraftBindingPayload
import dev.yidafu.kortex.flow.core.definition.ProcessDraftService
import dev.yidafu.kortex.flow.core.definition.ProcessDraftXml
import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.kernel.ports.AssignmentPort
import dev.yidafu.kortex.flow.core.kernel.ports.ConditionEvaluatorPort
import dev.yidafu.kortex.flow.core.kernel.ports.RowIdSequence
import dev.yidafu.kortex.flow.core.kernel.ports.SnapshotProjectionPort
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.FormDataVersionRepository
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptLimits
import java.time.OffsetDateTime
import javax.sql.DataSource
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.slf4j.LoggerFactory

/*
 * 流程域装配桥接/适配器族（2026-12-06 行数预算拆分批自 FlowWiring.kt 出文件——装配 @Bean 群与
 * 防腐桥类分离；同包移动，FlowWiring 同包直呼零涟漪）。
 */
/** 序号源（kx_flow_row_seq——执行态四表行 id 单源；Exposed 事务连接内取值，零额外连接占用） */
class DbSequenceRowIdSequence(
    // DI 位保留（行 id 序列源与连接池同源——后续时钟/序列策略注入点）；本体走事务当前连接
    @Suppress("UnusedPrivateProperty", "UNUSED_PARAMETER") private val dataSource: DataSource,
) : RowIdSequence {
    override fun next(): Long {
        var id = 0L
        TransactionManager.current().exec("SELECT nextval('kx_flow_row_seq')") { rs ->
            rs.next()
            id = rs.getLong(1)
        }
        return id
    }
}

/**
 * 表单目录桥（V2 跨域校验 + formVersion 回填 + R12-a 视图结构源——design 域仓储直查，
 * 域间零编译依赖经 flow.api 端口）。
 */
class FlowFormDirectoryBridge(
    private val defRepo: FormDefRepository,
    private val versionRepo: FormVersionRepository,
) : FlowFormDirectoryPort {
    override fun resolve(formKey: String): FormDirectoryRef? {
        val def = defRepo.findByKey(formKey) ?: return null
        val published = def.status == FormStatus.PUBLISHED && def.currentVersion > 0
        val snapshot = if (published) snapshotOf(formKey, def.currentVersion) else null
        return FormDirectoryRef(
            formKey = formKey,
            publishedVersion = if (published) def.currentVersion else null,
            disabled = def.status == FormStatus.DISABLED,
            blocks = snapshot?.blocks?.map { it.blockKey }.orEmpty(),
            tableVersions = snapshot?.tableVersions.orEmpty(),
        )
    }

    override fun blocksOf(
        formKey: String,
        version: Int,
    ): List<String>? = snapshotOf(formKey, version)?.blocks?.map { it.blockKey }

    override fun structureOf(
        formKey: String,
        version: Int,
    ): FormVersionStructure? {
        val snapshot = snapshotOf(formKey, version) ?: return null
        val fields = FieldNode.flatten(snapshot.fields)
        val byBlock =
            snapshot.blocks.associate { block ->
                block.blockKey to fields.filter { it.groupName == block.blockKey }.map { it.fieldKey }
            }
        return FormVersionStructure(
            blocks = snapshot.blocks.map { it.blockKey },
            fieldsByBlock = byBlock,
        )
    }

    private fun snapshotOf(
        formKey: String,
        version: Int,
    ): FormSnapshot? =
        versionRepo.findByVersion(formKey, version)?.let { row ->
            runCatching {
                KJson.default.decodeFromJsonElement(
                    FormSnapshot.serializer(),
                    SnapshotAssembler.parse(row.snapshot).json,
                )
            }.getOrNull()
        }
}

/** FL8 求值投影桥（表单数据版本快照字段面——businessKey → 最新 docVersion payload 树） */
class FlowSnapshotProjectionBridge(
    private val dataVersionRepo: FormDataVersionRepository,
) : SnapshotProjectionPort {
    override fun project(businessKey: String): JsonObject? =
        dataVersionRepo
            .listByBusinessKey(businessKey)
            .maxByOrNull { it.docVersion }
            ?.payload as? JsonObject
}

/**
 * 流程表单设计态读桥（R15-1——FlowFormAssetReadPort 生产实现；事务上下文随调用方 design 聚合服务
 * readOnly 事务进入，桥本体零事务注解——FlowFormDirectoryBridge 同款口径）。R15-3 委托
 * [ProcessDraftService]：processDraftXml 草稿优先 + 草稿轴四面（draftVersionNo / listUserTasks /
 * mergeNodeExtensions / ensureDefinition——actor/now 由调用方透传）。
 */
class FlowFormAssetReadBridge(
    private val drafts: ProcessDraftService,
    private val releaseRepo: FlowFormReleaseRepository,
) : FlowFormAssetReadPort {
    /** kx_flow_form_release max(release_version)——INSERT-only 台账 latest 语义 */
    override fun latestReleaseVersion(formKey: String): Int? = releaseRepo.latestReleaseVersion(formKey)

    /** R15-3 草稿优先——draft_xml 非空取草稿，否则回落最新已发布版本 bpmn_xml */
    override fun processDraftXml(processDefKey: String): String? = drafts.draftXmlOf(processDefKey)

    override fun processDraftVersionNo(processDefKey: String): Long? = drafts.draftVersionNo(processDefKey)

    override fun listUserTasks(processDefKey: String): List<ProcessNodeRef> = drafts.listUserTasks(processDefKey)

    override fun mergeNodeExtensions(
        processDefKey: String,
        expectedDraftVersion: Long,
        formKey: String,
        formVersion: Int,
        bindingsJson: String,
        dispatchSpecsJson: String,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        drafts.mergeNodeExtensions(
            defKey = processDefKey,
            expectedDraftVersion = expectedDraftVersion,
            formKey = formKey,
            formVersion = formVersion,
            bindings = decodeBindings(bindingsJson),
            dispatchSpecs = decodeDispatchSpecs(dispatchSpecsJson),
            actor = actor,
            now = now,
        )

    override fun ensureDefinition(
        processDefKey: String,
        name: String?,
        createIfAbsent: Boolean,
        actor: String,
        now: OffsetDateTime,
    ): ProcessDefRef? = drafts.ensureDefinition(processDefKey, name, createIfAbsent, actor, now)

    /**
     * 草稿节点扩展读投影（R15-3——design 端 #6/#8 GET 投影源）：kortex-flow ProcessDraftXml 只开
     * merge 写通道（读通道未暴露），本桥以最小安全 DOM 解析读形（kortex-flow-compiler 安全口径同款：
     * DOCTYPE 禁收 + secure processing + 外部实体禁用；assembly 层聚合位——design 域零 XML 依赖边界
     * 不破）。定义无 XML = null；解析失败降 null（读面诚实降级，消费侧空数组投影）。
     */
    override fun listNodeExtensions(processDefKey: String): NodeExtensionSnapshot? {
        val xml = drafts.draftXmlOf(processDefKey) ?: return null
        return runCatching { parseNodeExtensions(xml) }.getOrNull()
    }

    /** 最小 DOM 读形：userTask 文档序 → kortex:formBinding 属性展开（blocks/editableBlocks CSV）+ kortex:dispatch 文本 */
    private fun parseNodeExtensions(xml: String): NodeExtensionSnapshot {
        val factory =
            javax.xml.parsers.DocumentBuilderFactory
                .newInstance()
        factory.isNamespaceAware = true
        factory.isXIncludeAware = false
        factory.isExpandEntityReferences = false
        factory.setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        val doc = factory.newDocumentBuilder().parse(xml.byteInputStream())
        val tasks =
            doc.getElementsByTagNameNS(ProcessDraftXml.NS_BPMN, "userTask").toList().filterIsInstance<org.w3c.dom.Element>()
        val bindings = mutableListOf<ProcessNodeBindingRef>()
        val dispatchSpecs = mutableListOf<ProcessNodeDispatchRef>()
        for (task in tasks) {
            val nodeKey = task.getAttributeNode("id")?.value.orEmpty()
            val ext =
                task.childNodes.toList().filterIsInstance<org.w3c.dom.Element>().firstOrNull {
                    it.namespaceURI == ProcessDraftXml.NS_BPMN && it.localName == "extensionElements"
                } ?: continue
            for (el in ext.childNodes.toList().filterIsInstance<org.w3c.dom.Element>()) {
                if (el.namespaceURI != ProcessDraftXml.NS_KORTEX) continue
                when (el.localName) {
                    "formBinding" -> {
                        val formKey = el.getAttributeNode("formKey")?.value ?: continue
                        val blocksCsv = el.getAttributeNode("blocks")?.value.orEmpty()
                        val editCsv = el.getAttributeNode("editableBlocks")?.value.orEmpty()
                        val editSet = csvOf(editCsv).toSet()
                        val blocks = csvOf(blocksCsv).map { ProcessBlockModeRef(it, if (it in editSet) "EDIT" else "VIEW") }
                        bindings +=
                            ProcessNodeBindingRef(nodeKey, formKey, el.getAttributeNode("formVersion")?.value?.toIntOrNull() ?: 0, blocks)
                    }

                    "dispatch" ->
                        el.textContent?.trim()?.takeIf { it.isNotEmpty() }?.let {
                            dispatchSpecs +=
                                ProcessNodeDispatchRef(nodeKey, it)
                        }
                }
            }
        }
        return NodeExtensionSnapshot(bindings, dispatchSpecs)
    }

    private fun csvOf(csv: String): List<String> = csv.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    private fun org.w3c.dom.NodeList.toList(): List<org.w3c.dom.Node> = List(length) { index -> item(index) }

    /** bindingsJson（design NodeBindingView wire 数组——未知键容忍随 KJson 单例）→ 载荷（nodeKey + blocks×mode） */
    private fun decodeBindings(json: String): List<DraftBindingPayload> =
        KJson.default
            .decodeFromString(ListSerializer(NodeBindingView.serializer()), json)
            .map { wire -> DraftBindingPayload(wire.nodeKey, wire.blocks.map { it.blockKey to it.mode }) }

    /** dispatchSpecsJson（DispatchDslSpec 数组）→ (nodeKey, specJson 原文) 对——原文规范化为 DSL 结构再编码 */
    private fun decodeDispatchSpecs(json: String): List<Pair<String, String>> =
        KJson.default
            .decodeFromString(ListSerializer(DispatchDslSpec.serializer()), json)
            .map { it.nodeKey to KJson.default.encodeToString(DispatchDslSpec.serializer(), it) }
}

/** 条件求值适配（FL2 单栈——UEL 翻译后的 JS 表达式进 QuickJS 沙箱；异常/超时按假 + 告警 §2.4） */
class FlowConditionEvaluatorAdapter(
    private val evaluator: BoundScriptEvaluator,
) : ConditionEvaluatorPort {
    private val log = LoggerFactory.getLogger(FlowConditionEvaluatorAdapter::class.java)

    @Suppress("SwallowedException") // 求值失败按假走默认边（网关兜底——V1 保证 default 边在场）
    override fun evaluate(
        source: String,
        projection: JsonObject,
    ): Boolean =
        try {
            // 嵌套结构经 jsLiteral 契约①绑定为 JSON 文本（Map = payload 字符串）——直接解构 ctx.form
            // 得到的是字符串而非对象，form.xxx 恒 undefined → 条件恒假走默认边。唯一可信嵌套源 =
            // ctx.payload JSON 文本通道（BoundScriptEvaluator.PAYLOAD_KEY），此处 JSON.parse 还原。
            val program = "function $ENTRY(ctx){ const {form, task, env} = JSON.parse(ctx.payload); return ($source); }"
            val result = evaluator.evaluate(program, entryFunction = ENTRY, variables = toPlain(projection), limits = ScriptLimits.DEFAULT)
            result == true
        } catch (ex: Exception) {
            log.warn("flow condition evaluate failed-as-false: source={} reason={}", source, ex.message)
            false
        }

    /** JsonObject → 求值变量面（Map/List/标量——jsLiteral JSON 文本通道绑定嵌套结构；顶层键进 ctx 扁平面） */
    private fun toPlain(element: JsonElement): Map<String, Any?> =
        (element as? JsonObject)?.entries?.associate { (k, v) -> k to plainOf(v) }.orEmpty()

    private fun plainOf(element: JsonElement): Any? =
        when (element) {
            is JsonNull -> null
            is JsonPrimitive ->
                when {
                    element.isString -> element.contentOrNull
                    element.booleanOrNull != null -> element.booleanOrNull
                    element.longOrNull != null -> element.longOrNull
                    else -> element.doubleOrNull ?: element.contentOrNull
                }

            is JsonArray -> element.map(::plainOf)
            is JsonObject -> element.entries.associate { (k, v) -> k to plainOf(v) }
        }

    companion object {
        const val ENTRY = "__k2FlowCond"
    }
}

/**
 * 候选集解析缺省面（AssignmentPort 一期最小实现——fixedUsers 直带；ruleKey/role 分派域目录解析
 * 随切片 B TaskAssignmentPort 桥接换真；expression 一期不支持返回空集 40950 收口）。
 */
class DefaultAssignmentPort : AssignmentPort {
    override fun resolve(
        node: IrNode,
        projection: JsonObject,
    ): List<String> {
        val assignee = node.assignee ?: return emptyList()
        val fixed = assignee.fixedUsers
        if (fixed.isNotEmpty()) return fixed
        // role/ruleKey/expression = 分派域解析面（§2.5.5 端口表——TaskAssignmentPort 适配随切片 B）
        return emptyList()
    }
}
