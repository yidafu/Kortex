package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 解析层：PARSE_*（恒 ERROR）与 SUBSET_*（白名单外不吞）+ 结构保真 */
class BpmnParserTest {
    private fun linearXml(): String =
        BpmnXml("proc1")
            .apply {
                start("s")
                end("t")
                flow("f1", "s", "t")
            }.build()

    @Test
    fun `malformed xml 与 DOCTYPE 拒收`() {
        val malformed = BpmnParser.parse("not xml at all")
        assertNull(malformed.process)
        assertEquals(listOf("PARSE_XML"), malformed.issues.map { it.rule })
        assertTrue(malformed.issues.all { it.message.contains("解析失败") })

        val withDoctype = linearXml().replace("<bpmn:definitions", "<!DOCTYPE bpmn:definitions [<!ENTITY e \"x\">]><bpmn:definitions")
        val doctype = BpmnParser.parse(withDoctype)
        assertNull(doctype.process)
        assertEquals(listOf("PARSE_DOCTYPE"), doctype.issues.map { it.rule })
    }

    @Test
    fun `根非 definitions 与 process 缺失或多于一个`() {
        val badRoot = BpmnParser.parse("<foo/>")
        assertNull(badRoot.process)
        assertEquals(listOf("PARSE_ROOT"), badRoot.issues.map { it.rule })

        val noProcess = BpmnXml("proc1").build().replace(Regex("<bpmn:process.*</bpmn:process>"), "")
        val missing = BpmnParser.parse(noProcess)
        assertNull(missing.process)
        assertEquals(listOf("PARSE_PROCESS_MISSING"), missing.issues.map { it.rule })

        val two = linearXml().replace("</bpmn:process>", "</bpmn:process><bpmn:process id=\"p2\"/>")
        assertEquals(listOf("PARSE_PROCESS_MULTIPLE"), BpmnParser.parse(two).issues.map { it.rule })
    }

    @Test
    fun `process id 缺省空白归 null 属性读取保真`() {
        val blankId = linearXml().replace("id=\"proc1\"", "id=\"  \"")
        assertNull(BpmnParser.parse(blankId).process?.processKey)

        val parsed = BpmnParser.parse(linearXml()).process
        assertNotNull(parsed)
        assertEquals("proc1", parsed.processKey)
        assertEquals(2, parsed.nodes.size)
        assertEquals(1, parsed.flows.size)
        assertEquals(NodeKind.START_EVENT, parsed.nodes[0].kind)
        assertEquals(NodeKind.END_EVENT, parsed.nodes[1].kind)
        assertTrue(parsed.diPlanePresent)
        assertEquals(setOf("s", "t"), parsed.diShapeIds)
        assertEquals(setOf("f1"), parsed.diEdgeIds)
    }

