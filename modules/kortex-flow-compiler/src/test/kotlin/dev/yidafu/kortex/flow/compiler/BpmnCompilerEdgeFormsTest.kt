package dev.yidafu.kortex.flow.compiler

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 行为域：BPMN 边界形态族：NCName、缺 id、命名空间、作用域与缺省值。原文件名按「覆盖率补测第 N 轮」编号，无业务语义，已按被测面重命名。 */
class BpmnCompilerEdgeFormsTest {
    // ---- 解析与校验：引用与键的空白 / 缺失形态 ----

    @Test
    fun `流键非法 NCName 与幽灵引用`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("e")
                    raw("<bpmn:sequenceFlow id=\"9f\" sourceRef=\"ghost_s\" targetRef=\"ghost_t\"/>")
                    flow("f1", "s", "e")
                }.build()
        val outcome = compileXml(xml)
        assertTrue(outcome.hasRule("V1_KEY_NCNAME"))
        val dangling = outcome.issues.filter { it.rule == "V1_REF_DANGLING" }
        assertEquals(2, dangling.size)
    }

    @Test
    fun `元素缺 id 归空串且判非法 NCName`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    raw("<bpmn:startEvent/>")
                    end("e")
                    raw("<bpmn:sequenceFlow sourceRef=\"s\" targetRef=\"e\"/>")
                }.build()
        val outcome = compileXml(xml)
        assertEquals(2, outcome.issues.count { it.rule == "V1_KEY_NCNAME" })
        val parsed = BpmnParser.parse(xml).process!!
        assertEquals("", parsed.nodes[0].id)
        assertEquals("", parsed.flows[0].id)
    }

    @Test
    fun `边界缺挂接属性与空白挂接`() {
        val noAttr =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1")
                    raw(
                        "<bpmn:boundaryEvent id=\"b1\"><bpmn:timerEventDefinition><bpmn:timeDuration>PT1H</bpmn:timeDuration></bpmn:timerEventDefinition></bpmn:boundaryEvent>",
                    )
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                    flow("fb", "b1", "e")
                }.build()
        assertTrue(compileXml(noAttr).hasRule("V1_BOUNDARY_TARGET_MISSING"))

        val blankAttr = noAttr.replace("<bpmn:boundaryEvent id=\"b1\">", "<bpmn:boundaryEvent id=\"b1\" attachedToRef=\"  \">")
        assertTrue(compileXml(blankAttr).hasRule("V1_BOUNDARY_TARGET_MISSING"))
    }

    @Test
    fun `跨作用域流两向（自子流程内引出）`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    sub("sub1") {
                        start("ss")
                        end("se")
                        flow("sf1", "ss", "se")
                    }
                    end("e")
                    flow("f1", "s", "sub1")
                    flow("f2", "sub1", "e")
                    raw("<bpmn:sequenceFlow id=\"fx\" sourceRef=\"ss\" targetRef=\"e\"/>")
                }.build()
        val outcome = compileXml(xml)
        assertEquals(1, outcome.issues.count { it.rule == "V1_SCOPE_MISMATCH" })
    }

    @Test
    fun `子流程作用域 start 不唯一`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    sub("sub1") {
                        raw("<bpmn:startEvent id=\"a\"/>")
                        raw("<bpmn:startEvent id=\"b\"/>")
                        end("se")
                        flow("sf1", "a", "se")
                        flow("sf2", "b", "se")
                    }
                    end("e")
                    flow("f1", "s", "sub1")
                    flow("f2", "sub1", "e")
                }.build()
        val outcome = compileXml(xml)
        val notUnique = outcome.issues.first { it.rule == "V1_START_NOT_UNIQUE" }
        assertEquals("sub1", notUnique.elementId)
    }

    // ---- 事件定义白名单补面（经编译面走校验器） ----

    @Test
    fun `边界事件定义白名单外各形态经编译面拦截`() {
        val message =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1")
                    boundary("b1", host = "t1", defsOverride = "<bpmn:messageEventDefinition/>")
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                    flow("fb", "b1", "e")
                }.build()
        assertTrue(compileXml(message).hasRule("V1_EVENT_DEFINITION"))

        val emptyDefs = message.replace("<bpmn:messageEventDefinition/>", "")
        assertTrue(compileXml(emptyDefs).hasRule("V1_EVENT_DEFINITION"))

        val timeCycle =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1")
                    boundary(
                        "b1",
                        host = "t1",
                        defsOverride = "<bpmn:timerEventDefinition><bpmn:timeCycle>R/PT1H</bpmn:timeCycle></bpmn:timerEventDefinition>",
                    )
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                    flow("fb", "b1", "e")
                }.build()
        assertTrue(compileXml(timeCycle).hasRule("V1_EVENT_DEFINITION"))
    }

    @Test
    fun `中间捕获 timeDate 与空时长`() {
        val timeDate =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    timerCatch(
                        "w1",
                        defsOverride = "<bpmn:timerEventDefinition><bpmn:timeDate>2026-01-01</bpmn:timeDate></bpmn:timerEventDefinition>",
                    )
                    end("e")
                    flow("f1", "s", "w1")
                    flow("f2", "w1", "e")
                }.build()
        assertTrue(compileXml(timeDate).hasRule("V1_EVENT_DEFINITION"))

        val blankDuration =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    timerCatch("w1", duration = "")
                    end("e")
                    flow("f1", "s", "w1")
                    flow("f2", "w1", "e")
                }.build()
        assertTrue(compileXml(blankDuration).hasRule("V1_TIMER_DURATION_INVALID"))
    }

    @Test
    fun `end 错误事件定义属 T0 语义位不拦`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("e", defs = "<bpmn:errorEventDefinition errorRef=\"err\"/>")
                    flow("f1", "s", "e")
                }.build()
        assertFalse(compileXml(xml).hasRule("V1_EVENT_DEFINITION"))
    }

    // ---- 扩展值域补面 ----

    @Test
    fun `approval 缺 policy 无 issue 且顺序 MI 无超时声明不拦`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", ext = "<kortex:approval/>", mi = true, sequential = true)
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        val outcome = compileXml(xml)
        assertFalse(outcome.hasRule("V5_APPROVAL_POLICY"))
        assertFalse(outcome.hasRule("V5_SEQUENTIAL_MI_TIMEOUT"))
        assertTrue(outcome.success)
    }

    @Test
    fun `formBinding 空 formKey 与 assignee 空白属性`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask(
                        "t1",
                        ext =
                            "<kortex:formBinding formKey=\"\"/>" +
                                "<kortex:assignee ruleKey=\"\" role=\"\" expression=\"\"/>",
                    )
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        val outcome = compileXml(xml)
        assertTrue(outcome.hasRule("V2_FORM_KEY"))
        val task = BpmnParser.parse(xml).process!!.let { p -> IrEmitter.emit(p, mutableListOf()).nodes.first { it.key == "t1" } }
        assertNull(task.formBinding)
        assertNull(task.assignee?.ruleKey)
        assertNull(task.assignee?.role)
        assertNull(task.assignee?.expression)
    }

    @Test
    fun `transferEnabled 非布尔与 flowConfig 空属性缺省`() {
        val invalid =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", ext = "<kortex:operations transferEnabled=\"maybe\"/>")
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        assertTrue(compileXml(invalid).hasRule("SUBSET_ATTR_VALUE"))

        val emptyConfig =
            BpmnXml("proc1")
                .apply {
                    flowConfig("")
                    start("s")
                    end("e")
                    flow("f1", "s", "e")
                }.build()
        val emptyOutcome = compileXml(emptyConfig)
        assertTrue(emptyOutcome.issues.isEmpty())
        assertEquals(true, emptyOutcome.ir!!.flowConfig.recallEnabled)
    }

    // ---- 命名空间与容器形态容忍面 ----

    @Test
    fun `definitions 级非 process 元素被过滤`() {
        val base =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("e")
                    flow("f1", "s", "e")
                }.build()
        // definitions 级混入非 process 的 BPMN 元素（消息声明）——不影响单 process 解析，DI 保持齐备
        val xml = base.replace("<bpmndi:BPMNDiagram", "<bpmn:message id=\"m1\"/><bpmndi:BPMNDiagram")
        val outcome = compileXml(xml)
        assertTrue(outcome.success)
    }

    @Test
    fun `extensionElements 内非 kortex 子元素与子流程级扩展`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s", children = "<camunda:props/>")
                    sub("sub1") {
                        raw("<bpmn:extensionElements><kortex:flowConfig recallEnabled=\"true\"/></bpmn:extensionElements>")
                        start("ss")
                        end("se")
                        flow("sf1", "ss", "se")
                    }
                    end("e")
                    raw("<bpmn:extensionElements><camunda:props/><kortex:listener id=\"l\"/></bpmn:extensionElements>")
                    flow("f1", "s", "sub1")
                    flow("f2", "sub1", "e")
                }.build()
        val outcome = compileXml(xml)
        assertTrue(outcome.hasRule("SUBSET_ELEMENT"))
        val parsed = BpmnParser.parse(xml).process!!
        assertEquals(listOf("flowConfig", "listener"), parsed.unknownElements.map { it.localName })
    }

    @Test
    fun `节点内杂子元素混合形态（第三方 ns、事件定义、MI、ext 共存）`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask(
                        "t1",
                        ext = "<camunda:props/><kortex:listener id=\"l\"/>",
                        mi = true,
                        children = "<camunda:props/><bpmn:timerEventDefinition/>",
                    )
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        val outcome = compileXml(xml)
        val unknowns = BpmnParser.parse(xml).process!!.unknownElements
        assertTrue(unknowns.any { it.localName == "listener" })
        assertTrue(unknowns.any { it.localName == "timerEventDefinition" })
        assertTrue(outcome.hasRule("SUBSET_ELEMENT"))
    }

    @Test
    fun `边界与捕获事件的非 BPMN 定义子元素容忍`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1")
                    raw(
                        "<bpmn:boundaryEvent id=\"b1\" attachedToRef=\"t1\"><camunda:timerEventDefinition/>" +
                            "<bpmn:timerEventDefinition><bpmn:timeDuration>PT1H</bpmn:timeDuration></bpmn:timerEventDefinition></bpmn:boundaryEvent>",
                    )
                    di("b1")
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                    flow("fb", "b1", "e")
                }.build()
        val outcome = compileXml(xml)
        assertTrue(outcome.success)
    }

    @Test
    fun `end 事件非 BPMN 命名空间定义子元素容忍`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("e", defs = "<camunda:cancelEventDefinition/>")
                    flow("f1", "s", "e")
                }.build()
        assertFalse(compileXml(xml).hasRule("V1_EVENT_DEFINITION"))
    }

    @Test
    fun `conditionExpression 空 language 属性归缺省 uel`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    exclusive("gw")
                    end("a")
                    end("b")
                    flow("f1", "s", "gw")
                    flow("f2", "gw", "a", condition = "\${x == true}", language = "")
                    flow("f3", "gw", "b")
                }.build()
        val flowParsed = BpmnParser.parse(xml).process!!.flows[1]
        assertNull(flowParsed.conditionLanguage)
        assertFalse(compileXml(xml).hasRule("V4_LANGUAGE"))
    }

    @Test
    fun `网关空白 default 与空白流端点归 null`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    raw("<bpmn:exclusiveGateway id=\"gw\" default=\"  \"/>")
                    end("e")
                    raw("<bpmn:sequenceFlow id=\"f1\" sourceRef=\"\" targetRef=\"\"/>")
                    flow("f2", "s", "gw")
                    flow("f3", "gw", "e")
                }.build()
        val parsed = BpmnParser.parse(xml).process!!
        assertNull(parsed.nodes.first { it.id == "gw" }.defaultFlowId)
        assertNull(parsed.flows.first { it.id == "f1" }.sourceRef)
        assertNull(parsed.flows.first { it.id == "f1" }.targetRef)
    }

    @Test
    fun `DI 畸形面（Edge 缺 bpmnElement、Plane 外 Shape、非 DI 命名空间图）`() {
        val broken =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("e")
                    flow("f1", "s", "e")
                }.build(
                    diOverride =
                        "<camunda:diagram id=\"c1\"/><bpmndi:BPMNDiagram id=\"dg1\"><bpmndi:BPMNShape id=\"sh_s\" bpmnElement=\"s\"/>" +
                            "<bpmndi:BPMNPlane id=\"pl1\" bpmnElement=\"proc1\">" +
                            "<bpmndi:BPMNEdge id=\"ed1\"/>" +
                            "<camunda:edge id=\"ed2\" bpmnElement=\"f1\"/>" +
                            "</bpmndi:BPMNPlane></bpmndi:BPMNDiagram>",
                )
        val parsed = BpmnParser.parse(broken).process!!
        assertTrue(parsed.diPlanePresent)
        assertTrue(parsed.diEdgeIds.isEmpty())
        // camunda:diagram 不在 DI 命名空间——不参与 plane 判定；BPMNPlane 外的 Shape 不收
        val outcome = compileXml(broken)
        assertTrue(outcome.issues.any { it.rule == "V1_DI_MISSING" && it.elementId == "f1" })
    }

    @Test
    fun `边界定时声明缺 duration 落 IR timer null`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1")
                    boundary("b1", host = "t1", defsOverride = "<bpmn:timerEventDefinition/>")
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                    flow("fb", "b1", "e")
                }.build()
        val parsed = BpmnParser.parse(xml).process!!
        val ir = IrEmitter.emit(parsed, mutableListOf())
        assertNull(ir.nodes.first { it.key == "b1" }.timer)
    }

    @Test
    fun `各节点缺 id 归空串`() {
        val timerDef = "<bpmn:timerEventDefinition><bpmn:timeDuration>PT1H</bpmn:timeDuration></bpmn:timerEventDefinition>"
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    raw("<bpmn:subProcess/>")
                    raw("<bpmn:endEvent/>")
                    raw("<bpmn:userTask/>")
                    raw("<bpmn:boundaryEvent attachedToRef=\"t1\">$timerDef</bpmn:boundaryEvent>")
                    raw("<bpmn:intermediateCatchEvent>$timerDef</bpmn:intermediateCatchEvent>")
                    flow("f1", "s", "e")
                }.build()
        val parsed = BpmnParser.parse(xml).process!!
        assertEquals(5, parsed.nodes.count { it.id.isEmpty() })
    }

    @Test
    fun `documentation 子元素各节点容忍`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s", children = "<bpmn:documentation>d</bpmn:documentation>")
                    userTask("t1", children = "<bpmn:documentation>d</bpmn:documentation>")
                    raw(
                        "<bpmn:boundaryEvent id=\"b1\" attachedToRef=\"t1\"><bpmn:documentation>d</bpmn:documentation>" +
                            "<bpmn:timerEventDefinition><bpmn:timeDuration>PT1H</bpmn:timeDuration></bpmn:timerEventDefinition></bpmn:boundaryEvent>",
                    )
                    di("b1")
                    end("e", defs = "<bpmn:documentation>d</bpmn:documentation>")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                    flow("fb", "b1", "e")
                }.build()
        val parsed = BpmnParser.parse(xml).process!!
        assertTrue(parsed.unknownElements.isEmpty())
        assertTrue(BpmnParser.parse(xml).issues.isEmpty())
    }

    @Test
    fun `定时定义子元素 timeDate 与未识别形态`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1")
                    boundary(
                        "b1",
                        host = "t1",
                        defsOverride = "<bpmn:timerEventDefinition><bpmn:timeDate>2026-01-01</bpmn:timeDate></bpmn:timerEventDefinition>",
                    )
                    di("b1")
                    timerCatch("w1", defsOverride = "<bpmn:timerEventDefinition><bpmn:other/></bpmn:timerEventDefinition>")
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                    flow("fb", "b1", "e")
                    flow("fw", "e", "w1")
                }.build()
        val parsed = BpmnParser.parse(xml).process!!
        val boundaryNode = parsed.nodes.first { it.id == "b1" }
        assertTrue(boundaryNode.timerOtherPeriod)
        val waitNode = parsed.nodes.first { it.id == "w1" }
        assertFalse(waitNode.timerOtherPeriod)
        assertNull(waitNode.timerDuration)
    }

    @Test
    fun `条件表达式非 BPMN 命名空间被忽略`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    exclusive("gw")
                    end("a")
                    end("b")
                    flow("f1", "s", "gw")
                    flow("f2", "gw", "a", condition = "\${x == true}")
                    flow("f3", "gw", "b")
                }.build()
                .replace(
                    "<bpmn:conditionExpression>\${x == true}</bpmn:conditionExpression>",
                    "<camunda:conditionExpression>\${x == true}</camunda:conditionExpression>",
                )
        val parsed = BpmnParser.parse(xml).process!!
        assertNull(parsed.flows[1].conditionSource)
    }

    @Test
    fun `网关扩展内第三方命名空间子元素忽略`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    raw(
                        "<bpmn:exclusiveGateway id=\"gw\"><bpmn:extensionElements><camunda:props/></bpmn:extensionElements></bpmn:exclusiveGateway>",
                    )
                    end("e")
                    flow("f1", "s", "gw")
                    flow("f2", "gw", "e", condition = "\${x == true}")
                }.build()
        val parsed = BpmnParser.parse(xml).process!!
        assertNull(parsed.nodes.first { it.id == "gw" }.ext)
        assertTrue(parsed.unknownElements.isEmpty())
    }

    @Test
    fun `assignee 属性部分缺省`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", ext = "<kortex:assignee ruleKey=\"only_rule\"/>")
                    userTask("t2", ext = "<kortex:assignee role=\"ROLE_X\"/>")
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "t2")
                    flow("f3", "t2", "e")
                }.build()
        val parsed = BpmnParser.parse(xml).process!!
        val ir = IrEmitter.emit(parsed, mutableListOf())
        val assignee = ir.nodes.first { it.key == "t1" }.assignee
        assertEquals("only_rule", assignee?.ruleKey)
        assertNull(assignee?.role)
        assertTrue(assignee?.fixedUsers.isNullOrEmpty())
        assertNull(assignee?.expression)
        val roleOnly = ir.nodes.first { it.key == "t2" }.assignee
        assertNull(roleOnly?.ruleKey)
        assertEquals("ROLE_X", roleOnly?.role)
    }

    @Test
    fun `定时事件杂子元素与条件流杂子元素容忍`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1")
                    raw(
                        "<bpmn:boundaryEvent id=\"b1\" attachedToRef=\"t1\">" +
                            "<bpmn:timerEventDefinition><bpmn:customPeriod>x</bpmn:customPeriod></bpmn:timerEventDefinition>" +
                            "</bpmn:boundaryEvent>",
                    )
                    di("b1")
                    raw(
                        "<bpmn:intermediateCatchEvent id=\"w1\"><bpmn:documentation>d</bpmn:documentation>" +
                            "<camunda:timerEventDefinition/>" +
                            "<bpmn:timerEventDefinition><bpmn:timeDuration>PT1H</bpmn:timeDuration></bpmn:timerEventDefinition>" +
                            "</bpmn:intermediateCatchEvent>",
                    )
                    di("w1")
                    end("e")
                    raw(
                        "<bpmn:sequenceFlow id=\"f1\" sourceRef=\"s\" targetRef=\"t1\"><bpmn:documentation>d</bpmn:documentation></bpmn:sequenceFlow>",
                    )
                    flow("f2", "t1", "w1")
                    flow("f3", "w1", "b1")
                    flow("f4", "b1", "e")
                }.build()
        val parsed = BpmnParser.parse(xml).process!!
        val boundaryNode = parsed.nodes.first { it.id == "b1" }
        assertEquals(listOf("timerEventDefinition"), boundaryNode.eventDefs)
        assertNull(boundaryNode.timerDuration)
        val waitNode = parsed.nodes.first { it.id == "w1" }
        assertEquals(listOf("timerEventDefinition"), waitNode.eventDefs)
        assertEquals("PT1H", waitNode.timerDuration)
        assertNull(parsed.flows.first { it.id == "f1" }.conditionSource)
        assertTrue(parsed.unknownElements.isEmpty())
    }
}
