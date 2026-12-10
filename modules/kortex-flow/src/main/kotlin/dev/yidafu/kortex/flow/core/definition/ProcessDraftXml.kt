package dev.yidafu.kortex.flow.core.definition

import dev.yidafu.kortex.flow.api.ProcessNodeRef
import java.io.StringWriter
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.NodeList

/*
 * 流程图草稿 XML 纯函数族（R15-3——设计态 kortex:formBinding/kortex:dispatch moddle 扩展随
 * 流程草稿 XML 保存（唯一草稿源）；kortex-flow-compiler 自写 parser 的安全口径先例：DOCTYPE 禁收
 * + secure processing + 外部实体禁用。零 Spring 依赖——单测纯 JVM 直测； orchestration 归
 * [ProcessDraftService]（事务面）。
 *
 * 扩展元素写形（与 kortex-flow-compiler BpmnParser/IrEmitter 既有 R13 词表逐键对齐）：
 * - kortex:formBinding 属性形态 = formKey / formVersion / blocks（展示态 CSV ∪ 编辑态）/
 *   editableBlocks（编辑态 CSV）——VIEW 块仅进 blocks；EDIT 块进 editableBlocks（编辑蕴含展示，
 *   展示集并集写 blocks 保持投影对称）；
 * - kortex:dispatch 元素文本 = DSL JSON 原文（free payload——R15-4 联合发布编译消费）。
 * 合并语义 = 族全量替换（整族全量替换的 XML 级承载）：清单 = 该族全貌——全文档剥除该族
 * 既有扩展后按清单重写（未提及节点旧扩展剥除 = 绑定删除语义；空清单 = 整族清空）；另一族零扰动。
 * PUT 绑定/分派的跨族保存（另一族原文保留）由调用方「读-改-写」承载——NodeBinding/NodeDispatchService
 * 保存时携带另一族现态清单。
 */

/** 草稿节点块绑定载荷（bindingsJson 数组元素——design 侧 NodeBindingView 投影同构） */
data class DraftBinding(
    val nodeKey: String,
    val blocks: List<DraftBlockRef>,
)

/** 块引用 × 模式（mode = VIEW/EDIT 封闭集——形态校验收口 design 侧 42201，此处透传） */
data class DraftBlockRef(
    val blockKey: String,
    val mode: String,
)

/** 草稿节点分派载荷（dispatchSpecsJson 数组元素——specJson = kortex:dispatch DSL JSON 原文） */
data class DraftDispatch(
    val nodeKey: String,
    val specJson: String,
)

object ProcessDraftXml {
    const val NS_BPMN = "http://www.omg.org/spec/BPMN/20100524/MODEL"
    const val NS_KORTEX = "http://kortex.dev/bpmn"

    /** EDIT 模式词表值（绑定投影两态 VIEW|EDIT——EDIT 进 editableBlocks CSV） */
    const val MODE_EDIT = "EDIT"

    private const val FEATURE_DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl"
    private const val FEATURE_EXTERNAL_GENERAL_ENTITIES = "http://xml.org/sax/features/external-general-entities"
    private const val FEATURE_EXTERNAL_PARAMETER_ENTITIES = "http://xml.org/sax/features/external-parameter-entities"

    /** 草稿 userTask 节点序（文档序稳定——读面投影锚；解析失败原样抛 IllegalArgumentException） */
    fun parseUserTasks(xml: String): List<ProcessNodeRef> {
        val doc = parse(xml)
        return userTaskElements(doc).map { it.attrOf("id").orEmpty() to it.attrOf("name") }.map { (id, name) ->
            ProcessNodeRef(nodeKey = id, nodeName = name)
        }
    }

    /**
     * 节点扩展族合并（不可变入参出参——原 XML 重写为新全文；解析失败原样抛）。
     * 族全量替换：全文档剥 kortex:formBinding / kortex:dispatch 两族 → 按清单重写（未提及节点 =
     * 该族删除语义；另一族零扰动——见头注）。
     */
    fun mergeExtensions(
        xml: String,
        formKey: String,
        formVersion: Int,
        bindings: List<DraftBinding>,
        dispatches: List<DraftDispatch>,
    ): String {
        val doc = parse(xml)
        val bindingByNode = bindings.associateBy { it.nodeKey }
        val dispatchByNode = dispatches.associateBy { it.nodeKey }
        for (task in userTaskElements(doc)) {
            val nodeKey = task.attrOf("id").orEmpty()
            val ext = extensionElementsOf(task)
            if (ext != null) {
                removeFamily(ext, "formBinding")
                removeFamily(ext, "dispatch")
            }
            bindingByNode[nodeKey]?.let { appendFormBinding(doc, task, formKey, formVersion, it) }
            dispatchByNode[nodeKey]?.let { appendDispatch(doc, task, it) }
        }
        return serialize(doc)
    }

