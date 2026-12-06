package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompileIssue
import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import java.io.ByteArrayInputStream
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.SAXException

/**
 * BPMN 2.0 子集解析器（§2.4 两段式第一段：BPMN XML → [ParsedProcess]，仅发布期）。
 *
 * - T0 元素白名单（§2.3 元素语义卡）：越层 / 不识别元素记 SUBSET_*，不静默丢弃；
 * - 属性原文保留（值域判定单源在 [AttrParsers]，校验与映射同源）；
 * - 解析失败（malformed / DOCTYPE / 根非 definitions / process 缺失或多于一个）= PARSE_*，
 *   恒 ERROR（保存档不降级——不可解析的草稿无从保存）；process 为 null 时编译即止（无图可校验）。
 */
internal object BpmnParser {
    private const val NS_BPMN = "http://www.omg.org/spec/BPMN/20100524/MODEL"
    private const val NS_BPMN_DI = "http://www.omg.org/spec/BPMN/20100524/DI"
    private const val NS_KORTEX = "http://kortex.dev/bpmn"

    private val ignoredChildren = setOf("documentation", "incoming", "outgoing")

    /** 解析产物：process 缺失（null）时无后续阶段可跑 */
    data class ParseOutcome(
        val process: ParsedProcess?,
        val issues: List<CompileIssue>,
    )

    /** 解析入口 */
    fun parse(bpmnXml: String): ParseOutcome {
        val doc =
            try {
                SecureXml.newDocumentBuilder().parse(ByteArrayInputStream(bpmnXml.encodeToByteArray()))
            } catch (e: SAXException) {
                // toString 恒非空（异常类名 + message 拼装）——勿用 e.message 判别（null 分支不可测）
                if ("DOCTYPE" in e.toString()) {
                    return ParseOutcome(null, listOf(issue("PARSE_DOCTYPE", null, "DOCTYPE 禁收（解析安全基线）：${e.message}")))
                }
                return ParseOutcome(null, listOf(issue("PARSE_XML", null, "XML 解析失败：${e.message}")))
            }
        return parseDocument(doc)
    }

    private class ParseState {
        val nodes = mutableListOf<ParsedNode>()
        val flows = mutableListOf<ParsedFlow>()
        var flowConfig: ParsedFlowConfig? = null
        val unknowns = mutableListOf<UnknownElement>()
        val issues = mutableListOf<CompileIssue>()
    }

    private data class Di(
        val planePresent: Boolean,
        val shapeIds: Set<String>,
        val edgeIds: Set<String>,
    )

    private fun parseDocument(doc: Document): ParseOutcome {
        val issues = mutableListOf<CompileIssue>()
        val root = doc.documentElement
        if (root.localName != "definitions") {
            issues += issue("PARSE_ROOT", null, "根元素须为 definitions，实际为 ${root.localName}")
            return ParseOutcome(null, issues)
        }
        val processes = root.childElements.filter { it.namespaceURI == NS_BPMN && it.localName == "process" }
        if (processes.isEmpty()) {
            issues += issue("PARSE_PROCESS_MISSING", null, "缺少 process 元素（T0 单 process 定义）")
            return ParseOutcome(null, issues)
        }
        if (processes.size > 1) {
            issues += issue("PARSE_PROCESS_MULTIPLE", null, "仅支持单个 process 定义，实际 ${processes.size} 个")
            return ParseOutcome(null, issues)
        }
        val processEl = processes[0]
        val state = ParseState()
        parseContainer(processEl, null, state)
        val di = parseDi(root)
        return ParseOutcome(
            ParsedProcess(
                processKey = processEl.attr("id")?.takeIf { it.isNotBlank() },
                nodes = state.nodes,
                flows = state.flows,
                flowConfig = state.flowConfig,
                unknownElements = state.unknowns,
                diPlanePresent = di.planePresent,
                diShapeIds = di.shapeIds,
                diEdgeIds = di.edgeIds,
            ),
            issues + state.issues,
        )
    }

