package dev.yidafu.kortex.flow.compiler

/**
 * 测试用 BPMN XML 构造 DSL：常用形态走具名方法（自动配 DI），奇异形态经 [raw] 注入原文、
 * [build.diOverride] 替换 DI 段（缺 plane / 缺 bpmnElement 等 DI 反例用）。
 *
 * DI 默认按登记的节点 / 流自动生成（bpmn-js 原生产物恒带 DI——V1 校验前提）；
 * shapes / edges 参数可裁剪覆盖面（缺 DI 反例用）。
 */
internal class BpmnXml(
    private val processId: String = "proc1",
    private val processAttrs: String = "",
) {
    private val body = StringBuilder()
    private val shapeIds = mutableListOf<String>()
    private val edgeIds = mutableListOf<String>()
    private var flowConfigBlock: String? = null

    fun raw(element: String) {
        body.append(element)
    }

    /** 手工登记 DI 覆盖（raw 注入的元素不会自动登记） */
    fun di(id: String) {
        shapeIds += id
    }

    fun flowConfig(attrs: String) {
        flowConfigBlock = "<kortex:flowConfig $attrs/>"
    }

    fun start(
        id: String,
        name: String? = null,
        ext: String = "",
        children: String = "",
    ) = plainElement("bpmn:startEvent", id, name, ext, children)

    fun end(
        id: String,
        name: String? = null,
        defs: String = "",
    ) = plainElement("bpmn:endEvent", id, name, "", defs)

    fun terminateEnd(
        id: String,
        name: String? = null,
    ) = end(id, name, defs = "<bpmn:terminateEventDefinition/>")

    fun exclusive(
        id: String,
        name: String? = null,
        default: String? = null,
    ) {
        val defaultAttr = default?.let { " default=\"$it\"" }.orEmpty()
        plainElement("bpmn:exclusiveGateway", id, name, "", "", defaultAttr)
    }

    fun parallel(id: String) = plainElement("bpmn:parallelGateway", id, null, "", "")

    /** T1 服务任务（ext = kortex:serviceTask 属性族片段；mi = true 记 SUBSET_MI_HOST 反例用） */
    fun serviceTask(
        id: String,
        name: String? = null,
        ext: String = "",
        mi: Boolean = false,
        children: String = "",
    ) {
        val extBlock = if (ext.isEmpty()) "" else "<bpmn:extensionElements>$ext</bpmn:extensionElements>"
        val miBlock =
            if (mi) {
                "<bpmn:multiInstanceLoopCharacteristics isSequential=\"false\"/>"
            } else {
                ""
            }
        body.append("<bpmn:serviceTask id=\"$id\"${nameAttr(name)}>$extBlock$miBlock$children</bpmn:serviceTask>")
        shapeIds += id
    }

    fun userTask(
        id: String,
        name: String? = null,
        ext: String = "",
        mi: Boolean = false,
        sequential: Boolean = false,
        miChildren: String = "",
        children: String = "",
    ) {
        val miBlock =
            if (mi) {
                "<bpmn:multiInstanceLoopCharacteristics isSequential=\"$sequential\">$miChildren</bpmn:multiInstanceLoopCharacteristics>"
            } else {
                ""
            }
        val extBlock = if (ext.isEmpty()) "" else "<bpmn:extensionElements>$ext</bpmn:extensionElements>"
        body.append("<bpmn:userTask id=\"$id\"${nameAttr(name)}>$extBlock$miBlock$children</bpmn:userTask>")
        shapeIds += id
    }

    fun sub(
        id: String,
        name: String? = null,
        init: BpmnXml.() -> Unit,
    ) {
        val inner = BpmnXml(processId)
        inner.init()
        shapeIds += id
        shapeIds += inner.shapeIds
        edgeIds += inner.edgeIds
        body.append("<bpmn:subProcess id=\"$id\"${nameAttr(name)}>${inner.body}</bpmn:subProcess>")
    }

    fun boundary(
        id: String,
        host: String,
        cancelActivity: String? = null,
        duration: String? = "PT1H",
        defsOverride: String? = null,
    ) {
        val cancelAttr = cancelActivity?.let { " cancelActivity=\"$it\"" }.orEmpty()
        val defs = defsOverride ?: durationDef(duration)
        body.append("<bpmn:boundaryEvent id=\"$id\" attachedToRef=\"$host\"$cancelAttr>$defs</bpmn:boundaryEvent>")
        shapeIds += id
    }

    fun timerCatch(
        id: String,
        duration: String? = "PT10M",
        defsOverride: String? = null,
    ) {
        val defs = defsOverride ?: durationDef(duration)
        body.append("<bpmn:intermediateCatchEvent id=\"$id\">$defs</bpmn:intermediateCatchEvent>")
        shapeIds += id
    }

    fun flow(
        id: String,
        from: String,
        to: String,
        condition: String? = null,
        language: String? = null,
    ) {
        val conditionBlock =
            if (condition != null) {
                val languageAttr = language?.let { " language=\"$it\"" }.orEmpty()
                "<bpmn:conditionExpression$languageAttr>${condition.replace("<", "&lt;")}</bpmn:conditionExpression>"
            } else {
                ""
            }
        body.append("<bpmn:sequenceFlow id=\"$id\" sourceRef=\"$from\" targetRef=\"$to\">$conditionBlock</bpmn:sequenceFlow>")
        edgeIds += id
    }

    fun build(
        withDi: Boolean = true,
        shapes: Set<String>? = null,
        edges: Set<String>? = null,
        diOverride: String? = null,
    ): String {
        val di =
            if (diOverride != null) {
                diOverride
            } else if (!withDi) {
                ""
            } else {
                val shapeXml =
                    (shapes ?: shapeIds.toSet()).joinToString(
                        "",
                    ) { id -> "<bpmndi:BPMNShape id=\"sh_$id\" bpmnElement=\"$id\"/>" }
                val edgeXml = (edges ?: edgeIds.toSet()).joinToString("") { id -> "<bpmndi:BPMNEdge id=\"ed_$id\" bpmnElement=\"$id\"/>" }
                "<bpmndi:BPMNDiagram id=\"dg1\"><bpmndi:BPMNPlane id=\"pl1\" bpmnElement=\"$processId\">" +
                    shapeXml + edgeXml +
                    "</bpmndi:BPMNPlane></bpmndi:BPMNDiagram>"
            }
        val config = flowConfigBlock?.let { "<bpmn:extensionElements>$it</bpmn:extensionElements>" }.orEmpty()
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<bpmn:definitions xmlns:bpmn=\"http://www.omg.org/spec/BPMN/20100524/MODEL\"" +
            " xmlns:bpmndi=\"http://www.omg.org/spec/BPMN/20100524/DI\"" +
            " xmlns:kortex=\"http://kortex.dev/bpmn\"" +
            " xmlns:camunda=\"http://camunda.org/schema/1.0/bpmn\"" +
            " targetNamespace=\"http://kortex.dev/k2\">" +
            "<bpmn:process id=\"$processId\"$processAttrs isExecutable=\"true\">" +
            config + body +
            "</bpmn:process>" +
            di +
            "</bpmn:definitions>"
    }

    private fun plainElement(
        tag: String,
        id: String,
        name: String?,
        ext: String,
        children: String,
        extraAttrs: String = "",
    ) {
        val extBlock = if (ext.isEmpty()) "" else "<bpmn:extensionElements>$ext</bpmn:extensionElements>"
        body.append("<$tag id=\"$id\"${nameAttr(name)}$extraAttrs>$extBlock$children</$tag>")
        shapeIds += id
    }

    private fun nameAttr(name: String?): String = name?.let { " name=\"$it\"" }.orEmpty()

    private fun durationDef(duration: String?): String =
        if (duration == null) {
            "<bpmn:timerEventDefinition/>"
        } else {
            "<bpmn:timerEventDefinition><bpmn:timeDuration>$duration</bpmn:timeDuration></bpmn:timerEventDefinition>"
        }
}