    /**
     * 草稿扩展族读取（R15-4 release 编排 + 流读桥共用——kortex:formBinding/kortex:dispatch 元素
     * 解析；blocks CSV = 展示 ∪ 编辑、editableBlocks = 编辑——逆向：edit = editableBlocks，
     * view = blocks − edit；解析失败原样抛）。族全量替换语义的读侧对偶。
     */
    fun readExtensions(xml: String): Pair<List<DraftBinding>, List<DraftDispatch>> {
        val doc = parse(xml)
        val bindings = mutableListOf<DraftBinding>()
        val dispatches = mutableListOf<DraftDispatch>()
        for (task in userTaskElements(doc)) {
            val nodeKey = task.attrOf("id").orEmpty()
            val ext = extensionElementsOf(task) ?: continue
            ext
                .childNodes
                .toList()
                .filterIsInstance<Element>()
                .filter { it.namespaceURI == NS_KORTEX }
                .forEach { el ->
                    when (el.localName) {
                        "formBinding" -> {
                            val edit =
                                el
                                    .attrOf("editableBlocks")
                                    ?.split(',')
                                    ?.filter { it.isNotBlank() }
                                    .orEmpty()
                            val all =
                                el
                                    .attrOf("blocks")
                                    ?.split(',')
                                    ?.filter { it.isNotBlank() }
                                    .orEmpty()
                            val view = all - edit.toSet()
                            val blocks = view.map { DraftBlockRef(it, "VIEW") } + edit.map { DraftBlockRef(it, MODE_EDIT) }
                            bindings += DraftBinding(nodeKey, blocks)
                        }

                        "dispatch" -> {
                            dispatches += DraftDispatch(nodeKey, el.textContent)
                        }
                    }
                }
        }
        return bindings to dispatches
    }

    // ------------------------------------------------------------ 内部装配

    private fun parse(xml: String): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isXIncludeAware = false
        factory.isExpandEntityReferences = false
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.setFeature(FEATURE_DISALLOW_DOCTYPE, true)
        factory.setFeature(FEATURE_EXTERNAL_GENERAL_ENTITIES, false)
        factory.setFeature(FEATURE_EXTERNAL_PARAMETER_ENTITIES, false)
        return factory.newDocumentBuilder().parse(xml.byteInputStream())
    }

    private fun userTaskElements(doc: Document): List<Element> =
        doc
            .getElementsByTagNameNS(NS_BPMN, "userTask")
            .toList()
            .filterIsInstance<Element>()

    /** 节点 extensionElements 取得（缺 = 建挂） */
    private fun extensionElementsOf(task: Element): Element? =
        task
            .childNodes
            .toList()
            .filterIsInstance<Element>()
            .firstOrNull { it.namespaceURI == NS_BPMN && it.localName == "extensionElements" }

    /** 族剥除（kortex 命名空间 localName 匹配全删） */
    private fun removeFamily(
        ext: Element,
        localName: String,
    ) {
        ext
            .childNodes
            .toList()
            .filterIsInstance<Element>()
            .filter { it.namespaceURI == NS_KORTEX && it.localName == localName }
            .forEach { ext.removeChild(it) }
    }

    private fun appendFormBinding(
        doc: Document,
        task: Element,
        formKey: String,
        formVersion: Int,
        binding: DraftBinding,
    ) {
        val ext = ensureExtensionElements(doc, task)
        val el = doc.createElementNS(NS_KORTEX, "kortex:formBinding")
        el.setAttribute("formKey", formKey)
        el.setAttribute("formVersion", formVersion.toString())
        val edit = binding.blocks.filter { it.mode == MODE_EDIT }
        val display = binding.blocks.filter { it.mode != MODE_EDIT }.map { it.blockKey }
        el.setAttribute("blocks", (display + edit.map { it.blockKey }).joinToString(","))
        if (edit.isNotEmpty()) el.setAttribute("editableBlocks", edit.joinToString(",") { it.blockKey })
        ext.appendChild(el)
    }

    private fun appendDispatch(
        doc: Document,
        task: Element,
        dispatch: DraftDispatch,
    ) {
        val ext = ensureExtensionElements(doc, task)
        val el = doc.createElementNS(NS_KORTEX, "kortex:dispatch")
        el.textContent = dispatch.specJson
        ext.appendChild(el)
    }

    private fun ensureExtensionElements(
        doc: Document,
        task: Element,
    ): Element = extensionElementsOf(task) ?: doc.createElementNS(NS_BPMN, "extensionElements").also { task.appendChild(it) }

    private fun serialize(doc: Document): String {
        val factory = TransformerFactory.newInstance()
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        val transformer = factory.newTransformer()
        transformer.setOutputProperty(OutputKeys.METHOD, "xml")
        val sw = StringWriter()
        transformer.transform(DOMSource(doc), StreamResult(sw))
        return sw.toString()
    }

    private fun Element.attrOf(name: String): String? = getAttributeNode(name)?.value

    private fun NodeList.toList(): List<Node> = List(length) { index -> item(index) }
}