    /** 容器（process / subProcess）内的流元素遍历：子流程递归、扩展按容器级别分流 */
    private fun parseContainer(
        container: Element,
        parentKey: String?,
        state: ParseState,
    ) {
        for (child in container.childElements) {
            when {
                child.namespaceURI == NS_KORTEX -> recordUnknown(child.localName, parentKey, state)

                child.namespaceURI != NS_BPMN -> Unit

                // 第三方命名空间扩展块容忍跳过（子集冻结只对本词汇表严格）
                else -> parseBpmnChild(child, parentKey, state)
            }
        }
    }

    private fun parseBpmnChild(
        el: Element,
        parentKey: String?,
        state: ParseState,
    ) {
        when (el.localName) {
            "startEvent" -> {
                state.nodes += parseNode(el, NodeKind.START_EVENT, parentKey, state, withExt = true)
            }

            "endEvent" -> {
                state.nodes += parseEndEvent(el, parentKey)
            }

            "exclusiveGateway" -> {
                state.nodes +=
                    parseNode(el, NodeKind.EXCLUSIVE_GATEWAY, parentKey, state, withExt = false)
                        .copy(defaultFlowId = el.attr("default")?.takeIf { it.isNotBlank() })
            }

            "parallelGateway" -> {
                state.nodes += parseNode(el, NodeKind.PARALLEL_GATEWAY, parentKey, state, withExt = false)
            }

            "userTask" -> {
                state.nodes += parseUserTask(el, parentKey, state)
            }

            "serviceTask" -> {
                state.nodes += parseServiceTask(el, parentKey, state)
            }

            "subProcess" -> {
                // 子流程子元素全量交 parseContainer 递归（extensionElements 双走会重复记账）——
                // 本身无扩展面（T0 词汇不含 subProcess 级扩展），只收 id / name
                val sub =
                    ParsedNode(
                        id = el.attr("id").orEmpty(),
                        kind = NodeKind.SUBPROCESS,
                        parentKey = parentKey,
                        name = el.attr("name"),
                    )
                state.nodes += sub
                parseContainer(el, sub.id, state)
            }

            "boundaryEvent" -> {
                state.nodes += parseBoundaryEvent(el, parentKey)
            }

            "intermediateCatchEvent" -> {
                state.nodes += parseIntermediateCatch(el, parentKey)
            }

            "sequenceFlow" -> {
                state.flows += parseSequenceFlow(el, parentKey)
            }

            "extensionElements" -> {
                parseContainerExtension(el, parentKey, state)
            }

            in ignoredChildren -> {
                Unit
            }

            else -> {
                recordUnknown(el.localName, parentKey, state)
            }
        }
    }

    /** process 级 extensionElements 收 flowConfig；subProcess 级内 kortex 元素按 SUBSET 记（T0 词汇不含） */
    private fun parseContainerExtension(
        el: Element,
        parentKey: String?,
        state: ParseState,
    ) {
        for (child in el.childElements) {
            when {
                child.namespaceURI != NS_KORTEX -> {
                    Unit
                }

                parentKey == null && child.localName == "flowConfig" -> {
                    if (state.flowConfig == null) {
                        state.flowConfig = ParsedFlowConfig(child.attrs())
                    } else {
                        state.issues += issue("SUBSET_EXT_DUPLICATE", parentKey, "kortex:flowConfig 重复声明（至多一个）")
                    }
                }

                else -> {
                    recordUnknown(child.localName, parentKey, state)
                }
            }
        }
    }