/** 常用扩展元素片段（kortex: 前缀，嵌入 extensionElements 内） */
internal object Kx {
    const val FORM_FIXED = "<kortex:formBinding formKey=\"fk_apply\" versionPolicy=\"FIXED\" fixedVersion=\"2\"/>"

    const val FORM_LATEST = "<kortex:formBinding formKey=\"fk_apply\"/>"

    const val ASSIGNEE =
        "<kortex:assignee ruleKey=\"rule_dispatch\" role=\"ROLE_HANDLER\" fixedUsers=\"u1, u2\" expression=\"\${starter}\"/>"

    const val APPROVAL_M2 = "<kortex:approval policy=\"M_OF_N\" m=\"2\"/>"

    const val TIMEOUT_ACTIONS = "<kortex:timeoutAction actions=\"REMIND,URGE\"/>"

    const val TIMEOUT_REMIND_ONLY = "<kortex:timeoutAction actions=\"REMIND\"/>"

    const val MESSAGES = "<kortex:messageRuleKeys keys=\"msg_created,msg_done\"/>"

    const val OPERATIONS =
        "<kortex:operations rejectEnabled=\"false\" transferEnabled=\"true\" rejectMode=\"TERMINATE\" rejectToNodes=\"task_a\"/>"

    const val SERVICE_SPI_NOOP = "<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\"/>"

    const val SERVICE_HTTP =
        "<kortex:serviceTask carrier=\"HTTP\" url=\"http://127.0.0.1:1/hook\" method=\"PUT\" timeoutMs=\"500\" retryCount=\"1\" requestMapping=\"{&quot;k&quot;:&quot;v&quot;}\" responseMapping=\"{}\"/>"
}