    @Test
    fun `越层元素与容忍元素`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("t")
                    // serviceTask 已随 T1 收编入白名单（serviceTask 专项用例见 BpmnServiceTaskTest）——
                    // callActivity 仍为 T1 未实现词汇，作越层代表例
                    raw("<bpmn:callActivity id=\"ca\" calledElement=\"other\"/>")
                    raw("<bpmn:laneSet id=\"ls\"/>")
                    raw("<camunda:properties id=\"cp\"/>")
                    raw("<kortex:listener id=\"lnr\"/>")
                    raw("<bpmn:documentation>doc</bpmn:documentation>")
                    flow("f1", "s", "t")
                }.build()
        val outcome = BpmnParser.parse(xml)
        // 解析层只记清单；SUBSET_ELEMENT issue 由校验器统一换算（级联面单点）
        val unknowns = outcome.process?.unknownElements.orEmpty()
        // callActivity / laneSet 记 SUBSET；camunda 第三方 ns 容忍跳过；kortex 直挂容器记 SUBSET；documentation 容忍
        assertEquals(listOf("callActivity", "laneSet", "listener"), unknowns.map { it.localName })
        val compiled = compileXml(xml)
        assertEquals(3, compiled.issues.count { it.rule == "SUBSET_ELEMENT" })
        assertTrue(compiled.issues.all { it.level == CompileIssueLevel.ERROR })
    }

    @Test
    fun `kortex dispatch 扩展 = R15-4 白名单（free payload 另路编译免 SUBSET_ELEMENT）`() {
        val dispatchExt =
            "<kortex:dispatch>{\"nodeKey\":\"t1\",\"steps\":[" +
                "{\"dispatcher\":\"PERSON\",\"config\":{\"user\":\"a\"}}]}</kortex:dispatch>"
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", ext = dispatchExt)
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        val outcome = BpmnParser.parse(xml)
        assertTrue(
            outcome.process
                ?.unknownElements
                .orEmpty()
                .isEmpty(),
            "dispatch 不入 unknown 清单",
        )
        val compiled = compileXml(xml)
        assertEquals(0, compiled.issues.count { it.rule == "SUBSET_ELEMENT" })
    }

    @Test
    fun `MI 宿主限定与 loopCardinality 不开放`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", mi = true, miChildren = "<bpmn:loopCardinality>3</bpmn:loopCardinality>")
                    raw("<bpmn:parallelGateway id=\"pg\"><bpmn:multiInstanceLoopCharacteristics/></bpmn:parallelGateway>")
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "pg")
                    flow("f3", "pg", "e")
                }.build()
        val outcome = BpmnParser.parse(xml)
        assertEquals(listOf("SUBSET_MI_CARDINALITY", "SUBSET_MI_HOST"), outcome.issues.map { it.rule })
        val task = outcome.process?.nodes?.first { it.id == "t1" }
        assertNotNull(task)
        assertTrue(task.mi)
        assertFalse(task.miSequential)
    }

    @Test
    fun `MI 顺序标记读取`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", mi = true, sequential = true)
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        val task =
            BpmnParser
                .parse(xml)
                .process
                ?.nodes
                ?.first { it.id == "t1" }
        assertNotNull(task)
        assertTrue(task.miSequential)
    }

    @Test
    fun `扩展重复声明与宿主白名单`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", ext = "${Kx.FORM_LATEST} ${Kx.FORM_FIXED}")
                    raw(
                        "<bpmn:exclusiveGateway id=\"gw\"><bpmn:extensionElements><kortex:assignee ruleKey=\"r\"/></bpmn:extensionElements></bpmn:exclusiveGateway>",
                    )
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "gw")
                    flow("f3", "gw", "e")
                }.build()
        val outcome = BpmnParser.parse(xml)
        assertEquals(listOf("SUBSET_EXT_DUPLICATE"), outcome.issues.map { it.rule })
        val process = assertNotNull(outcome.process)
        val task = process.nodes.first { it.id == "t1" }
        assertEquals(setOf("formKey"), task.ext?.formBinding?.keys)
        val gw = process.nodes.first { it.id == "gw" }
        assertNull(gw.ext)
        assertEquals(listOf("assignee"), process.unknownElements.map { it.localName })
    }

    @Test
    fun `flowConfig 读取与重复声明`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    flowConfig("recallEnabled=\"true\" transferredHandlerVisibility=\"CURRENT\"")
                    start("s")
                    end("t")
                    flow("f1", "s", "t")
                }.build()
        val config = BpmnParser.parse(xml).process?.flowConfig
        assertNotNull(config)
        assertEquals("true", config.attrs["recallEnabled"])
        assertEquals("CURRENT", config.attrs["transferredHandlerVisibility"])

        val duplicated =
            xml.replace(
                "<bpmn:extensionElements><kortex:flowConfig recallEnabled=\"true\" transferredHandlerVisibility=\"CURRENT\"/></bpmn:extensionElements>",
                "<bpmn:extensionElements><kortex:flowConfig recallEnabled=\"true\"/></bpmn:extensionElements>" +
                    "<bpmn:extensionElements><kortex:flowConfig recallEnabled=\"false\"/></bpmn:extensionElements>",
            )
        assertEquals(listOf("SUBSET_EXT_DUPLICATE"), BpmnParser.parse(duplicated).issues.map { it.rule })
    }

    @Test
    fun `子流程嵌套作用域与越层事件定义`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s", children = "<bpmn:timerEventDefinition/>")
                    sub("sub1") {
                        start("ss")
                        end("se")
                        flow("sf1", "ss", "se")
                    }
                    end("t")
                    flow("f1", "s", "sub1")
                    flow("f2", "sub1", "t")
                }.build()
        val outcome = BpmnParser.parse(xml)
        val process = assertNotNull(outcome.process)
        assertEquals(listOf("timerEventDefinition"), process.unknownElements.map { it.localName })
        val sub = process.nodes.first { it.id == "ss" }
        assertEquals("sub1", sub.parentKey)
        val subFlow = process.flows.first()
        assertEquals("sub1", subFlow.parentKey)
    }

    @Test
    fun `boundary 与 intermediate 事件定义读取`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1")
                    boundary("b1", host = "t1", defsOverride = "<bpmn:messageEventDefinition/>")
                    timerCatch(
                        "w1",
                        defsOverride = "<bpmn:timerEventDefinition><bpmn:timeCycle>R/PT1H</bpmn:timeCycle></bpmn:timerEventDefinition>",
                    )
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "w1")
                    flow("f3", "w1", "e")
                    flow("fb", "b1", "e")
                }.build()
        val nodes =
            BpmnParser
                .parse(xml)
                .process
                ?.nodes
                .orEmpty()
        val boundaryNode = nodes.first { it.id == "b1" }
        assertEquals(listOf("messageEventDefinition"), boundaryNode.eventDefs)
        assertNull(boundaryNode.timerDuration)
        val waitNode = nodes.first { it.id == "w1" }
        assertTrue(waitNode.timerOtherPeriod)
        assertEquals(listOf("timerEventDefinition"), waitNode.eventDefs)
    }

    @Test
    fun `条件正文与 language 属性读取`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    exclusive("gw")
                    end("a")
                    end("b")
                    flow("f1", "s", "gw")
                    flow("f2", "gw", "a", condition = "\${x == true}", language = "uel")
                    flow("f3", "gw", "b", condition = "  ")
                }.build()
        val flows =
            BpmnParser
                .parse(xml)
                .process
                ?.flows
                .orEmpty()
        assertEquals("\${x == true}", flows[1].conditionSource)
        assertEquals("uel", flows[1].conditionLanguage)
        assertNull(flows[2].conditionSource)
        assertNull(flows[2].conditionLanguage)
        assertNull(flows[0].conditionSource)
    }

    @Test
    fun `DI 反例与畸形 DI 容忍`() {
        val noPlane =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("t")
                    flow("f1", "s", "t")
                }.build(diOverride = "<bpmndi:BPMNDiagram id=\"dg\"/>")
        val parsedNoPlane = BpmnParser.parse(noPlane).process
        assertNotNull(parsedNoPlane)
        assertFalse(parsedNoPlane.diPlanePresent)
        assertTrue(parsedNoPlane.diShapeIds.isEmpty())

        val brokenDi =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("t")
                    flow("f1", "s", "t")
                }.build(
                    diOverride =
                        "<bpmndi:BPMNDiagram id=\"dg\"><bpmndi:BPMNPlane id=\"pl\" bpmnElement=\"proc1\">" +
                            "<bpmndi:BPMNShape id=\"x\"/>" +
                            "<bpmndi:BPMNShape id=\"y\" bpmnElement=\"s\"/>" +
                            "<camunda:label id=\"z\"/>" +
                            "<bpmndi:BPMNLabel id=\"l\"/>" +
                            "</bpmndi:BPMNPlane></bpmndi:BPMNDiagram>",
                )
        val parsed = BpmnParser.parse(brokenDi).process
        assertNotNull(parsed)
        assertTrue(parsed.diPlanePresent)
        assertEquals(setOf("s"), parsed.diShapeIds)
        assertTrue(parsed.diEdgeIds.isEmpty())
    }
}