    /** 通用节点（start / 网关 / subProcess）：ext 白名单外子元素一律 SUBSET，不静默吞 */
    private fun parseNode(
        el: Element,
        kind: NodeKind,
        parentKey: String?,
        state: ParseState,
        withExt: Boolean,
    ): ParsedNode {
        var ext: KortexNodeExt? = null
        for (child in el.childElements) {
            when {
                child.namespaceURI != NS_BPMN -> {
                    Unit
                }

                child.localName == "extensionElements" -> {
                    ext = parseNodeExtension(child, el.attr("id"), parentKey, state, accept = withExt)
                }

                child.localName == "multiInstanceLoopCharacteristics" -> {
                    state.issues += issue("SUBSET_MI_HOST", el.attr("id"), "多实例仅挂 userTask（T0 会签族限定）")
                }

                child.localName.endsWith("EventDefinition") -> {
                    recordUnknown(child.localName, el.attr("id"), state)
                }

                else -> {
                    Unit
                }
            }
        }
        return ParsedNode(
            id = el.attr("id").orEmpty(),
            kind = kind,
            parentKey = parentKey,
            name = el.attr("name"),
            ext = ext,
        )
    }

    private fun parseEndEvent(
        el: Element,
        parentKey: String?,
    ): ParsedNode {
        val defs = mutableListOf<String>()
        for (child in el.childElements) {
            if (child.namespaceURI == NS_BPMN && child.localName.endsWith("EventDefinition")) {
                defs += child.localName
            }
        }
        return ParsedNode(
            id = el.attr("id").orEmpty(),
            kind = NodeKind.END_EVENT,
            parentKey = parentKey,
            name = el.attr("name"),
            terminate = defs.contains("terminateEventDefinition"),
            eventDefs = defs,
        )
    }

    private fun parseUserTask(
        el: Element,
        parentKey: String?,
        state: ParseState,
    ): ParsedNode {
        var ext: KortexNodeExt? = null
        var mi = false
        var miSequential = false
        for (child in el.childElements) {
            when {
                child.namespaceURI != NS_BPMN -> {
                    Unit
                }

                child.localName == "extensionElements" -> {
                    ext = parseNodeExtension(child, el.attr("id"), parentKey, state, accept = true)
                }

                child.localName == "multiInstanceLoopCharacteristics" -> {
                    mi = true
                    miSequential = child.attr("isSequential") == "true"
                    if (child.childElements.any { it.localName == "loopCardinality" }) {
                        state.issues +=
                            issue(
                                "SUBSET_MI_CARDINALITY",
                                el.attr("id"),
                                "MI 基数 = 分派解析产物人数（§2.3 防「配置人数 ≠ 解析人数」漂移），loopCardinality 不开放",
                            )
                    }
                }

                child.localName.endsWith("EventDefinition") -> {
                    recordUnknown(child.localName, el.attr("id"), state)
                }

                else -> {
                    Unit
                }
            }
        }
        return ParsedNode(
            id = el.attr("id").orEmpty(),
            kind = NodeKind.USER_TASK,
            parentKey = parentKey,
            name = el.attr("name"),
            mi = mi,
            miSequential = miSequential,
            ext = ext,
        )
    }

    /** T1 服务任务（§2.3 serviceTask 卡）：收 kortex:serviceTask 属性族；MI 不随服务任务开放（会签族限定 userTask） */
    private fun parseServiceTask(
        el: Element,
        parentKey: String?,
        state: ParseState,
    ): ParsedNode {
        var ext: KortexNodeExt? = null
        for (child in el.childElements) {
            when {
                child.namespaceURI != NS_BPMN -> {
                    Unit
                }

                child.localName == "extensionElements" -> {
                    ext = parseNodeExtension(child, el.attr("id"), parentKey, state, accept = true)
                }

                child.localName == "multiInstanceLoopCharacteristics" -> {
                    state.issues += issue("SUBSET_MI_HOST", el.attr("id"), "多实例仅挂 userTask（T0 会签族限定）")
                }

                child.localName.endsWith("EventDefinition") -> {
                    recordUnknown(child.localName, el.attr("id"), state)
                }

                else -> {
                    Unit
                }
            }
        }
        return ParsedNode(
            id = el.attr("id").orEmpty(),
            kind = NodeKind.SERVICE_TASK,
            parentKey = parentKey,
            name = el.attr("name"),
            ext = ext,
        )
    }

    private fun parseBoundaryEvent(
        el: Element,
        parentKey: String?,
    ): ParsedNode {
        val defs = mutableListOf<String>()
        var duration: String? = null
        var otherPeriod = false
        for (child in el.childElements) {
            if (child.namespaceURI == NS_BPMN && child.localName.endsWith("EventDefinition")) {
                defs += child.localName
                for (defChild in child.childElements) {
                    when {
                        defChild.localName == "timeDuration" -> duration = defChild.textContent.trim()
                        defChild.localName == "timeCycle" || defChild.localName == "timeDate" -> otherPeriod = true
                    }
                }
            }
        }
        return ParsedNode(
            id = el.attr("id").orEmpty(),
            kind = NodeKind.BOUNDARY_EVENT,
            parentKey = parentKey,
            name = el.attr("name"),
            attachedTo = el.attr("attachedToRef")?.takeIf { it.isNotBlank() },
            cancelActivityRaw = el.attr("cancelActivity"),
            timerDuration = duration,
            timerOtherPeriod = otherPeriod,
            eventDefs = defs,
        )
    }

    private fun parseIntermediateCatch(
        el: Element,
        parentKey: String?,
    ): ParsedNode {
        val defs = mutableListOf<String>()
        var duration: String? = null
        var otherPeriod = false
        for (child in el.childElements) {
            if (child.namespaceURI == NS_BPMN && child.localName.endsWith("EventDefinition")) {
                defs += child.localName
                for (defChild in child.childElements) {
                    when {
                        defChild.localName == "timeDuration" -> duration = defChild.textContent.trim()
                        defChild.localName == "timeCycle" || defChild.localName == "timeDate" -> otherPeriod = true
                    }
                }
            }
        }
        return ParsedNode(
            id = el.attr("id").orEmpty(),
            kind = NodeKind.INTERMEDIATE_CATCH_EVENT,
            parentKey = parentKey,
            name = el.attr("name"),
            timerDuration = duration,
            timerOtherPeriod = otherPeriod,
            eventDefs = defs,
        )
    }

    private fun parseSequenceFlow(
        el: Element,
        parentKey: String?,
    ): ParsedFlow {
        var condition: String? = null
        var language: String? = null
        for (child in el.childElements) {
            if (child.namespaceURI == NS_BPMN && child.localName == "conditionExpression") {
                condition = child.textContent.trim().takeIf { it.isNotEmpty() }
                language = child.attr("language")?.takeIf { it.isNotBlank() }
            }
        }
        return ParsedFlow(
            id = el.attr("id").orEmpty(),
            sourceRef = el.attr("sourceRef")?.takeIf { it.isNotBlank() },
            targetRef = el.attr("targetRef")?.takeIf { it.isNotBlank() },
            parentKey = parentKey,
            conditionSource = condition,
            conditionLanguage = language,
        )
    }

    /** 节点级 kortex 扩展：family 白名单外记 SUBSET；重复 family 记 SUBSET（保留首个）；非白名单宿主整体记 SUBSET 不吞 */
    private fun parseNodeExtension(
        extElements: Element,
        nodeId: String?,
        parentKey: String?,
        state: ParseState,
        accept: Boolean,
    ): KortexNodeExt? {
        if (!accept) {
            for (child in extElements.childElements) {
                if (child.namespaceURI == NS_KORTEX) {
                    recordUnknown(child.localName, nodeId, state)
                }
            }
            return null
        }
        var formBinding: Map<String, String>? = null
        var assignee: Map<String, String>? = null
        var approval: Map<String, String>? = null
        var timeoutAction: Map<String, String>? = null
        var messageRuleKeys: Map<String, String>? = null
        var operations: Map<String, String>? = null
        var serviceTask: Map<String, String>? = null
        for (child in extElements.childElements) {
            if (child.namespaceURI != NS_KORTEX) continue
            val attrs = child.attrs()
            when (child.localName) {
                "formBinding" -> formBinding = slotOf(formBinding, attrs, "formBinding", nodeId, state)

                "assignee" -> assignee = slotOf(assignee, attrs, "assignee", nodeId, state)

                "approval" -> approval = slotOf(approval, attrs, "approval", nodeId, state)

                "timeoutAction" -> timeoutAction = slotOf(timeoutAction, attrs, "timeoutAction", nodeId, state)

                "messageRuleKeys" -> messageRuleKeys = slotOf(messageRuleKeys, attrs, "messageRuleKeys", nodeId, state)

                "operations" -> operations = slotOf(operations, attrs, "operations", nodeId, state)

                "serviceTask" -> serviceTask = slotOf(serviceTask, attrs, "serviceTask", nodeId, state)

                // kortex:dispatch = 分派 DSL JSON 原文（R15-4 联合发布经 DispatchRuleCompilePort 另路编译——
                // IR 零承载，入白名单免 SUBSET_ELEMENT 拦发布；R15-4 前设计侧写稿即带此族）
                "dispatch" -> Unit

                else -> recordUnknown(child.localName, parentKey, state)
            }
        }
        return KortexNodeExt(formBinding, assignee, approval, timeoutAction, messageRuleKeys, operations, serviceTask)
    }

    /** family 槽位写入：重复声明记 SUBSET_EXT_DUPLICATE 并保留首个 */
    private fun slotOf(
        current: Map<String, String>?,
        candidate: Map<String, String>,
        family: String,
        nodeId: String?,
        state: ParseState,
    ): Map<String, String> {
        if (current != null) {
            state.issues += issue("SUBSET_EXT_DUPLICATE", nodeId, "kortex:$family 重复声明（至多一个）")
            return current
        }
        return candidate
    }

    private fun recordUnknown(
        localName: String,
        parentId: String?,
        state: ParseState,
    ) {
        state.unknowns += UnknownElement(localName, parentId)
    }

    private fun parseDi(root: Element): Di {
        val planes =
            root.childElements
                .filter { it.isDiElement("BPMNDiagram") }
                .flatMap { diagram -> diagram.childElements.filter { plane -> plane.isDiElement("BPMNPlane") } }
        val shapes = mutableSetOf<String>()
        val edges = mutableSetOf<String>()
        for (plane in planes) {
            for (element in plane.childElements) {
                if (element.namespaceURI != NS_BPMN_DI) continue
                when (element.localName) {
                    "BPMNShape" -> element.attr("bpmnElement")?.let { shapes += it }
                    "BPMNEdge" -> element.attr("bpmnElement")?.let { edges += it }
                }
            }
        }
        return Di(planes.isNotEmpty(), shapes, edges)
    }

    private fun Element.isDiElement(localName: String): Boolean = namespaceURI == NS_BPMN_DI && this.localName == localName

    private fun issue(
        rule: String,
        elementId: String?,
        message: String,
    ): CompileIssue = CompileIssue(rule, CompileIssueLevel.ERROR, elementId, message)

    private val Element.childElements: List<Element>
        get() {
            val result = mutableListOf<Element>()
            var node: Node? = firstChild
            while (node != null) {
                if (node is Element) result += node
                node = node.nextSibling
            }
            return result
        }

    private fun Element.attr(name: String): String? = getAttributeNode(name)?.value

    private fun Element.attrs(): Map<String, String> {
        val map = linkedMapOf<String, String>()
        val attributes = attributes
        for (i in 0 until attributes.length) {
            val item = attributes.item(i)
            map[item.nodeName] = item.nodeValue
        }
        return map
    }
}
